package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Test

class SonarrMissingSearchTest {
    private fun episode(id: Int, series: Int, season: Int) = SonarrMissingSearch.MissingEpisode().apply { episodeId = id; seriesId = series; this.season = season }
    private fun searches(missing: List<SonarrMissingSearch.MissingEpisode>, vararg fresh: SonarrMissingSearch.MissingEpisode) =
        SonarrMissingSearch.searches(missing, fresh.toList()).map { s -> s.remove("name").toString() + " " + s.keys().asSequence().sorted().joinToString { "$it=${s.get(it)}" } }

    @Test fun withNothingNewSonarrSearchesForAll() {
        assertEquals(listOf("MissingEpisodeSearch monitored=true"), searches(listOf(episode(1, 1, 1), episode(2, 1, 1))))
    }

    @Test fun anEpisodeOfTonightIsLeftOut() {
        val tonight = episode(9, 2, 3)
        val missing = listOf(episode(1, 1, 1), episode(2, 1, 1), episode(3, 1, 2), episode(8, 2, 3), episode(7, 2, 3), tonight)
        assertEquals(listOf("SeasonSearch seasonNumber=1, seriesId=1", "EpisodeSearch episodeIds=[3,8,7]"), searches(missing, tonight))
        assertEquals(emptyList<String>(), searches(listOf(tonight), tonight))
    }
}
