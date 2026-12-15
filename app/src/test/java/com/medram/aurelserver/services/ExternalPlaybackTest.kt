package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPlaybackTest {

    @Test fun episodeInTitle() {
        val t = ExternalPlayback.parse("Breaking Bad S02E05")!!
        assertEquals("Breaking Bad", t.name)
        assertEquals(2, t.season)
        assertEquals(5, t.episode)
        assertTrue(t.isEpisode)
    }

    @Test fun episodeVariants() {
        assertEquals(3, ExternalPlayback.parse("The.Expanse.S03.E07.1080p")!!.season)
        assertEquals("The Expanse", ExternalPlayback.parse("The.Expanse.S03E07")!!.name)
        val x = ExternalPlayback.parse("Dark - 2x05 - Lost and Found")!!
        assertEquals("Dark", x.name)
        assertEquals(5, x.episode)
    }

    @Test fun episodeInSubtitle() {
        val t = ExternalPlayback.parse("Severance", "Season 2 • Episode 4")!!
        assertEquals("Severance", t.name)
        assertEquals(2, t.season)
        assertEquals(4, t.episode)
    }

    @Test fun movieWithYear() {
        val t = ExternalPlayback.parse("Inception (2010)")!!
        assertEquals("Inception", t.name)
        assertEquals(2010, t.year)
        assertFalse(t.isEpisode)
    }

    @Test fun plainTitleIsAMovie() {
        val t = ExternalPlayback.parse("  Dune: Part Two ")!!
        assertEquals("Dune: Part Two", t.name)
        assertFalse(t.isEpisode)
        assertNull(ExternalPlayback.parse("   "))
    }

    @Test fun normalizeIgnoresPunctuationAndCase() {
        assertEquals(ExternalPlayback.normalize("Dune: Part Two"), ExternalPlayback.normalize("dune part two"))
        assertNotNull(ExternalPlayback.normalize("WALL·E"))
    }
}
