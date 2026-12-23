package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answers are shortened copies of what Radarr 7.0.3 and Sonarr 4.0.20 said in a trial. */
class BlockedImportsTest {
    private val cliff = """{"id":2,"title":"The Further Mis-Adventures of Cliff Booth","year":2026}"""
    private val name = "Untitled Cliff Booth Movie (2026) [1080p] [WEBRip] [YTS.GG - YTS.BZ]"

    private fun record(title: String, known: String?, indexer: String = "", state: String = "importBlocked", id: String = "AB12") =
        """{"id":1,"title":"$title","status":"completed","trackedDownloadState":"$state","downloadId":"$id","indexer":"$indexer"""" +
            (known?.let { ""","movieId":${JSONObject(it).getInt("id")}""" } ?: "") + "}"

    private fun file(path: String, title: String?, rejections: String = "", key: String = "movie", id: String = "AB12", more: String = "") =
        """{"path":"$path","quality":{"quality":{"id":3,"name":"WEBRip-1080p"}},"languages":[{"id":1,"name":"English"}],"downloadId":"$id",
            "rejections":[$rejections]$more${title?.let { ""","$key":$it""" } ?: ""}}"""

    private val unknown = """{"reason":"Unknown Movie","type":"permanent"}"""

    private fun radarr(queue: String, files: String, movies: String = "[$cliff]", id: String = "AB12") = FakeRest(
        "/movie" to movies, "/manualimport?downloadId=$id&filterExistingFiles=true" to "[$files]").apply {
        answers["GET /queue?page=1&pageSize=200&includeMovie=true&includeUnknownMovieItems=true"] = { """{"records":[$queue]}""" }
        // Radarr answers in the order asked, without the title.
        answers["POST /manualimport"] = { body -> JSONArray(JSONArray(body).rows().map { JSONObject().put("path", it.getString("path")).put("rejections", JSONArray()) }).toString() }
    }

    private fun FakeRest.imported(): List<JSONObject> = writes.filter { it.first == "POST /command" }.map { JSONObject(it.second!!) }
        .onEach { assertEquals("ManualImport", it.getString("name")); assertEquals("auto", it.getString("importMode")) }.flatMap { it.getJSONArray("files").rows() }

    @Test fun aFilmFoundByItsNumberIsImportedWhenItsNameIsAkin() {
        val api = radarr(record(name, cliff), file("/dl/$name/film.mp4", cliff))
        assertEquals(listOf(name), BlockedImports("radarr", api).run())
        val sent = api.imported().single()
        assertEquals(2, sent.getInt("movieId"))
        assertEquals("AB12", sent.getString("downloadId"))
        assertEquals("WEBRip-1080p", sent.getJSONObject("quality").getJSONObject("quality").getString("name"))
    }

    @Test fun aStrangeNameWaitsForTheUserUnlessItIsFromYts() {
        val strange = "Completely Other Thing (2026) [1080p]"
        fun api(title: String, indexer: String) = radarr(record(title, cliff, indexer), file("/dl/x/film.mp4", cliff))
        assertTrue(BlockedImports("radarr", api(strange, "Some site (Prowlarr)")).run().isEmpty())
        assertEquals(1, BlockedImports("radarr", api(strange, "YTS (Prowlarr)")).run().size)
        assertTrue("another year", BlockedImports("radarr", api("Completely Other Thing (2019) [1080p]", "YTS (Prowlarr)")).run().isEmpty())
    }

    @Test fun aDownloadTheServiceKnowsNothingOfNeedsTheExactName() {
        val exact = "The Further Mis Adventures of Cliff Booth 2026 1080p WEB"
        val api = radarr(record(exact, null), file("/dl/x/film.mp4", null, unknown))
        assertEquals(1, BlockedImports("radarr", api).run().size)
        assertEquals(2, api.imported().single().getInt("movieId"))
        assertTrue(BlockedImports("radarr", radarr(record(name, null), file("/dl/x/film.mp4", null, unknown))).run().isEmpty())
    }

    @Test fun aPickByHandIsCertain() {
        val api = radarr(record("Something 1999", null), file("/dl/x/film.mp4", null, unknown))
        assertEquals(1, BlockedImports("radarr", api) { if (it == "AB12") 2 else 0 }.run().size)
        assertEquals(2, api.imported().single().getInt("movieId"))
    }

