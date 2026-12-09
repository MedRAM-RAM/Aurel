package com.jellyarr.app.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The old shell script's rules, and where it went wrong. */
class OrganizePlannerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun movies(): File = tmp.newFolder("Movies")

    private fun tv(): File = tmp.newFolder("TV")

    private fun inputs(vararg names: String): List<OrganizePlanner.Input> =
        names.map { OrganizePlanner.Input(File("/dl/$it"), null) }

    private fun rel(p: OrganizePlanner.Plan, root: File): String = p.relativeTo(root)

    @Test
    fun oneSeasonGoesStraightIntoTheSeriesFolder() {
        val tv = tv()
        val r = OrganizePlanner.plan(inputs("The.Boys.S03E01.1080p.mkv", "The.Boys.S03E02.1080p.mkv"), movies(), tv)
        assertEquals("The Boys/The Boys - S03E01.mkv", rel(r[0], tv))
        assertEquals("The Boys/The Boys - S03E02.mkv", rel(r[1], tv))
    }

    @Test
    fun severalSeasonsGetSeasonFolders() {
        val tv = tv()
        val r = OrganizePlanner.plan(inputs("Dark.S01E01.mkv", "Dark.S02E03.mkv", "Dark.S02E04.mkv"), movies(), tv)
        assertEquals("Dark/Season 01/Dark - S01E01.mkv", rel(r[0], tv))
        assertEquals("Dark/Season 02/Dark - S02E03.mkv", rel(r[1], tv))
        assertEquals("Dark/Season 02/Dark - S02E04.mkv", rel(r[2], tv))
    }

    @Test
    fun aSeasonAlreadyInTheLibraryCountsAsAnotherSeason() {
        val tv = tv()
        assertTrue(File(tv, "Dark/Season 01").mkdirs())
        val r = OrganizePlanner.plan(inputs("Dark.S02E01.mkv"), movies(), tv)
        assertEquals("Dark/Season 02/Dark - S02E01.mkv", rel(r[0], tv))
    }

    @Test
    fun anExistingSeriesFolderWithAYearIsReused() {
        val tv = tv()
        assertTrue(File(tv, "Stranger Things (2016)/Season 01").mkdirs())
        val r = OrganizePlanner.plan(inputs("stranger.things.s01e09.mkv"), movies(), tv)
        assertEquals("Stranger Things (2016)/Season 01/Stranger Things - S01E09.mkv", rel(r[0], tv))
    }

    @Test
    fun differentSeriesAreCountedSeparately() {
        val tv = tv()
        val r = OrganizePlanner.plan(inputs("Dark.S01E01.mkv", "Dark.S02E01.mkv", "Lupin.S01E01.mkv"), movies(), tv)
        assertTrue(rel(r[1], tv).startsWith("Dark/Season 02/"))
        assertEquals("Lupin/Lupin - S01E01.mkv", rel(r[2], tv))
    }

    @Test
    fun numberOnlyEpisodeInASeasonFolderTakesTheSeriesFromTheFolder() {
        val tv = tv()
        val l = listOf(OrganizePlanner.Input(File("/dl/Breaking.Bad.S02.1080p/E05.mkv"), "Breaking.Bad.S02.1080p"))
        val r = OrganizePlanner.plan(l, movies(), tv)
        assertEquals("Breaking Bad/Breaking Bad - S02E05.mkv", rel(r[0], tv))
    }

    @Test
    fun moviesGoToTheirOwnFolder() {
        val mv = movies()
        val r = OrganizePlanner.plan(inputs("Dune.Part.Two.2024.2160p.WEB-DL.mkv"), mv, tv())
        assertFalse(r[0].episode)
        assertEquals("Dune Part Two (2024)/Dune Part Two (2024).mkv", rel(r[0], mv))
    }

    @Test
    fun illegalCharactersAreRemoved() {
        assertEquals("Mission Impossible", OrganizePlanner.fileSafe("Mission: Impossible?"))
        assertEquals("Unknown", OrganizePlanner.fileSafe(" ... "))
    }

    @Test
    fun reportsWhenTheSameFileIsAlreadyThere() {
        val mv = movies()
        val src = tmp.newFile("Inception.2010.1080p.mkv")
        src.writeBytes(byteArrayOf(1, 2, 3))
        val dst = File(mv, "Inception (2010)/Inception (2010).mkv")
        assertTrue(dst.parentFile!!.mkdirs())
        dst.writeBytes(byteArrayOf(9, 9, 9))
        val p = OrganizePlanner.plan(listOf(OrganizePlanner.Input(src, null)), mv, tv())[0]
        assertTrue(p.exists)
        assertTrue(p.sameFile)
    }
}
