package com.jellyarr.app.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class NoticeStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(): File = File(tmp.root, "notices.json")

    @Test
    fun addsNewestFirstAndCountsUnread() {
        val s = NoticeStore(file())
        s.add("download", "Download finished", "A", 1_000)
        s.add("download", "Download finished", "B", 2_000)
        assertEquals(listOf("B", "A"), s.all().map { it.text })
        assertEquals(2, s.unread())
    }

    @Test
    fun sameNoticeWithinWindowIsDroppedButLaterOneIsKept() {
        val s = NoticeStore(file(), dedupeMs = 60_000)
        assertNotNull(s.add("service", "Service stopped unexpectedly", "Sonarr", 0))
        assertNull(s.add("service", "Service stopped unexpectedly", "Sonarr", 30_000))
        assertNotNull(s.add("service", "Service stopped unexpectedly", "Radarr", 30_000))
        assertNotNull(s.add("service", "Service stopped unexpectedly", "Sonarr", 70_000))
        assertEquals(3, s.all().size)
    }

    @Test
    fun keepsOnlyTheNewestUpToTheCap() {
        val s = NoticeStore(file(), max = 3)
        for (i in 1..5) s.add("download", "t", "n$i", i * 100_000L)
        assertEquals(listOf("n5", "n4", "n3"), s.all().map { it.text })
    }

    @Test
    fun markReadRemoveAndClear() {
        val s = NoticeStore(file())
        val a = s.add("update", "Update available", "v1", 0)!!
        val b = s.add("update", "Update available", "v2", 1)!!
        s.markRead(a.id)
        assertEquals(1, s.unread())
        s.markAllRead()
        assertEquals(0, s.unread())
        s.remove(b.id)
        assertEquals(listOf(a.id), s.all().map { it.id })
        s.clear()
        assertTrue(s.all().isEmpty())
    }

    @Test
    fun survivesRestartAndKeepsIdsUnique() {
        val f = file()
        val first = NoticeStore(f)
        val a = first.add("import", "Files imported", "3", 0)!!
        first.markRead(a.id)
        val again = NoticeStore(f)
        assertEquals(1, again.all().size)
        assertEquals(0, again.unread())
        val b = again.add("import", "Files imported", "4", 1_000_000)!!
        assertTrue(b.id > a.id)
    }

    @Test
    fun corruptFileStartsEmpty() {
        val f = file()
        f.writeText("not json{")
        val s = NoticeStore(f)
        assertTrue(s.all().isEmpty())
        assertNotNull(s.add("network", "Internet is back", "", 0))
    }
}
