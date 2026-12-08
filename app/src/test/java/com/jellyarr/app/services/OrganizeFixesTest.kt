package com.jellyarr.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What 4.2.0 fixed in the organizer: subtitles, replaced files, leftovers, folders the library already has. */
class OrganizeFixesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun write(f: File, size: Int, fill: Int = 1): File {
        f.parentFile.mkdirs()
        f.writeBytes(ByteArray(size) { fill.toByte() })
        return f
    }

    private fun roots(): Pair<File, File> = File(tmp.root, "Movies").apply { mkdirs() } to File(tmp.root, "TV").apply { mkdirs() }

    @Test
    fun subtitlesTravelWithTheVideoAndTakeItsName() {
        val (mv, tv) = roots()
        val dl = File(tmp.root, "dl")
        val rel = File(dl, "Heat.1995.1080p.BluRay")
        val video = write(File(rel, "Heat.1995.1080p.BluRay.mkv"), 100)
        write(File(rel, "Heat.1995.1080p.BluRay.ar.srt"), 5)
        write(File(rel, "Subs/2_English.srt"), 5)
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(video, rel.name, null, dl)), mv, tv)
        assertEquals(2, plan[0].sidecars.size)
        val r = OrganizeExecutor.run(plan, true, OrganizeExecutor.Conflict.SKIP, null, null, null)
        assertTrue(r[0].ok())
        assertTrue(File(mv, "Heat (1995)/Heat (1995).mkv").isFile)
        assertTrue(File(mv, "Heat (1995)/Heat (1995).ar.srt").isFile)
        assertTrue(File(mv, "Heat (1995)/Heat (1995).English.srt").isFile)
    }

    @Test
    fun emptyReleaseFolderIsRemovedAfterAMoveButNotTheDownloadRoot() {
        val (mv, tv) = roots()
        val dl = File(tmp.root, "dl")
        val rel = File(dl, "Up.2009.720p")
        val video = write(File(rel, "Up.2009.720p.mkv"), 50)
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(video, rel.name, null, dl)), mv, tv)
        OrganizeExecutor.run(plan, true, OrganizeExecutor.Conflict.SKIP, null, null, null)
        assertFalse(rel.exists())
        assertTrue(dl.isDirectory)
    }

    @Test
    fun replacedFileGoesToTheTrashAndUndoBringsItBack() {
        val (mv, tv) = roots()
        val journal = OrganizeJournal(File(tmp.root, "journal.json"))
        val old = write(File(mv, "Alien (1979)/Alien (1979).mkv"), 10, 7)
        val src = write(File(tmp.root, "dl/Alien.1979.mkv"), 30, 8)
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(src, null)), mv, tv)
        val r = OrganizeExecutor.run(plan, true, OrganizeExecutor.Conflict.REPLACE, journal, null, null)
        assertTrue(r[0].ok())
        assertEquals(30, old.length())
        val trash = File(mv, OrganizeExecutor.TRASH_DIR)
        assertTrue(trash.walk().any { it.isFile && it.length() == 10L })

        assertNull(journal.undo(journal.list()[0]))
        assertEquals("the old file is back", 10, old.length())
        assertEquals(30, src.length())
    }

    @Test
    fun trashOlderThanAWeekIsPurged() {
        val (mv, _) = roots()
        val now = System.currentTimeMillis()
        val oldRun = File(mv, "${OrganizeExecutor.TRASH_DIR}/${now - 8L * 24 * 3600_000}")
        val newRun = File(mv, "${OrganizeExecutor.TRASH_DIR}/${now - 3600_000}")
        write(File(oldRun, "a.mkv"), 1)
        write(File(newRun, "b.mkv"), 1)
        OrganizeExecutor.purgeTrash(mv, now)
        assertFalse(oldRun.exists())
        assertTrue(newRun.exists())
    }

    @Test
    fun aMovieWithoutAYearJoinsTheExistingFolder() {
        val (mv, tv) = roots()
        File(mv, "Heat (1995)").mkdirs()
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(File("/dl/Heat.1080p.mkv"), null)), mv, tv)
        assertEquals("Heat (1995)/Heat (1995).mkv", plan[0].relativeTo(mv))
    }

    @Test
    fun aDifferentYearIsADifferentMovie() {
        val (mv, tv) = roots()
        File(mv, "Dune (1984)").mkdirs()
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(File("/dl/Dune.2021.mkv"), null)), mv, tv)
        assertEquals("Dune (2021)/Dune (2021).mkv", plan[0].relativeTo(mv))
    }

    @Test
    fun theSeasonFolderTheSeriesHasIsReusedWhateverItsSpelling() {
        val (mv, tv) = roots()
        File(tv, "Dark/Season 1").mkdirs()
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(File("/dl/Dark.S01E03.mkv"), null)), mv, tv)
        assertEquals("Dark/Season 1/Dark - S01E03.mkv", plan[0].relativeTo(tv))
    }

    @Test
    fun specialsGoToTheSpecialsFolder() {
        val (mv, tv) = roots()
        File(tv, "Dark/Season 01").mkdirs()
        val plan = OrganizePlanner.plan(listOf(OrganizePlanner.Input(File("/dl/Dark.S00E01.mkv"), null)), mv, tv)
        assertEquals("Dark/Specials/Dark - S00E01.mkv", plan[0].relativeTo(tv))
    }

    @Test
    fun aSeasonPackFileWithoutAnEpisodeNumberIsFlaggedForReview() {
        val (mv, tv) = roots()
        val plan = OrganizePlanner.plan(
            listOf(OrganizePlanner.Input(File("/dl/Show.S02.1080p/featurette.mkv"), "Show.S02.1080p")), mv, tv,
        )
        assertTrue(plan[0].needsReview())
    }

    @Test
    fun sonarrSeasonFolderFollowsItsNamingSettings() {
        assertEquals("Season 1", ImportMatching.sonarrSeasonFolder("Season {season}", null, 1))
        assertEquals("Season 01", ImportMatching.sonarrSeasonFolder("Season {season:00}", null, 1))
        assertEquals("Specials", ImportMatching.sonarrSeasonFolder("Season {season}", "", 0))
        assertEquals("Extras", ImportMatching.sonarrSeasonFolder("Season {season}", "Extras", 0))
        assertNull("unknown tokens fall back", ImportMatching.sonarrSeasonFolder("{Series Title} S{season}", null, 2))
    }

    @Test
    fun leftoversOfADeletedDownloadGoButNotAnotherVideoOrTheRoot() {
        val root = File(tmp.root, "Downloads/radarr")
        val rel = File(root, "Heat.1995.1080p")
        write(File(rel, "Heat.nfo"), 3)
        write(File(rel, "Subs/en.srt"), 3)
        TransmissionAutoCleanup.removeLeftovers(rel, listOf(root.absolutePath))
        assertFalse(rel.exists())
        assertTrue(root.isDirectory)

        val other = File(root, "Pack")
        write(File(other, "b.mkv"), 21 * 1024 * 1024)
        TransmissionAutoCleanup.removeLeftovers(other, listOf(root.absolutePath))
        assertTrue("a folder with a video stays", other.exists())
    }
}
