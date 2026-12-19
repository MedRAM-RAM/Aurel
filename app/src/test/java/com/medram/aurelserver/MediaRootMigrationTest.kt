package com.medram.aurelserver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaRootMigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val from = "/storage/emulated/0/JellyarrMedia"
    private val to = "/storage/emulated/0/AurelServerMedia"

    @Test fun bencodeLengthsAreRecomputed() {
        val old = "d9:save_path${"$from/Downloads/sonarr".length}:$from/Downloads/sonarr4:name3:abc5:filesl1:a2:bci7eee"
        val want = "d9:save_path${"$to/Downloads/sonarr".length}:$to/Downloads/sonarr4:name3:abc5:filesl1:a2:bci7eee"
        val out = MediaRootMigration.rewriteBencode(old.toByteArray(), from, to)
        assertArrayEquals(want.toByteArray(), out)
    }

    @Test fun bencodeWithoutThePathIsLeftAlone() {
        assertNull(MediaRootMigration.rewriteBencode("d4:name3:abce".toByteArray(), from, to))
        assertNull(MediaRootMigration.rewriteBencode("not bencode $from".toByteArray(), from, to))
    }

    @Test fun treeRewritesTextAndResumeFilesAndSkipsLogs() {
        val dir = tmp.newFolder("home")
        val conf = File(dir, "qBittorrent/qBittorrent.conf").apply { parentFile!!.mkdirs(); writeText("Session\\DefaultSavePath=$from/Downloads/torrents") }
        val resume = File(dir, "BT_backup/a.fastresume").apply { parentFile!!.mkdirs(); writeBytes("d9:save_path${from.length}:${from}e".toByteArray()) }
        val log = File(dir, "logs/x.log").apply { parentFile!!.mkdirs(); writeText(from) }
        val n = MediaRootMigration.rewriteTree(dir, listOf(from to to, "/sdcard/JellyarrMedia" to "/sdcard/AurelServerMedia"))
        assertEquals(2, n)
        assertEquals("Session\\DefaultSavePath=$to/Downloads/torrents", conf.readText())
        assertEquals("d9:save_path${to.length}:${to}e", resume.readText())
        assertTrue(log.readText().contains("JellyarrMedia"))
        assertFalse(File(dir, "BT_backup/a.fastresume.rewrite.tmp").exists())
    }
}