    @Test fun oneFilmIsOneFile() {
        val sample = """{"reason":"Sample","type":"permanent"}"""
        val two = radarr(record(name, cliff), file("/dl/a/1.mp4", cliff) + "," + file("/dl/a/2.mp4", cliff))
        assertTrue(BlockedImports("radarr", two).run().isEmpty())
        val withSample = radarr(record(name, cliff), file("/dl/a/sample.mp4", cliff, sample) + "," + file("/dl/a/2.mp4", cliff))
        assertEquals(1, BlockedImports("radarr", withSample).run().size)
        assertEquals("/dl/a/2.mp4", withSample.imported().single().getString("path"))
    }

    @Test fun whatTheServiceRefusesStays() {
        val api = radarr(record(name, cliff), file("/dl/a/1.mp4", cliff, """{"reason":"Not enough free space","type":"temporary"}"""))
        assertTrue(BlockedImports("radarr", api).run().isEmpty())
        assertTrue(BlockedImports("radarr", radarr(record(name, cliff, state = "importPending"), file("/dl/a/1.mp4", cliff))).run().isEmpty())
        val later = radarr(record(name, cliff), file("/dl/a/1.mp4", cliff))
        assertTrue(BlockedImports("radarr", later).run { false }.isEmpty())
        assertTrue(later.writes.isEmpty())
    }

    @Test fun ofASeasonTheEpisodesThatAreReadyAreImported() {
        val dragon = """{"id":5,"title":"House of the Dragon","year":2022}"""
        fun episode(n: Int) = ""","episodes":[{"id":${100 + n},"seasonNumber":1,"episodeNumber":$n}]"""
        val api = FakeRest("/series" to "[$dragon]", "/manualimport?downloadId=AB12&filterExistingFiles=true" to "[" +
            file("/dl/s/e1.mkv", dragon, key = "series", more = episode(1)) + "," + file("/dl/s/e2.mkv", dragon, """{"reason":"Not an upgrade"}""", "series", more = episode(2)) + "," +
            file("/dl/s/extra.mkv", dragon, """{"reason":"Invalid season or episode"}""", "series") + "]")
        api.answers["GET /queue?page=1&pageSize=200&includeSeries=true&includeUnknownSeriesItems=true"] = {
            """{"records":[${(1..2).joinToString(",") { record("GOT House of the Dragon S01", null).dropLast(1) + ""","seriesId":5}""" }}]}""" }
        assertEquals("one download, two episodes in the queue", 1, BlockedImports("sonarr", api).run().size)
        val sent = api.imported().single()
        assertEquals("/dl/s/e1.mkv", sent.getString("path"))
        assertEquals("[101]", sent.getJSONArray("episodeIds").toString())
        assertEquals(5, sent.getInt("seriesId"))
    }

    @Test fun theScreenGetsTheTitleFromTheQueueAndAProposalForTheRest() {
        val far = """{"id":3,"title":"Wonka","year":2023}"""
        val api = radarr(record(name, cliff), file("/dl/a/film.mp4", cliff), "[$cliff,$far]")
        fun folder(vararg files: String) { api.answers["GET /manualimport?folder=%2Fdl&filterExistingFiles=true"] = { files.joinToString(",", "[", "]") } }
        folder(file("/dl/a/film.mp4", null, unknown, id = ""), file("/dl/Wonka.2023.1080p/w.mp4", null, unknown, id = ""), file("/dl/Willy Wonka 2023 1080p/w.mp4", null, unknown, id = ""),
            file("/dl/Nothing Like It 2020/n.mp4", null, unknown, id = ""))
        val found = BlockedImports("radarr", api).scan("/dl", true).files.associateBy { it.path }
        assertEquals(2, found["/dl/a/film.mp4"]!!.match!!.id)
        assertEquals("AB12", found["/dl/a/film.mp4"]!!.downloadId)
        assertTrue(found["/dl/a/film.mp4"]!!.ready)
        val exact = found["/dl/Wonka.2023.1080p/w.mp4"]!!
        assertTrue(exact.match!!.id == 3 && exact.ready)
        val guess = found["/dl/Willy Wonka 2023 1080p/w.mp4"]!!
        assertTrue(guess.match!!.id == 3 && guess.guess)
        assertFalse("a proposal waits for the user's yes", guess.ready)
        assertNull(found["/dl/Nothing Like It 2020/n.mp4"]!!.match)
        // Another folder shows only what is in it.
        folder()
        assertTrue(BlockedImports("radarr", api).scan("/dl", false).files.isEmpty())
        assertEquals(1, BlockedImports("radarr", api).scan("/dl", true).files.size)
    }
}
