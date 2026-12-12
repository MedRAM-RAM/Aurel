package com.medram.aurelserver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Crash-safe atomic write semantics, data integrity, crash recovery and concurrency of
 * [MediaStorageManager.safeAtomicWrite] and [MediaStorageManager.recoverAtomicFile].
 */
class MediaStorageAtomicWriteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var testDir: File

    @Before
    fun setUp() {
        testDir = tempFolder.newFolder("atomic_test_dir")
    }

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8)

    private fun file(name: String) = File(testDir, name)

    @Test
    fun newFileCreation() {
        val target = file("new_file.txt")
        assertFalse(target.exists())

        val payload = bytes("Hello Fishbowl Atomic Write")

        assertTrue(MediaStorageManager.safeAtomicWrite(target, payload))
        assertTrue(target.exists())
        assertEquals(payload.size.toLong(), target.length())
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun existingFileReplacement() {
        val target = file("replace_file.json")
        val original = bytes("{\"version\": 1, \"status\": \"initial\"}")
        assertTrue(MediaStorageManager.safeAtomicWrite(target, original))
        assertArrayEquals(original, target.readBytes())

        val updated = bytes("{\"version\": 2, \"status\": \"updated_cleanly\"}")

        assertTrue(MediaStorageManager.safeAtomicWrite(target, updated))
        assertArrayEquals(updated, target.readBytes())
    }

    @Test
    fun emptyInput() {
        val target = file("empty.bin")

        assertTrue(MediaStorageManager.safeAtomicWrite(target, ByteArray(0)))
        assertTrue(target.exists())
        assertEquals(0L, target.length())
    }

    @Test
    fun largeFileWrite() {
        val target = file("large_media_manifest.bin")
        val payload = ByteArray(512 * 1024) { (it % 127).toByte() }

        assertTrue(MediaStorageManager.safeAtomicWrite(target, payload))
        assertEquals(payload.size.toLong(), target.length())
        assertArrayEquals("Large payload must be preserved byte-for-byte", payload, target.readBytes())
    }

    @Test
    fun invalidDestinationNullArgs() {
        assertFalse(MediaStorageManager.safeAtomicWrite(null, byteArrayOf(1, 2, 3)))

        val target = file("valid_target.txt")
        assertFalse(MediaStorageManager.safeAtomicWrite(target, null))
        assertFalse("Null data should not create the target file", target.exists())
    }

    @Test
    fun autoCreateParentDirectories() {
        val nestedDir = File(testDir, "nested/sub/folder")
        val target = File(nestedDir, "nested_config.xml")
        assertFalse(nestedDir.exists())

        val payload = bytes("<config>Fishbowl</config>")

        assertTrue(MediaStorageManager.safeAtomicWrite(target, payload))
        assertTrue(nestedDir.isDirectory)
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun targetPreservedWhenParentInvalid() {
        val validTarget = file("critical_db.sqlite")
        val initialData = bytes("DATABASE_INTEGRITY_CHECK_OK")
        assertTrue(MediaStorageManager.safeAtomicWrite(validTarget, initialData))

        val notADir = file("plain_file.txt")
        assertTrue(notADir.createNewFile())

        assertFalse(
            "Writing inside a non-directory file must return false",
            MediaStorageManager.safeAtomicWrite(File(notADir, "cannot_exist.txt"), bytes("newdata")),
        )
        assertArrayEquals("Original target data must not be altered", initialData, validTarget.readBytes())
    }

    /** Crash after the destination was renamed to .bak but before the new file was promoted. */
    @Test
    fun crashRecoveryWhenDestinationMissingAndBackupExists() {
        val dest = file("user_watch_state.db")
        val backup = file("user_watch_state.db.bak")
        val original = bytes("LAST_VALID_WATCH_STATE_EPISODE_4")
        backup.writeBytes(original)

        assertTrue(MediaStorageManager.recoverAtomicFile(dest))

        assertTrue("Destination must be restored from backup", dest.exists())
        assertFalse("Backup must be consumed", backup.exists())
        assertArrayEquals(original, dest.readBytes())
    }

    /** Crash after the new file was promoted but before the backup was deleted. */
    @Test
    fun crashRecoveryWhenBothDestinationAndBackupExist() {
        val dest = file("server_config.json")
        val backup = file("server_config.json.bak")
        val newData = bytes("{\"server\": \"Fishbowl\", \"version\": 2}")
        dest.writeBytes(newData)
        backup.writeBytes(bytes("{\"server\": \"Fishbowl\", \"version\": 1}"))

        assertTrue(MediaStorageManager.recoverAtomicFile(dest))

        assertTrue(dest.exists())
        assertFalse("Obsolete backup must be pruned", backup.exists())
        assertArrayEquals("Destination keeps the new content", newData, dest.readBytes())
    }

    /** A backup older than an hour is still a valid recovery source; only the stale .tmp goes. */
    @Test
    fun staleCleanupNeverDeletesRecoveryBackups() {
        val dest = file("critical_manifest.json")
        val backup = file("critical_manifest.json.bak")
        val staleTmp = file("critical_manifest.json.tmp")
        val validBackup = bytes("PERSISTED_BACKUP_CONTENT")
        backup.writeBytes(validBackup)
        staleTmp.writeBytes(bytes("partial_garbage"))
        val threeHoursAgo = System.currentTimeMillis() - 3 * 3600 * 1000L
        backup.setLastModified(threeHoursAgo)
        staleTmp.setLastModified(threeHoursAgo)

        MediaStorageManager.recoverAtomicFile(dest)

        assertTrue("Destination must be restored from backup", dest.exists())
        assertArrayEquals(validBackup, dest.readBytes())
        assertFalse("Stale tmp file must be deleted", staleTmp.exists())
    }

    @Test
    fun recoveryIsIdempotent() {
        val dest = file("idempotent_test.txt")
        val backup = file("idempotent_test.txt.bak")
        val data = bytes("STABLE_DATA")
        backup.writeBytes(data)

        repeat(5) { run ->
            assertTrue("recovery call $run must return true", MediaStorageManager.recoverAtomicFile(dest))
            assertTrue("File must exist after recovery run $run", dest.exists())
            assertArrayEquals(data, dest.readBytes())
            assertFalse(backup.exists())
        }
    }

    private fun runConcurrently(threads: Int, write: (Int) -> Boolean): Int {
        val executor = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        val successes = AtomicInteger()
        repeat(threads) { index ->
            executor.execute {
                try {
                    if (write(index)) successes.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue("All concurrent writes should finish within 10 seconds", latch.await(10, TimeUnit.SECONDS))
        executor.shutdown()
        return successes.get()
    }

    @Test
    fun concurrentWritesToDistinctFiles() {
        val threads = 8

        val ok = runConcurrently(threads) { i ->
            MediaStorageManager.safeAtomicWrite(file("concurrent_$i.txt"), bytes("Thread payload #$i"))
        }

        assertEquals("All parallel thread writes must succeed", threads, ok)
        repeat(threads) { i ->
            assertTrue("File for thread $i must exist", file("concurrent_$i.txt").exists())
            assertArrayEquals(bytes("Thread payload #$i"), file("concurrent_$i.txt").readBytes())
        }
    }

    @Test
    fun concurrentWritesToSameFileSerialized() {
        val threads = 8
        val shared = file("shared_counter.txt")

        val ok = runConcurrently(threads) { i -> MediaStorageManager.safeAtomicWrite(shared, bytes("Winner Thread #$i")) }

        assertEquals(threads, ok)
        assertTrue(shared.exists())
        assertTrue(
            "Final content must be one complete winner string",
            Regex("Winner Thread #\\d").matches(shared.readText()),
        )
    }

    @Test
    fun crashRecoveryZeroByteDestRestoresBackup() {
        val dest = file("interrupted_target.json")
        val backup = file("interrupted_target.json.bak")
        dest.writeBytes(ByteArray(0))
        val original = bytes("{\"valid\": true, \"data\": \"preserved\"}")
        backup.writeBytes(original)

        assertTrue(MediaStorageManager.recoverAtomicFile(dest))

        assertEquals(original.size.toLong(), dest.length())
        assertArrayEquals(original, dest.readBytes())
        assertFalse("Backup should be cleaned up after recovery", backup.exists())
    }
}
