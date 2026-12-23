package com.medram.aurelserver.shots

import com.medram.aurelserver.RadarrTabView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ArrShots {
    private fun movie(id: Int, title: String, year: Int, has: Boolean, mon: Boolean = true) = JSONObject()
        .put("id", id).put("title", title).put("year", year).put("hasFile", has).put("monitored", mon).put("runtime", 118)
        .put("status", "released").put("studio", "A24").put("sizeOnDisk", if (has) 2_340_000_000L else 0L)
        .put("overview", "A heist goes wrong in a small town, and the crew has one night to fix it before the police arrive.")
        .put("movieFile", if (has) JSONObject().put("id", id).put("size", 2_340_000_000L)
            .put("quality", JSONObject().put("quality", JSONObject().put("name", "WEBDL-1080p"))) else JSONObject.NULL)

    private val list = JSONArray().put(movie(1, "How to Rob a Bank", 2026, false)).put(movie(2, "Fjord", 2026, true))
        .put(movie(3, "The Long Night", 2024, true)).put(movie(4, "Paper Moon", 1973, false, mon = false))
        .put(movie(5, "Dune: Part Two", 2024, true))

    /** A 720p release that waits for 1080p, a download, and a finished one the service is not sure of. */
    @Test fun radarrQueue() = queue("radarr_queue", Shots.activity())

    @Test @Config(qualifiers = "en-ldltr-w320dp-h720dp-xhdpi", sdk = [34])
    fun radarrQueueOnASmallPhone() = queue("radarr_queue_small", Shots.activity(arabic = false))

    private fun queue(name: String, a: androidx.appcompat.app.AppCompatActivity) {
        fun quality(name: String, resolution: Int) = JSONObject().put("quality", JSONObject().put("name", name).put("resolution", resolution))
        val v = RadarrTabView(a)
        v.previewQueue(JSONObject().put("totalRecords", 3).put("records", JSONArray()
            .put(JSONObject().put("id", 1).put("movieId", 7).put("movie", movie(7, "مغامرات كليف بوث", 2026, false)).put("status", "delay")
                .put("title", "Untitled Cliff Booth Movie (2026) [720p] [WEBRip] [YTS.GG - YTS.BZ]").put("quality", quality("WEBRip-720p", 720))
                .put("size", 1_400_000_000L).put("sizeleft", 1_400_000_000L).put("timeleft", "10:19:56.4192568").put("protocol", "torrent"))
            .put(JSONObject().put("id", 2).put("movieId", 1).put("movie", movie(1, "How to Rob a Bank", 2026, false)).put("status", "downloading")
                .put("title", "How.to.Rob.a.Bank.2026.1080p.WEBRip.x265").put("quality", quality("WEBRip-1080p", 1080)).put("downloadClient", "qBittorrent")
                .put("size", 2_400_000_000L).put("sizeleft", 900_000_000L).put("timeleft", "00:12:40").put("protocol", "torrent"))
            .put(JSONObject().put("id", 3).put("movieId", 2).put("movie", movie(2, "Fjord", 2026, false)).put("status", "completed").put("trackedDownloadState", "importBlocked")
                .put("trackedDownloadStatus", "warning").put("title", "Untitled Fjord Project (2026) [1080p]").put("quality", quality("WEBRip-1080p", 1080)).put("downloadClient", "qBittorrent")
                .put("size", 2_100_000_000L).put("sizeleft", 0).put("protocol", "torrent").put("statusMessages", JSONArray().put(JSONObject().put("messages",
                    JSONArray().put("Found matching movie via grab history, but release was matched to movie by ID. Manual Import required.")))))))
        Shots.view(a, name, v.root)
    }

    @Test fun radarrList() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, false); Shots.view(a, "radarr_list", v.root) }
    @Test fun radarrGrid() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, true); Shots.view(a, "radarr_grid", v.root) }
    @Test fun radarrDetail() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, false, movie(2, "Fjord", 2026, true)); Shots.view(a, "radarr_detail", v.root) }
}
