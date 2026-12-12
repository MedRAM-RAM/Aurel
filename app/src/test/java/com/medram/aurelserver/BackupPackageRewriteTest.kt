package com.medram.aurelserver

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A backup of the old Jellyarr app (com.jellyarr.app, shorter than the new package) restored into Aurel Server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPackageRewriteTest {
    @get:Rule val tmp = TemporaryFolder()

    private val newPkg = "com.medram.aurelserver"

    @Test fun textFilesGetTheNewPackage() {
        val dir = tmp.newFolder("config")
        val xml = File(dir, "Sonarr/config.xml").apply {
            parentFile!!.mkdirs()
            writeText("<Config><Path>/data/data/com.jellyarr.app/files/home/.config/Sonarr</Path><X>/com.fishbowl.app/y</X></Config>")
        }
        val changed = BackupRestoreManager.rewriteOldPackagePaths(dir, newPkg)
        assertEquals(2, changed) // once per old name
        val out = xml.readText()
        assertTrue(out.contains("/data/data/com.medram.aurelserver/files/home/.config/Sonarr"))
        assertTrue(out.contains("/com.medram.aurelserver/y"))
        assertFalse(out.contains("com.jellyarr.app"))
        assertFalse(File(xml.parentFile, "config.xml.rewrite.tmp").exists())
    }

    @Test fun sqliteValuesAreRewrittenThroughSql() {
        val dir = tmp.newFolder("jf")
        val db = File(dir, "library.db")
        SQLiteDatabase.openOrCreateDatabase(db, null).use {
            it.execSQL("CREATE TABLE items (id INTEGER PRIMARY KEY, path TEXT, size INTEGER, data BLOB)")
            it.execSQL("CREATE INDEX ix_path ON items(path)")
            it.execSQL("INSERT INTO items (path, size, data) VALUES ('/data/data/com.jellyarr.app/files/home/a.mkv', 5, x'00')")
            it.execSQL("INSERT INTO items (path, size, data) VALUES ('/storage/emulated/0/JellyarrMedia/Movies/b.mkv', 7, x'01')")
        }
        assertTrue(BackupRestoreManager.isSqliteFile(db))

        assertEquals(1, BackupRestoreManager.rewriteOldPackagePaths(dir, newPkg))

        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use {
            it.rawQuery("SELECT path, size FROM items ORDER BY id", null).use { c ->
                c.moveToNext()
                assertEquals("/data/data/com.medram.aurelserver/files/home/a.mkv", c.getString(0))
                assertEquals(5, c.getInt(1))
                c.moveToNext()
                // the media folder is not the package: left as it is (the restored media root still points at it)
                assertEquals("/storage/emulated/0/JellyarrMedia/Movies/b.mkv", c.getString(0))
            }
            it.rawQuery("PRAGMA integrity_check", null).use { c -> c.moveToNext(); assertEquals("ok", c.getString(0)) }
        }
    }

    @Test fun binaryFilesAndResumeDataAreLeftAlone() {
        val dir = tmp.newFolder("bin")
        val bin = byteArrayOf(0, 1, 2) + "/com.jellyarr.app/x".toByteArray() + byteArrayOf(0)
        val f = File(dir, "blob.dat").apply { writeBytes(bin) }
        val resume = File(dir, "abc.resume").apply { writeText("d4:path18:/com.jellyarr.app/e") }
        assertEquals(0, BackupRestoreManager.rewriteOldPackagePaths(dir, newPkg))
        assertArrayEquals(bin, f.readBytes())
        assertEquals("d4:path18:/com.jellyarr.app/e", resume.readText())
    }

    @Test fun oldAppBackupsAreRecognised() {
        assertTrue(BackupRestoreManager.isFromOldApp(File("/storage/emulated/0/JellyarrMedia/Backups/Jellyarr_Backup_Latest.zip")))
        assertTrue(BackupRestoreManager.isFromOldApp(File("/storage/emulated/0/Download/FishBowl_Backups/x.zip")))
        assertFalse(BackupRestoreManager.isFromOldApp(File("/storage/emulated/0/AurelServerMedia/Backups/Jellyarr_Backup_Latest.zip")))
    }
}
