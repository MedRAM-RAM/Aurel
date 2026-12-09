package com.jellyarr.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

/** Move / copy with the three conflict policies, the journal and undo. */
class OrganizeExecutorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var downloads: File
    private lateinit var movies: File
    private lateinit var tv: File
    private lateinit var journal: OrganizeJournal

    @Before
    fun setUp() {
        downloads = tmp.newFolder("Downloads")
        movies = tmp.newFolder("Movies")
        tv = tmp.newFolder("TV")
        journal = OrganizeJournal(File(tmp.root, "journal.json"))
    }

    private fun file(name: String, bytes: Int, fill: Int): File {
        val f = File(downloads, name)
        f.writeBytes(ByteArray(bytes) { fill.toByte() })
        return f
    }

    private fun plan(vararg files: File): List<OrganizePlanner.Plan> =
        OrganizePlanner.plan(files.map { OrganizePlanner.Input(it, null) }, movies, tv)

    @Test
    fun moveCreatesTheFoldersAndJournalsIt() {
        val src = file("Inception.2010.1080p.mkv", 1000, 1)
        val r = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null)
        assertEquals("done", r[0].status)
        val dst = File(movies, "Inception (2010)/Inception (2010).mkv")
        assertTrue(dst.isFile)
        assertFalse(src.exists())
        assertEquals(1, journal.list().size)
    }

    @Test
    fun copyKeepsTheOriginal() {
        val src = file("Dark.S01E01.mkv", 500, 2)
        OrganizeExecutor.run(plan(src), false, OrganizeExecutor.Conflict.SKIP, journal, null, null)
        assertTrue(src.exists())
        assertTrue(File(tv, "Dark/Dark - S01E01.mkv").isFile)
        assertFalse("no temporary file left", File(tv, "Dark/.Dark - S01E01.mkv.partial").exists())
    }

    @Test
    fun conflictSkipReplaceKeepBoth() {
        val dst = File(movies, "Heat (1995)/Heat (1995).mkv")
        assertTrue(dst.parentFile!!.mkdirs())
        dst.writeBytes(byteArrayOf(9, 9))
        val src = file("Heat.1995.1080p.mkv", 100, 5)

        val skip = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null)[0]
        assertEquals("skipped", skip.status)
        assertTrue(src.exists())
        assertEquals(2, dst.length())

        val both = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.KEEP_BOTH, journal, null, null)[0]
        assertEquals("done", both.status)
        assertEquals("Heat (1995) (2).mkv", both.finalDestination.name)
        assertEquals(2, dst.length())

        val src2 = file("Heat.1995.1080p.mkv", 100, 6)
        val rep = OrganizeExecutor.run(plan(src2), true, OrganizeExecutor.Conflict.REPLACE, journal, null, null)[0]
        assertEquals("done", rep.status)
        assertEquals(100, dst.length())
    }

    @Test
    fun undoMoveRestoresTheFileAndRemovesTheFoldersItMade() {
        val src = file("Se7en.1995.mkv", 300, 3)
        OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null)
        val movieDir = File(movies, "Se7en (1995)")
        assertTrue(movieDir.isDirectory)

        assertNull(journal.undo(journal.list()[0]))
        assertTrue(src.isFile)
        assertEquals(300, src.length())
        assertFalse("the folder the move created is gone", movieDir.exists())
        assertTrue(journal.list()[0].undone)
        assertNotNull("a second undo is refused", journal.undo(journal.list()[0]))
    }

    @Test
    fun undoCopyDeletesOnlyAnUnchangedCopy() {
        val src = file("Up.2009.mkv", 200, 4)
        OrganizeExecutor.run(plan(src), false, OrganizeExecutor.Conflict.SKIP, journal, null, null)
        val dst = File(movies, "Up (2009)/Up (2009).mkv")
        FileOutputStream(dst, true).use { it.write(1) }   // changed since
        assertNotNull(journal.undo(journal.list()[0]))
        assertTrue(dst.exists())
        assertTrue(src.exists())
    }

    @Test
    fun undoRefusesWhenTheOriginalPlaceIsTaken() {
        val src = file("Alien.1979.mkv", 100, 7)
        OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null)
        file("Alien.1979.mkv", 10, 8)   // something else now lives at the old path
        assertNotNull(journal.undo(journal.list()[0]))
        assertTrue(File(movies, "Alien (1979)/Alien (1979).mkv").exists())
    }

    @Test
    fun cancelStopsBeforeTheNextFile() {
        val a = file("A.Movie.2001.mkv", 10, 1)
        val b = file("B.Movie.2002.mkv", 10, 1)
        var calls = 0
        val r = OrganizeExecutor.run(plan(a, b), true, OrganizeExecutor.Conflict.SKIP, journal,
            { _, _, _ -> calls++ }, { calls >= 1 })
        assertEquals(1, r.size)
        assertTrue(b.exists())
    }

    @Test
    fun missingSourceIsReportedNotThrown() {
        val src = file("Gone.2000.mkv", 10, 1)
        val p = plan(src)
        assertTrue(src.delete())
        assertEquals("failed", OrganizeExecutor.run(p, true, OrganizeExecutor.Conflict.SKIP, journal, null, null)[0].status)
    }
}
