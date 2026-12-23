package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMatchTest {
    private fun title(id: Int, title: String, year: Int, vararg other: String, folder: String = "") = TitleMatch.title(
        JSONObject().put("id", id).put("title", title).put("year", year).put("path", if (folder.isEmpty()) "" else "/media/Movies/$folder")
            .put("alternateTitles", JSONArray(other.map { JSONObject().put("title", it) })))

    /** The film of the report: Radarr shows it in Arabic, and its site still uses the working title. */
    private val cliff = title(7, "مغامرات كليف بوث", 2026, folder = "The Further Mis-Adventures of Cliff Booth (2026)")
    private val dune = title(1, "Dune", 2021, "Dune: Part One")
    private val library = listOf(cliff, dune, title(2, "Dune", 1984), title(3, "1917", 2019), title(4, "Blade Runner 2049", 2017),
        title(5, "Wonder Woman 1984", 2020), title(6, "Amélie", 2001, "Le Fabuleux Destin d'Amélie Poulain"), title(8, "The Batman", 2022))

    @Test fun aWorkingTitleIsProposedButNotTakenForTheName() {
        val release = "Untitled Cliff Booth Movie (2026) [720p] [WEBRip] [YTS.GG - YTS.BZ]"
        assertTrue(TitleMatch.akin(release, cliff))
        assertNull(TitleMatch.exact(release, library))
        assertEquals(cliff.id, library.maxByOrNull { TitleMatch.likeness(release, it) }!!.id)
    }

    @Test fun theLatinNameComesFromTheFolder() {
        assertEquals("The Further Mis-Adventures of Cliff Booth", cliff.latin)
        assertEquals("", dune.latin)
        assertEquals(cliff.id, TitleMatch.exact("The.Further.Mis-Adventures.of.Cliff.Booth.2026.1080p.WEBRip.x264.AAC5.1-[YTS.MX].mp4", library)?.id)
    }

    @Test fun theSameNameNeedsTheYear() {
        assertEquals(1, TitleMatch.exact("Dune.2021.1080p.BluRay.x264-SPARKS.mkv", library)?.id)
        assertEquals(2, TitleMatch.exact("Dune (1984) [1080p]", library)?.id)
        assertNull("two films of that name", TitleMatch.exact("Dune.1080p.BluRay.x264", library))
        assertEquals(1, TitleMatch.exact("Dune Part One 2021 2160p WEB-DL", library)?.id)
    }

    @Test fun oneYearApartIsTheSameFilmAndTwoAreNot() {
        assertEquals(8, TitleMatch.exact("The.Batman.2021.1080p.WEB", library)?.id)
        assertNull(TitleMatch.exact("The.Batman.2004.1080p.WEB", library))
        assertFalse(TitleMatch.akin("The.Batman.2004.1080p.WEB", library.last()))
    }

    @Test fun aYearInTheNameIsNotTheYearOfTheFilm() {
        assertEquals(3, TitleMatch.exact("1917.2019.1080p.BluRay", library)?.id)
        assertEquals(4, TitleMatch.exact("Blade.Runner.2049.2017.1080p", library)?.id)
        assertEquals(5, TitleMatch.exact("Wonder Woman 1984 [2020] 1080p", library)?.id)
        assertEquals(5, TitleMatch.exact("Wonder.Woman.1984.1080p.WEBRip", library)?.id)
        assertFalse("the film of 1984 is not the one of 2021", TitleMatch.akin("Dune.1984.1080p", dune))
    }

    @Test fun accentsSitesAndOtherNamesDoNotMatter() {
        assertEquals(6, TitleMatch.exact("[ www.Site.org ] - Amelie.2001.1080p.BluRay", library)?.id)
        assertEquals(6, TitleMatch.exact("Le Fabuleux Destin d Amelie Poulain AKA Amelie 2001 1080p", library)?.id)
    }

    @Test fun commonWordsProveNothing() {
        assertFalse(TitleMatch.akin("The Movie of the Season 2022 1080p", library.last()))
        assertNull(TitleMatch.likely("Completely.Other.Thing.2021.1080p.WEB.x264-X", library))
        assertEquals(0.0, TitleMatch.likeness("The Show 2021", dune), 0.0)
    }

    @Test fun aSeriesIsReadUpToItsEpisode() {
        val dragon = title(9, "House of the Dragon", 2022)
        assertEquals(9, TitleMatch.exact("House.of.the.Dragon.S02E03.1080p.WEB.h264-ETHEL.mkv", listOf(dragon))?.id)
        assertTrue(TitleMatch.akin("GOT Prequel House of the Dragon S01E02 1080p WEB h264-X", dragon))
        assertFalse(TitleMatch.akin("Das Haus des Drachen S01E03 1080p WEB h264-X", dragon))
        assertEquals(10, TitleMatch.exact("[Group] One Piece - 1071 [1080p].mkv", listOf(dragon, title(10, "One Piece", 1999)))?.id)
    }
}
