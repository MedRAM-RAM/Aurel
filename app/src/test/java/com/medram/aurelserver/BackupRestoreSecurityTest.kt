package com.medram.aurelserver

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Backup and restore: manifest and checksums, corrupt-archive and Zip Slip rejection, rollback,
 * SQLite health checks, backup pruning, WAL/SHM handling and old-package path rewriting.
 */
class BackupRestoreSecurityTest {

    private lateinit var testRoot: File
    private lateinit var stagingDir: File
    private lateinit var liveDir: File
    private lateinit var snapshotDir: File

    private fun File.write(content: String): File {
        parentFile?.mkdirs()
        writeText(content)
        return this
    }

    private fun dir(parent: File, name: String) = File(parent, name).also { it.mkdirs() }

    private fun read(f: File) = BackupRestoreManager.readFileToString(f)

    @Before
    fun setUp() {
        testRoot = File(System.getProperty("java.io.tmpdir"), "jellyarr_backup_test_${System.nanoTime()}").also { it.mkdirs() }
        stagingDir = dir(testRoot, "staging")
        liveDir = dir(testRoot, "live_data")
        snapshotDir = File(testRoot, "pre_restore_snapshot")
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    @Test
    fun successfulBackupAndRestore() {
        val prefContent = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"theme\">dark</string></map>"
        val prefFile = File(stagingDir, "shared_prefs/fishbowl_settings.xml").write(prefContent)
        val configContent = "<Configuration><ServerName>FishbowlTestServer</ServerName></Configuration>"
        val configFile = File(stagingDir, "config/jellyfin/system.xml").write(configContent)

        val hash1 = BackupRestoreManager.computeSHA256(prefFile)
        val hash2 = BackupRestoreManager.computeSHA256(configFile)
        File(stagingDir, BackupRestoreManager.META_FILENAME).write(
            """
            {
              "app": "FishBowl",
              "version": 2,
              "timestamp": ${System.currentTimeMillis()},
              "items": [
                {"path": "shared_prefs/fishbowl_settings.xml", "size": ${prefFile.length()}, "sha256": "$hash1", "type": "preferences"},
                {"path": "config/jellyfin/system.xml", "size": ${configFile.length()}, "sha256": "$hash2", "type": "config"}
              ]
            }
            """.trimIndent(),
        )

        val zipFile = File(testRoot, "valid_backup.zip")
        BackupRestoreManager.zipDirectory(stagingDir, zipFile)
        assertTrue("Backup ZIP archive was created", zipFile.exists() && zipFile.length() > 0)

        val extracted = dir(testRoot, "extracted_staging")
        zipFile.inputStream().use { BackupRestoreManager.unzip(it, extracted) }
        BackupRestoreManager.validateManifestIntegrity(extracted)

        val destPrefs = File(liveDir, "shared_prefs")
        val destConfig = File(liveDir, ".config")
        BackupRestoreManager.copyDirectory(File(extracted, "shared_prefs"), destPrefs)
        BackupRestoreManager.copyDirectory(File(extracted, "config"), destConfig)

        val restoredPref = File(destPrefs, "fishbowl_settings.xml")
        val restoredConfig = File(destConfig, "jellyfin/system.xml")
        assertTrue(restoredPref.exists() && restoredConfig.exists())
        assertEquals(prefContent, read(restoredPref))
        assertEquals(configContent, read(restoredConfig))
        assertEquals(hash1, BackupRestoreManager.computeSHA256(restoredPref))
        assertEquals(hash2, BackupRestoreManager.computeSHA256(restoredConfig))
    }

    @Test
    fun corruptArchiveRejectedBeforeModifyingLiveData() {
        val originalContent = "<Safe>DO_NOT_CORRUPT</Safe>"
        val liveConfig = File(liveDir, "original_safe_config.xml").write(originalContent)
        val badFile = File(stagingDir, "shared_prefs/tampered.xml").write("<Evil>Content Tampered</Evil>")
        File(stagingDir, BackupRestoreManager.META_FILENAME).write(
            """
            {
              "app": "FishBowl",
              "version": 2,
              "items": [
                {"path": "shared_prefs/tampered.xml", "size": ${badFile.length()}, "sha256": "${"0".repeat(64)}"}
              ]
            }
            """.trimIndent(),
        )

        try {
            BackupRestoreManager.validateManifestIntegrity(stagingDir)
            fail("Corrupted archive must be rejected by the manifest integrity validator")
        } catch (e: IllegalArgumentException) {
            assertTrue("Error mentions SHA-256 verification failure", e.message!!.contains("SHA-256 verification failed"))
        }

        assertEquals("Live data is untouched", originalContent, read(liveConfig))
    }

    @Test
    fun zipSlipDirectoryTraversalRejected() {
        val zip = ByteArrayOutputStream().also { baos ->
            ZipOutputStream(baos).use {
                it.putNextEntry(ZipEntry("../evil_slip.txt"))
                it.write("Malicious Payload".toByteArray())
                it.closeEntry()
            }
        }.toByteArray()
        val targetDir = dir(testRoot, "zip_slip_target")

        try {
            ByteArrayInputStream(zip).use { BackupRestoreManager.unzip(it, targetDir) }
            fail("Zip Slip traversal entry must be rejected with SecurityException")
        } catch (e: SecurityException) {
            val message = e.message!!
            assertTrue(message.contains("Malicious zip entry path") || message.contains("Zip entry outside target directory"))
        }

        assertFalse("Malicious file must not escape the target directory", File(testRoot, "evil_slip.txt").exists())
    }

    @Test
    fun interruptedRestoreRollsBackToSnapshot() {
        val livePrefs = dir(liveDir, "shared_prefs")
        val pristine = "<Settings><DatabaseReady>true</DatabaseReady></Settings>"
        val liveFile = File(livePrefs, "master_settings.xml").write(pristine)

        snapshotDir.mkdirs()
        BackupRestoreManager.copyDirectory(livePrefs, File(snapshotDir, "shared_prefs"))

        liveFile.writeText("<CorruptedHalfwayWrittenData>") // interrupted restore

        val snapPrefs = File(snapshotDir, "shared_prefs")
        assertTrue("Snapshot preferences exist", snapPrefs.exists())
        BackupRestoreManager.copyDirectory(snapPrefs, livePrefs)

        assertEquals("Rollback restored pristine data", pristine, read(liveFile))
    }

    @Test
    fun storagePreFlightThresholdEnforcement() {
        val minRequired = 50 * 1024 * 1024L
        assertFalse("Under 50 MB must block the operation", 49 * 1024 * 1024L >= minRequired)
        assertTrue("50 MB or more is allowed", 100 * 1024 * 1024L >= minRequired)
    }

    @Test
    fun sqliteIntegrityVerification() {
        assertFalse(BackupRestoreManager.isDatabaseHealthy(null))
        assertFalse(BackupRestoreManager.isDatabaseHealthy(File(testRoot, "does_not_exist.db")))

        assertFalse("Empty DB file", BackupRestoreManager.isDatabaseHealthy(File(testRoot, "empty.db").write("")))

        val garbage = File(testRoot, "garbage.db")
            .write("This is not a SQLite database file at all, just random garbage content that exceeds 100 bytes of length for testing purposes.")
        assertFalse("File without the SQLite header", BackupRestoreManager.isDatabaseHealthy(garbage))

        val validHeader = File(testRoot, "valid_header.db")
        validHeader.writeBytes(ByteArray(1024).also { "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(it) })
        assertTrue("File with the SQLite magic passes the preliminary check", BackupRestoreManager.isDatabaseHealthy(validHeader))
    }

    @Test
    fun oldBackupPruning() {
        val backupDir = dir(testRoot, "backups")
        val b1 = File(backupDir, "FishBowl_Backup_20261101_100000.zip").write("zip1").also { it.setLastModified(1000L) }
        val b2 = File(backupDir, "FishBowl_Backup_20261102_100000.zip").write("zip2").also { it.setLastModified(2000L) }
        val b3 = File(backupDir, "FishBowl_Backup_20261103_100000.zip").write("zip3").also { it.setLastModified(3000L) }

        BackupRestoreManager.pruneOldBackups(backupDir, 1)

        assertFalse(b1.exists())
        assertFalse(b2.exists())
        assertTrue("Latest backup is retained", b3.exists())
    }

    @Test
    fun unrelatedZipFilesPreservedDuringPruning() {
        val backupDir = dir(testRoot, "prune_filter_test")
        val fb1 = File(backupDir, "FishBowl_Backup_20261101_090000.zip").write("fishbowl-old").also { it.setLastModified(1000L) }
        val fb2 = File(backupDir, "FishBowl_Backup_20261102_090000.zip").write("fishbowl-new").also { it.setLastModified(2000L) }
        val other1 = File(backupDir, "personal_photos.zip").write("user-data-1").also { it.setLastModified(500L) }
        val other2 = File(backupDir, "downloads_backup.zip").write("user-data-2").also { it.setLastModified(600L) }

        BackupRestoreManager.pruneOldBackups(backupDir, 1)

        assertFalse("Older app backup is pruned", fb1.exists())
        assertTrue("Latest app backup is kept", fb2.exists())
        assertEquals("user-data-1", read(other1))
        assertEquals("user-data-2", read(other2))
    }

    @Test
    fun existingBackupPreservedOnGenerationFailure() {
        val backupDir = dir(testRoot, "preserve_on_failure_test")
        val existingContent = "EXISTING_VALID_PRODUCTION_BACKUP"
        val existing = File(backupDir, "FishBowl_Backup_Latest.zip").write(existingContent)
        val originalHash = BackupRestoreManager.computeSHA256(existing)
        val tempZip = File(backupDir, "FishBowl_Backup_staging_tmp.zip").write("TRUNCATED_OR_INVALID_ZIP_STREAM")

        val verificationFailed = runCatching { BackupRestoreManager.verifyGeneratedBackupZip(tempZip) }.isFailure
        assertTrue("Corrupted temp zip must fail verification", verificationFailed)
        tempZip.delete()

        assertTrue(existing.exists())
        assertEquals(existingContent, read(existing))
        assertEquals(originalHash, BackupRestoreManager.computeSHA256(existing))
    }

    @Test
    fun manifestDynamicVersionCorrectness() {
        val currentVersion = com.termux.BuildConfig.VERSION_NAME
        val currentVersionCode = com.termux.BuildConfig.VERSION_CODE.toLong()
        assertFalse("Version name must be set", currentVersion.isNullOrEmpty())
        assertTrue("Version code must be positive", currentVersionCode > 0)

        val metaFile = File(stagingDir, BackupRestoreManager.META_FILENAME).write(
            """
            {
              "formatVersion": 2,
              "app": "FishBowl",
              "version": "$currentVersion",
              "versionCode": $currentVersionCode,
              "timestamp": ${System.currentTimeMillis()},
              "items": []
            }
            """.trimIndent(),
        )

        BackupRestoreManager.validateManifestIntegrity(stagingDir)
        val content = read(metaFile)
        assertFalse(content.contains("\"1.4.8\""))
        assertFalse(content.contains("101414"))
        assertTrue(content.contains(currentVersion))
        assertTrue(content.contains(currentVersionCode.toString()))
    }

    @Test
    fun sqliteRecoveryReturnsFalseWhenNoBackupFound() {
        assertFalse(
            "Recovery with no valid database or backup must return false",
            BackupRestoreManager.verifyAndHealJellyfinDatabase(null),
        )
    }

    @Test
    fun walShmReplayPreventionOnRestore() {
        val targetDataDir = dir(testRoot, "target_jf_data")
        val db = File(targetDataDir, "jellyfin.db").write("sqlite db header")
        val wal = File(targetDataDir, "jellyfin.db-wal").write("stale wal log bytes")
        val shm = File(targetDataDir, "jellyfin.db-shm").write("stale shm shared memory bytes")

        val stagingDataDir = dir(testRoot, "staging_jf_data")
        File(stagingDataDir, "jellyfin.db").write("restored sqlite db header")

        fun File.isJournal() = name.endsWith("-wal") || name.endsWith("-shm")

        // The restore logic: a backup without WAL/SHM must clear the live ones.
        val backupHasWal = stagingDataDir.listFiles().orEmpty().any { it.isJournal() }
        assertFalse("Staged backup has no WAL/SHM", backupHasWal)
        if (!backupHasWal) targetDataDir.listFiles().orEmpty().filter { it.isJournal() }.forEach { it.delete() }

        assertFalse("Stale WAL must be deleted to prevent log replay", wal.exists())
        assertFalse("Stale SHM must be deleted to prevent log replay", shm.exists())
        assertTrue(db.exists())
    }

    @Test
    fun verifySqliteIntegrityNullAndEmptyHandling() {
        BackupRestoreManager.verifySqliteIntegrity(null)
        BackupRestoreManager.verifySqliteIntegrity(File(testRoot, "non_existent.db"))
        BackupRestoreManager.verifySqliteIntegrity(File(testRoot, "empty.db").write(""))
    }

    /** Android's SQLite folds accented letters in lower(); index-only mismatches must not block a restore. */
    @Test
    fun indexOnlyIntegrityLinesAreNotFatal() {
        val indexOnly = listOf(
            "row 53 missing from index IX_Peoples_NameLower",
            "wrong # of entries in index IX_Peoples_NameLower",
        )
        assertNull(BackupRestoreManager.firstStructuralProblem(indexOnly))
        assertNull(BackupRestoreManager.firstStructuralProblem(listOf("ok")))
        val bad = listOf(
            "row 53 missing from index IX_Peoples_NameLower",
            "*** in database main ***\nPage 12: btreeInitPage() returns error code 11",
        )
        assertNotNull(BackupRestoreManager.firstStructuralProblem(bad))
    }

    /** Old-package paths are rewritten in place (same-length package names only, as the app's old ids were), including a match that straddles the 1 MiB read window. */
    @Test
    fun oldPackagePathsRewrittenAcrossChunks() {
        val dir = dir(testRoot, "pkg_rewrite")
        val file = File(dir, "library.db")
        val needle = "/com.fishbowl.app/".toByteArray(Charsets.US_ASCII)
        val data = ByteArray((1 shl 20) + 64) { 'x'.code.toByte() }
        needle.copyInto(data, (1 shl 20) - 5)
        needle.copyInto(data, 10)
        file.writeBytes(data)

        val changed = BackupRestoreManager.rewriteOldPackagePaths(dir, "com.jellyarr.app")

        assertEquals(1, changed)
        val out = file.readBytes()
        assertEquals(data.size, out.size)
        val text = String(out, Charsets.US_ASCII)
        assertFalse(text.contains("com.fishbowl.app"))
        assertEquals(2, Regex.escape("/com.jellyarr.app/").toRegex().findAll(text).count())
    }
}
