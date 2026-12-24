package com.medram.aurelserver.gateway

import android.content.Context
import com.medram.aurelserver.discover.DiscoverRepository
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Asking for titles and following them through the gateway, with small stand-ins for Radarr, Sonarr and Cinemeta. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GatewayApiTest {
    /** Answers "METHOD /path" (without the query) from [says], 404 for the rest, and writes down what it was asked. */
    private class Stand : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        val says = ConcurrentHashMap<String, String>()
        val asked: MutableList<Pair<String, String>> = Collections.synchronizedList(ArrayList())

        init {
            Thread {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: Throwable) { break }
                    Thread { runCatching { s.use(::serve) } }.start()
                }
            }.start()
        }

        private fun serve(s: java.net.Socket) {
            val (head, early) = HttpHead.read(s.getInputStream()) ?: return
            val body = ByteArrayOutputStream().apply { write(early) }
            val length = head.header("Content-Length")?.toInt() ?: 0
            while (body.size() < length) {
                val part = ByteArray(length - body.size())
                val n = s.getInputStream().read(part)
                if (n < 0) break
                body.write(part, 0, n)
            }
            asked += "${head.method} ${head.target}" to body.toString("UTF-8")
            val text = says["${head.method} ${head.target.substringBefore('?')}"]
            val bytes = (text ?: "{\"message\":\"nothing here\"}").toByteArray()
            s.getOutputStream().apply {
                write("HTTP/1.1 ${if (text == null) 404 else 200} X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes)
                flush()
            }
        }

        fun body(call: String) = JSONObject(asked.last { it.first.startsWith(call) }.second)
        fun did(call: String) = asked.count { it.first.startsWith(call) }
        override fun close() = socket.close()
    }

    private lateinit var ctx: Context
    private lateinit var radarr: Stand
    private lateinit var sonarr: Stand
    private lateinit var web: Stand
    private lateinit var api: GatewayApi
    private val admin = Caller("u1", "Ali", admin = true, mayAsk = true)
    private val guest = Caller("u2", "Sara", admin = false, mayAsk = true)

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        radarr = Stand()
        sonarr = Stand()
        web = Stand()
        val r = { RadarrApi("key", radarr.url) }
        val s = { SonarrApi("key", sonarr.url) }
        api = GatewayApi(ctx, r, s, DiscoverRepository(ctx, r, s, web.url))
        for (a in listOf(radarr, sonarr)) {
            a.says["GET /rootfolder"] = """[{"id":1,"path":"/media"}]"""
            a.says["GET /qualityprofile"] = """[{"id":4,"name":"HD"}]"""
            a.says["POST /command"] = "{}"
        }
        radarr.says["GET /movie"] = "[]"
        sonarr.says["GET /series"] = "[]"
    }

    @After
    fun tearDown() = listOf(radarr, sonarr, web).forEach { it.close() }

    private fun get(name: String, query: String = "", who: Caller = admin) = api.handle(who, "GET", name, query, "").let { it.first to JSONObject(it.second) }
    private fun post(name: String, body: String, who: Caller = admin) = api.handle(who, "POST", name, "", body).let { it.first to JSONObject(it.second) }
    private fun JSONObject.items() = getJSONArray("items").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    private fun film(id: Int, imdb: String, file: Boolean, monitored: Boolean = true) =
        """{"id":$id,"tmdbId":$id,"imdbId":"$imdb","title":"Spring","year":2019,"hasFile":$file,"monitored":$monitored,"isAvailable":true,"added":"2026-12-0${id}T00:00:00Z",
        "inCinemas":"2026-11-20T00:00:00Z","digitalRelease":"2027-01-05T00:00:00Z","images":[{"coverType":"poster","url":"/MediaCover/1/poster.jpg?apikey=no","remoteUrl":"https://image.tmdb.org/t/p/original/p.jpg"}]}"""

    private fun show(id: Int, files: Int, aired: Int, monitored: Boolean = true, second: Boolean = false) =
        """{"id":$id,"imdbId":"tt000$id","title":"Harbour","year":2024,"status":"continuing","monitored":$monitored,"monitorNewItems":"none","added":"2026-11-01T00:00:00Z","images":[],
        "statistics":{"episodeFileCount":$files,"episodeCount":$aired,"percentOfEpisodes":${if (aired > 0) files * 100 / aired else 0}},"seasons":[{"seasonNumber":0,"monitored":false},
        {"seasonNumber":1,"monitored":true,"statistics":{"episodeFileCount":$files,"episodeCount":$aired,"totalEpisodeCount":10}},{"seasonNumber":2,"monitored":$second}]}"""

    @Test
    fun saysWhoMayDoWhat() {
        val (_, info) = get("info", who = guest)
        assertEquals(GatewayApi.LEVEL, info.getInt("api"))
        assertTrue(info.getBoolean("request"))
        assertFalse(info.getBoolean("manage"))
        assertEquals(403 to "not_admin", post("cancel", "{}", guest).let { it.first to it.second.getString("reason") })
        val child = guest.copy(mayAsk = false)
        for (name in listOf("discover", "title", "wanted")) assertEquals("not_allowed", get(name, who = child).second.getString("reason"))
        assertEquals("not_allowed", post("request", """{"imdb":"tt0001"}""", child).second.getString("reason"))
        assertEquals(200, get("downloads", who = child).first)
        assertEquals(404, get("nothing").first)
    }

    @Test
    fun aReleaseIsPickedByHand() {
        radarr.says["GET /movie"] = "[${film(7, "tt7777", false)}]"
        radarr.says["GET /release"] = """[{"guid":"a","indexerId":3,"indexer":"Site","title":"Spring.2019.1080p.WEB-DL.x265","quality":{"quality":{"name":"WEBDL-1080p","resolution":1080,"source":"webdl"}},
            "size":2000000000,"ageHours":30.6,"seeders":12,"leechers":1,"languages":[{"id":1,"name":"English"},{"id":0,"name":"Unknown"}],"protocol":"torrent","rejected":true,"rejections":["Not wanted"],
            "downloadUrl":"http://127.0.0.1:9696/3/download?apikey=secret","magnetUrl":"magnet:?xt=1"},{"title":"without an id"}]"""
        radarr.says["POST /release"] = "{}"
        assertEquals(403 to "not_admin", get("releases", "imdb=tt7777", guest).let { it.first to it.second.getString("reason") })
        val (code, answer) = get("releases", "imdb=tt7777")
        assertEquals(200, code)
        val one = answer.items().single()
        assertEquals(listOf("a", 1080, "webdl", 30L, 12, false), listOf(one["guid"], one["lines"], one["source"], one.getLong("hours"), one["seeders"], one["fits"]))
        assertEquals("[\"English\"]", one.getJSONArray("languages").toString())
        assertEquals("Not wanted", one.getJSONArray("why").getString(0))
        assertFalse("a key or a link left the server", answer.toString().contains("apikey") || answer.toString().contains("magnet"))
        assertTrue(radarr.asked.any { it.first == "GET /release?movieId=7" })

        assertEquals("not_admin", post("grab", """{"imdb":"tt7777","guid":"a","indexerId":3}""", guest).second.getString("reason"))
        assertEquals(200, post("grab", """{"imdb":"tt7777","guid":"a","indexerId":3}""").first)
        assertEquals("a" to 3, radarr.body("POST /release").let { it.getString("guid") to it.getInt("indexerId") })
        assertEquals("gone", get("releases", "imdb=tt9999").second.getString("reason"))
    }

    @Test
    fun theReleasesOfASeriesAreThoseOfASeasonOrAnEpisode() {
        sonarr.says["GET /series"] = "[${show(1, 0, 8)}]"
        sonarr.says["GET /episode"] = """[{"id":41,"seasonNumber":1,"episodeNumber":2},{"id":42,"seasonNumber":2,"episodeNumber":2}]"""
        sonarr.says["GET /release"] = """[{"guid":"p","indexerId":1,"title":"Harbour.S02","fullSeason":true,"rejected":false},{"guid":"e","indexerId":1,"title":"Harbour.S02E02","episodeNumbers":[2]}]"""
        assertEquals(400, get("releases", "imdb=tt0001").first)
        assertEquals(listOf(true, false), get("releases", "imdb=tt0001&season=2").second.items().map { it.getBoolean("whole") })
        assertTrue(sonarr.asked.any { it.first == "GET /release?seriesId=1&seasonNumber=2" })
        assertEquals(200, get("releases", "imdb=tt0001&season=2&episode=2").first)
        assertTrue(sonarr.asked.any { it.first == "GET /release?episodeId=42" })
        assertEquals("gone", get("releases", "imdb=tt0001&season=2&episode=9").second.getString("reason"))
    }

    @Test
    fun aQuietRequestSearchesForNothing() {
        sonarr.says["GET /series"] = "[${show(1, 0, 8)}]"
        sonarr.says["GET /series/1"] = show(1, 0, 8)
        sonarr.says["PUT /series/1"] = "{}"
        radarr.says["GET /movie/lookup"] = "[${film(0, "tt7777", false).replace("\"tmdbId\":0", "\"tmdbId\":77")}]"
        radarr.says["POST /movie"] = """{"id":9}"""
        assertEquals(200, post("request", """{"imdb":"tt7777","type":"movie","name":"Spring","quiet":true}""").first)
        assertFalse(radarr.body("POST /movie").getJSONObject("addOptions").getBoolean("searchForMovie"))
        assertEquals(200, post("request", """{"imdb":"tt0001","type":"series","name":"Harbour","seasons":[2],"quiet":true}""").first)
        assertEquals(0, sonarr.did("POST /command") + radarr.did("POST /command"))
    }

    @Test
    fun aFilmIsAskedForAndThenWaitedFor() {
        radarr.says["GET /movie/lookup"] = "[${film(0, "tt7777", false).replace("\"tmdbId\":0", "\"tmdbId\":77")}]"
        radarr.says["POST /movie"] = """{"id":9}"""
        val (code, answer) = post("request", """{"imdb":"tt7777","type":"movie","name":"Spring"}""", guest)
        assertEquals(200, code)
        assertEquals(9, answer.getInt("id"))
        val sent = radarr.body("POST /movie")
        assertEquals("/media", sent.getString("rootFolderPath"))
        assertTrue(sent.getJSONObject("addOptions").getBoolean("searchForMovie"))

        web.says["GET /catalog/movie/top.json"] = """{"metas":[{"imdb_id":"tt7777","name":"Spring"},{"imdb_id":"tt8888","name":"Other"}]}"""
        assertEquals(listOf("wanted", "none"), get("discover").second.items().map { it.getString("state") })
    }

    @Test
    fun aFilmThatIsHereIsNotFetchedAgain() {
        radarr.says["GET /movie"] = "[${film(3, "tt0003", true)}]"
        radarr.says["GET /movie/3"] = film(3, "tt0003", true)
        assertEquals("available", post("request", """{"imdb":"tt0003"}""").second.getString("state"))
        assertEquals(0, radarr.did("POST /"))
    }

    @Test
    fun aFilmNobodyWaitedForIsWaitedForAgain() {
        radarr.says["GET /movie"] = "[${film(3, "tt0003", false, monitored = false)}]"
        radarr.says["GET /movie/3"] = film(3, "tt0003", false, monitored = false)
        radarr.says["PUT /movie/3"] = "{}"
        web.says["GET /meta/movie/tt0003.json"] = """{"meta":{"name":"Spring"}}"""
        assertEquals("none", get("title", "imdb=tt0003").second.getString("state"))
        assertEquals(200, post("request", """{"imdb":"tt0003"}""").first)
        assertTrue(radarr.body("PUT /movie/3").getBoolean("monitored"))
        assertEquals("MoviesSearch", radarr.body("POST /command").getString("name"))
    }

    @Test
    fun moreSeasonsOfASeriesThatIsHere() {
        sonarr.says["GET /series"] = "[${show(5, 10, 10)}]"
        sonarr.says["GET /series/5"] = show(5, 10, 10)
        sonarr.says["PUT /series/5"] = "{}"
        assertEquals(200, post("request", """{"imdb":"tt0005","type":"series","seasons":[2]}""").first)
        val seasons = sonarr.body("PUT /series/5").getJSONArray("seasons")
        assertEquals(listOf(false, true, true), (0 until 3).map { seasons.getJSONObject(it).getBoolean("monitored") })
        val search = sonarr.body("POST /command")
        assertEquals("SeasonSearch", search.getString("name"))
        assertEquals(2, search.getInt("seasonNumber"))
    }

    @Test
    fun onlyWhatComesOutLater() {
        sonarr.says["GET /series"] = "[${show(5, 10, 10)}]"
        sonarr.says["GET /series/5"] = show(5, 10, 10)
        sonarr.says["PUT /series/5"] = "{}"
        post("request", """{"imdb":"tt0005","type":"series","what":"future"}""")
        assertEquals("all", sonarr.body("PUT /series/5").getString("monitorNewItems"))
        assertEquals(0, sonarr.did("POST /command"))
    }

    @Test
    fun aNewSeriesWithPickedSeasons() {
        sonarr.says["GET /series/lookup"] = "[${show(0, 0, 0)}]"
        sonarr.says["POST /series"] = show(6, 0, 0)
        sonarr.says["PUT /series/6"] = "{}"
        assertEquals(6, post("request", """{"imdb":"tt0000","type":"series","name":"Harbour","seasons":[1]}""").second.getInt("id"))
        val seasons = sonarr.body("PUT /series/6").getJSONArray("seasons")
        assertEquals(listOf(false, true, false), (0 until 3).map { seasons.getJSONObject(it).getBoolean("monitored") })
    }

    private val pack = """{"records":[
        {"id":11,"downloadId":"AB","episodeId":101,"size":4000,"sizeleft":1000,"status":"downloading","trackedDownloadState":"downloading","trackedDownloadStatus":"ok","timeleft":"00:10:00",
         "series":${"{\"imdbId\":\"tt0005\",\"title\":\"Harbour\",\"images\":[]}"},"episode":{"seasonNumber":2,"episodeNumber":2,"title":"B"}},
        {"id":12,"downloadId":"AB","episodeId":100,"size":4000,"sizeleft":1000,"status":"downloading","trackedDownloadState":"downloading","trackedDownloadStatus":"ok",
         "series":${"{\"imdbId\":\"tt0005\",\"title\":\"Harbour\",\"images\":[]}"},"episode":{"seasonNumber":2,"episodeNumber":1,"title":"A"}},
        {"id":13,"downloadId":"CD","episodeId":120,"size":1000,"sizeleft":1000,"status":"warning","trackedDownloadStatus":"warning",
         "series":${"{\"imdbId\":\"tt0005\",\"title\":\"Harbour\",\"images\":[]}"},"episode":{"seasonNumber":3,"episodeNumber":4,"title":"C"}}]}"""

    @Test
    fun aSeasonIsOneDownload() {
        sonarr.says["GET /queue"] = pack
        radarr.close()
        val (_, answer) = get("downloads", who = guest)
        val (season, one) = answer.items()
        assertEquals("S02E01-E02", season.getString("sub"))
        assertEquals("[1,2]", season.getJSONArray("episodes").toString())
        assertEquals(75.0, season.getDouble("progress"), 0.01)
        assertEquals(4000.0, season.getDouble("size"), 0.01)
        assertEquals("S03E04 C", one.getString("sub"))
        assertTrue(one.getBoolean("warning"))
        assertEquals("[\"radarr\"]", answer.getJSONArray("unavailable").toString())
    }

    @Test
    fun aCancelledDownloadDoesNotComeBack() {
        sonarr.says["GET /queue"] = pack
        sonarr.says["PUT /episode/monitor"] = "{}"
        sonarr.says["DELETE /queue/11"] = "{}"
        assertEquals(200, post("cancel", """{"service":"sonarr","id":11}""").first)
        val left = sonarr.body("PUT /episode/monitor")
        assertEquals(setOf(100, 101), left.getJSONArray("episodeIds").let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() })
        assertFalse(left.getBoolean("monitored"))
        val gone = sonarr.asked.last { it.first.startsWith("DELETE") }.first
        assertTrue(gone, gone.contains("removeFromClient=true") && gone.contains("blocklist=false") && gone.contains("skipRedownload=true"))
        assertEquals("gone", post("cancel", """{"service":"sonarr","id":99}""").second.getString("reason"))
    }

    @Test
    fun anotherCopyIsLookedFor() {
        radarr.says["GET /queue"] = """{"records":[{"id":21,"downloadId":"EF","movieId":3}]}"""
        radarr.says["DELETE /queue/21"] = "{}"
        assertEquals(200, post("another", """{"service":"radarr","id":21}""").first)
        val gone = radarr.asked.last { it.first.startsWith("DELETE") }.first
        assertTrue(gone, gone.contains("blocklist=true") && gone.contains("skipRedownload=false"))
    }

    @Test
    fun takingARequestBackKeepsWhatIsHere() {
        radarr.says["GET /movie"] = "[${film(3, "tt0003", false)}]"
        radarr.says["GET /movie/3"] = film(3, "tt0003", false)
        radarr.says["DELETE /movie/3"] = "{}"
        sonarr.says["GET /series"] = "[${show(5, 4, 10)}]"
        sonarr.says["GET /series/5"] = show(5, 4, 10)
        sonarr.says["PUT /series/5"] = "{}"
        assertEquals(200, post("forget", """{"imdb":"tt0003"}""").first)
        assertTrue(radarr.asked.last { it.first.startsWith("DELETE") }.first.contains("deleteFiles=false"))
        assertEquals(200, post("forget", """{"imdb":"tt0005"}""").first)
        assertEquals(0, sonarr.did("DELETE"))
        assertFalse(sonarr.body("PUT /series/5").getBoolean("monitored"))
    }

    @Test
    fun whatIsStillWaitedFor() {
        radarr.says["GET /movie"] = "[${film(3, "tt0003", false)},${film(4, "tt0004", true)},${film(6, "tt0006", false, monitored = false)}]"
        sonarr.says["GET /series"] = "[${show(5, 4, 10)},${show(7, 10, 10)},${show(8, 0, 0)}]"
        val items = get("wanted", who = guest).second.items()
        assertEquals(listOf("tt0003", "tt0005", "tt0008"), items.map { it.getString("imdb") })
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", items[0].getString("poster"))
        assertEquals("2027-01-05", items[0].getString("home"))
        assertEquals("2026-11-20", items[0].getString("cinema"))
        assertEquals(4, items[1].getInt("have"))
        assertFalse(api.handle(guest, "GET", "wanted", "", "").second.contains("apikey"))
    }

    @Test
    fun aSeriesWithItsSeasons() {
        sonarr.says["GET /series"] = "[${show(5, 4, 8)}]"
        sonarr.says["GET /series/5"] = show(5, 4, 8)
        web.says["GET /meta/series/tt0005.json"] = """{"meta":{"name":"Harbour","runtime":"48 min","cast":["A","B"],"trailers":[{"source":"abcdefghijk","type":"Trailer"}],
            "videos":[{"season":0,"released":"2024-01-01T00:00:00Z"},{"season":1,"released":"2024-01-01T00:00:00Z"},{"season":2,"released":"2025-02-01T00:00:00Z"},{"season":2,"released":"2999-02-01T00:00:00Z"}]}}"""
        val (code, t) = get("title", "type=series&imdb=tt0005")
        assertEquals(200, code)
        assertEquals("wanted", t.getString("state"))
        assertEquals("abcdefghijk", t.getString("trailer"))
        assertEquals(48, t.getInt("minutes"))
        val (one, two) = t.getJSONArray("seasons").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.also { assertEquals(2, it.size) }
        assertEquals(listOf(4, 10), listOf(one.getInt("have"), one.getInt("total")))
        assertTrue(one.getBoolean("wanted"))
        assertEquals(listOf(1, 2), listOf(two.getInt("aired"), two.getInt("total")))
        assertFalse(two.getBoolean("wanted"))
        assertEquals("2025", two.getString("year"))
    }

    @Test
    fun aTitleIsKnownWithoutTheWeb() {
        web.close()
        radarr.says["GET /movie/lookup"] = "[${film(0, "tt0009", false)}]"
        val (code, t) = get("title", "imdb=tt0009")
        assertEquals(200, code)
        assertEquals("Spring", t.getString("name"))
        assertEquals("none", t.getString("state"))
        assertEquals("2027-01-05", t.getString("home"))
        assertEquals("", t.getString("item"))
        assertEquals("bad_id", get("title", "imdb=../etc").second.getString("reason"))
    }

    @Test
    fun namesInAnyLanguageAreFound() {
        radarr.says["GET /movie/lookup"] = JSONArray().put(JSONObject(film(0, "tt0009", false))).put(JSONObject(film(0, "", false))).toString()
        val (_, found) = get("discover", "type=movie&search=" + java.net.URLEncoder.encode("ربيع", "UTF-8"))
        assertEquals(listOf("tt0009"), found.items().map { it.getString("imdb") })
        assertEquals(0, web.asked.size)
        // An English name goes to Cinemeta first, and to Radarr only when that knows nothing.
        get("discover", "type=movie&search=spring")
        assertEquals(1, web.asked.size)
        assertEquals(2, radarr.did("GET /movie/lookup"))
    }

    @Test
    fun wholeListsComeInPages() {
        web.says["GET /catalog/series/top/genre=Drama&skip=0.json"] = """{"metas":[{"imdb_id":"tt0001","name":"A"},{"imdb_id":"x","name":"B"}]}"""
        val (_, page) = get("discover", "type=series&page=1&genre=Drama")
        assertEquals(2, page.getInt("next"))
        assertEquals(1, page.items().size)
        assertEquals("no_internet", get("discover", "type=series&page=1&skip=2").second.getString("reason"))
    }

    @Test
    fun aServiceThatIsOffIsNamed() {
        radarr.close()
        sonarr.says["GET /rootfolder"] = "[]"
        sonarr.says["GET /series/lookup"] = "[${show(0, 0, 0)}]"
        assertEquals("off", post("request", """{"imdb":"tt0001"}""").second.getString("reason"))
        assertEquals("no_folder", post("request", """{"imdb":"tt0000","type":"series"}""").second.getString("reason"))
        sonarr.says["GET /series/lookup"] = "[]"
        assertEquals("unknown_title", post("request", """{"imdb":"tt0000","type":"series"}""").second.getString("reason"))
    }
}
