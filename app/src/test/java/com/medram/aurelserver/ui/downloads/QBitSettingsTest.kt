package com.medram.aurelserver.ui.downloads

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QBitSettingsTest {
    private val prefs = JSONObject()
        .put("save_path", "/sdcard/Aurel/torrents").put("listen_port", 6881).put("dht", true).put("pex", true)
        .put("lsd", true).put("upnp", true).put("encryption", 0).put("max_connec", 500).put("max_connec_per_torrent", 100)
        .put("max_uploads", 20).put("max_uploads_per_torrent", 4).put("queueing_enabled", true)
        .put("max_active_downloads", 3).put("max_active_uploads", 3).put("max_active_torrents", 5)
        .put("max_ratio", 1.0).put("max_seeding_time", 1440).put("max_ratio_act", 0).put("disk_io_type", 0)
        .put("memory_working_set_limit", 512)

    private fun form() = QBitSettings(JSONObject().put("prefs", prefs))

    @Test fun untouchedFormChangesNothing() = assertEquals(0, form().changes().length())

    @Test fun onlyEditedValuesAreSent() {
        val f = form()
        f.port.value = "51413"
        f.dht.value = false
        f.diskIo.intValue = 2
        val c = f.changes()
        assertEquals(3, c.length())
        assertEquals(51413, c.getInt("listen_port"))
        assertFalse(c.getBoolean("dht"))
        assertEquals(2, c.getInt("disk_io_type"))
    }

    /** The app's own default is qBittorrent's newest value: saving another setting must not turn it into the one before it. */
    @Test fun everyDiskAccessOfQbittorrentIsKnown() {
        val f = QBitSettings(JSONObject().put("prefs", JSONObject(prefs.toString()).put("disk_io_type", 3)))
        assertEquals("Plain reads and writes (recommended)", QBitSettings.DISK_IO[f.diskIo.intValue])
        f.dht.value = false
        assertFalse(f.changes().has("disk_io_type"))
    }

    @Test fun limitActionUsesQbittorrentCodes() {
        val f = form()
        f.limitAction.intValue = QBitSettings.ACTION_LABELS.indexOf("Remove the torrent and its files")
        assertEquals(3, f.changes().getInt("max_ratio_act"))
    }
}
