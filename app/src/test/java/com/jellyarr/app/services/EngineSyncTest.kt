package com.jellyarr.app.services

import com.jellyarr.app.ui.downloads.Aria2Backend
import com.jellyarr.app.ui.downloads.DState
import com.jellyarr.app.ui.downloads.DownloadsModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSyncTest {

    @Test
    fun limitsSurviveTransmissionToAria2AndBack() {
        val session = JSONObject().put("speed-limit-down-enabled", true).put("speed-limit-down", 2048)
            .put("speed-limit-up-enabled", false).put("speed-limit-up", 100)
            .put("download-queue-enabled", true).put("download-queue-size", 4).put("peer-limit-per-torrent", 150)
        val l = DownloadEngine.Limits.fromTransmission(session)
        assertEquals(DownloadEngine.Limits(2048, 0, 4, 150), l)

        val a = l.toAria2()
        assertEquals("2048K", a.getString("max-overall-download-limit"))
        assertEquals("0", a.getString("max-overall-upload-limit"))
        assertEquals("4", a.getString("max-concurrent-downloads"))
        assertEquals("150", a.getString("bt-max-peers"))

        // aria2 reports limits in bytes per second
        val fromAria2 = DownloadEngine.Limits.fromAria2(JSONObject().put("max-overall-download-limit", (2048 * 1024).toString())
            .put("max-overall-upload-limit", "0").put("max-concurrent-downloads", "4").put("bt-max-peers", "150"))
        assertEquals(l, fromAria2)

        val t = fromAria2.toTransmission()
        assertTrue(t.getBoolean("speed-limit-down-enabled"))
        assertEquals(2048, t.getInt("speed-limit-down"))
        assertFalse(t.getBoolean("speed-limit-up-enabled"))
        assertEquals(4, t.getInt("download-queue-size"))
    }

    private fun aria2Json(status: String, total: Long, done: Long, files: List<String>, name: String? = null) = JSONObject()
        .put("gid", "2089b05ecca3d829").put("status", status)
        .put("totalLength", total.toString()).put("completedLength", done.toString())
        .put("downloadSpeed", "1000").put("uploadSpeed", "0").put("dir", "/dl/radarr")
        .put("infoHash", "ABCDEF0123456789ABCDEF0123456789ABCDEF01")
        .put("files", JSONArray(files.map { JSONObject().put("path", it) }))
        .apply { if (name != null) put("bittorrent", JSONObject().put("info", JSONObject().put("name", name))) }

    @Test
    fun aria2ItemsMapToListStates() {
        val active = Aria2Downloads.parse(aria2Json("active", 1000, 250, listOf("/dl/radarr/Movie (2020)/m.mkv"), "Movie (2020)"), 0)
        assertEquals("Movie (2020)", active.name)
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", active.infoHash)
        assertFalse(active.finished)
        val item = DownloadsModel.fromAria2(Aria2Backend.idOf(active.gid), active)
        assertEquals(DState.ACTIVE, item.state)
        assertEquals(0.25, item.progress, 1e-9)
        assertEquals(750L / 1000L, item.eta)

        val paused = DownloadsModel.fromAria2(1, Aria2Downloads.parse(aria2Json("paused", 1000, 10, listOf("/dl/x.mkv")), 1))
        assertEquals(DState.PAUSED, paused.state)
        assertTrue(paused.isStopped)

        val complete = DownloadsModel.fromAria2(2, Aria2Downloads.parse(aria2Json("complete", 1000, 1000, listOf("/dl/x.mkv")), 2))
        assertEquals(DState.COMPLETED, complete.state)

        val err = Aria2Downloads.parse(aria2Json("error", 1000, 10, listOf("/dl/x.mkv")).put("errorMessage", "No peers"), 3)
        assertEquals(DState.FAILED, DownloadsModel.fromAria2(3, err).state)
        assertFalse("a failed half download is not finished: it must not be imported", err.finished)

        val meta = Aria2Downloads.parse(aria2Json("active", 0, 0, listOf("[METADATA]Some.Show.S01")), 4)
        assertTrue(meta.isMetadataOnly)
        assertEquals("Some.Show.S01", meta.name)
    }

    @Test
    fun gidIdsAreStableAndPositive() {
        val a = Aria2Backend.idOf("2089b05ecca3d829")
        assertEquals(a, Aria2Backend.idOf("2089b05ecca3d829"))
        assertTrue(a >= 0)
        assertTrue(a != Aria2Backend.idOf("2089b05ecca3d82a"))
    }
}
