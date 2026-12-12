package com.medram.aurelserver.shots

import com.medram.aurelserver.TransmissionTabView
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
class TransmissionShots {
    private val torrent = JSONObject().put("id", 7).put("name", "Fjord.2026.1080p.WEB-DL.x265-GRP").put("status", 4)
        .put("percentDone", 0.43).put("sizeWhenDone", 2_340_000_000L).put("leftUntilDone", 1_330_000_000L)
        .put("rateDownload", 3_200_000L).put("rateUpload", 120_000L).put("eta", 420).put("uploadRatio", 0.12)
        .put("peersConnected", 23).put("peersSendingToUs", 9).put("peersGettingFromUs", 2).put("error", 0)
        .put("downloadDir", "/storage/emulated/0/AurelServerMedia/Downloads/radarr").put("hashString", "9f2c1d0aa3b4c5d6e7f80910a1b2c3d4e5f60718")
        .put("files", JSONArray().put(JSONObject().put("name", "Fjord.2026.1080p.mkv").put("length", 2_300_000_000L).put("bytesCompleted", 990_000_000L))
            .put(JSONObject().put("name", "Fjord.2026.1080p.en.srt").put("length", 90_000L).put("bytesCompleted", 90_000L)))
        .put("fileStats", JSONArray().put(JSONObject().put("wanted", true).put("priority", 0).put("bytesCompleted", 990_000_000L))
            .put(JSONObject().put("wanted", false).put("priority", 0).put("bytesCompleted", 90_000L)))

    @Test fun detail() { val a = Shots.activity(); val v = TransmissionTabView(a); v.preview(torrent); Shots.view(a, "transmission_detail", v.root) }

    @Test fun speed() {
        val a = Shots.activity()
        val v = TransmissionTabView(a)
        val stats = JSONObject().put("downloadSpeed", 3_200_000L).put("uploadSpeed", 120_000L).put("activeTorrentCount", 2)
            .put("pausedTorrentCount", 1).put("torrentCount", 3)
            .put("current-stats", JSONObject().put("downloadedBytes", 4_100_000_000L).put("uploadedBytes", 600_000_000L)
                .put("filesAdded", 5L).put("secondsActive", 7200L))
        v.previewSpeed(JSONObject(), stats)
        Shots.view(a, "transmission_speed", v.root)
    }
}
