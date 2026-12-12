package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrManualImportTest {

    private val quality = JSONObject().put("quality", JSONObject().put("id", 3).put("name", "WEBRip-1080p")).put("revision", JSONObject().put("version", 1))

    private fun movieCandidate(path: String, movieId: Int?, rejections: JSONArray = JSONArray()) = JSONObject()
        .put("path", path).put("relativePath", path.substringAfterLast('/')).put("size", 2_000_000_000L)
        .put("quality", quality).put("languages", JSONArray().put(JSONObject().put("id", 1).put("name", "English")))
        .put("releaseGroup", "Rapta").put("downloadId", "ABC123")
        .put("rejections", rejections)
        .also { if (movieId != null) it.put("movie", JSONObject().put("id", movieId).put("title", "How to Rob a Bank").put("year", 2026)) }

    @Test
    fun parsesAMatchedMovieAndBuildsTheCommandEntry() {
        val list = ArrManualImport.parse(ArrManualImport.RADARR, JSONArray().put(movieCandidate("/dl/radarr/How.to.Rob.a.Bank.mkv", 259)))
        assertEquals(1, list.size)
        val c = list[0]
        assertTrue(c.ready)
        assertEquals("WEBRip-1080p", c.quality)
        assertEquals("How to Rob a Bank (2026)", c.match!!.label(ArrManualImport.RADARR))

        val f = ArrManualImport.toImportFile(c, c.match)!!
        assertEquals("/dl/radarr/How.to.Rob.a.Bank.mkv", f.getString("path"))
        assertEquals(259, f.getInt("movieId"))
        assertEquals("ABC123", f.getString("downloadId"))
        assertEquals("Rapta", f.getString("releaseGroup"))
        assertEquals("WEBRip-1080p", f.getJSONObject("quality").getJSONObject("quality").getString("name"))
        assertFalse(f.has("seriesId"))
    }

    @Test
    fun anUnmatchedFileCannotBeImportedUntilAMovieIsChosen() {
        val c = ArrManualImport.parse(ArrManualImport.RADARR, JSONArray().put(movieCandidate("/dl/radarr/x.mkv", null)))[0]
        assertFalse(c.ready)
        assertNull(ArrManualImport.toImportFile(c, c.match))
        val f = ArrManualImport.toImportFile(c, ArrManualImport.Match(7, "Other", 2020))
        assertEquals(7, f!!.getInt("movieId"))
    }

    @Test
    fun rejectionsAreKeptAndMakeTheFileNotReady() {
        val rej = JSONArray().put(JSONObject().put("reason", "Not an upgrade for existing movie file(s)").put("type", "permanent"))
        val c = ArrManualImport.parse(ArrManualImport.RADARR, JSONArray().put(movieCandidate("/dl/radarr/a.mkv", 1, rej)))[0]
        assertFalse(c.ready)
        assertEquals(1, c.rejections.size)
        assertTrue(c.rejections[0].permanent)
        // the user can still choose to import it: the service decides
        assertNotNull(ArrManualImport.toImportFile(c, c.match))
    }

    @Test
    fun readyFilesComeFirst() {
        val arr = JSONArray()
            .put(movieCandidate("/dl/radarr/b-unmatched.mkv", null))
            .put(movieCandidate("/dl/radarr/c-matched.mkv", 3))
        val list = ArrManualImport.parse(ArrManualImport.RADARR, arr)
        assertEquals("c-matched.mkv", list[0].name)
    }

    @Test
    fun aSeriesNeedsEpisodesAndSendsTheirIds() {
        val o = JSONObject().put("path", "/dl/sonarr/Show.S01E02.mkv").put("quality", quality)
            .put("series", JSONObject().put("id", 12).put("title", "Show").put("year", 2024))
            .put("episodes", JSONArray()
                .put(JSONObject().put("id", 102).put("seasonNumber", 1).put("episodeNumber", 2).put("title", "Two"))
                .put(JSONObject().put("id", 101).put("seasonNumber", 1).put("episodeNumber", 1).put("title", "One")))
            .put("releaseType", "singleEpisode")
        val c = ArrManualImport.parse(ArrManualImport.SONARR, JSONArray().put(o))[0]
        assertTrue(c.ready)
        assertEquals("Show (2024) · S01E01, S01E02", c.match!!.label(ArrManualImport.SONARR))
        val f = ArrManualImport.toImportFile(c, c.match)!!
        assertEquals(12, f.getInt("seriesId"))
        assertEquals("[101,102]", f.getJSONArray("episodeIds").toString())
        assertEquals("singleEpisode", f.getString("releaseType"))

        val noEpisodes = ArrManualImport.Match(12, "Show", 2024)
        assertNull(ArrManualImport.toImportFile(c, noEpisodes))
    }

    @Test
    fun queueItemsWaitingForAnImportKeepTheirReasons() {
        val q = JSONObject().put("records", JSONArray()
            .put(JSONObject().put("downloadId", "abc123").put("title", "How.to.Rob.a.Bank").put("trackedDownloadState", "importBlocked")
                .put("statusMessages", JSONArray().put(JSONObject().put("title", "x")
                    .put("messages", JSONArray().put("One or more movies expected in this release were not imported or missing")))))
            .put(JSONObject().put("downloadId", "def").put("trackedDownloadState", "downloading")))
        val w = ArrManualImport.waiting(q)
        assertEquals(1, w.size)
        val item = w["ABC123"]!!
        assertEquals("importBlocked", item.state)
        assertEquals("One or more movies expected in this release were not imported or missing", item.messages[0])
    }
}
