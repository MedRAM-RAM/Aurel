package com.medram.aurelserver.ui.downloads

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.page.Block
import org.json.JSONObject
import java.util.Locale

/**
 * qBittorrent's own settings (its Web API preferences), shown instead of Transmission's when qBittorrent is the
 * download client. [info] carries "prefs", "transfer" and "version" from QBit's "qbit-prefs" call.
 */
internal class QBitSettings(info: JSONObject) {
    private val p = info.optJSONObject("prefs") ?: JSONObject()
    private val transfer = info.optJSONObject("transfer") ?: JSONObject()
    private val version = info.optString("version")

    private fun text(key: String, def: String = "") = mutableStateOf(p.optString(key, def))
    private fun num(key: String, def: Int) = mutableStateOf(p.optInt(key, def).toString())
    private fun on(key: String, def: Boolean = false) = mutableStateOf(p.optBoolean(key, def))

    val savePath = text("save_path")
    val tempOn = on("temp_path_enabled")
    val tempPath = text("temp_path")
    val addStopped = on("add_stopped_enabled")
    val preallocate = on("preallocate_all")
    val qbExt = on("incomplete_files_ext")

    val port = num("listen_port", 6881)
    val upnp = on("upnp", true)
    val maxConn = num("max_connec", 500)
    val maxConnTorrent = num("max_connec_per_torrent", 100)
    val maxUploads = num("max_uploads", 20)
    val maxUploadsTorrent = num("max_uploads_per_torrent", 4)

    val dht = on("dht", true)
    val pex = on("pex", true)
    val lsd = on("lsd", true)
    val encryption = mutableIntStateOf(p.optInt("encryption", 0).coerceIn(0, 2))
    val anonymous = on("anonymous_mode")

    val queueOn = on("queueing_enabled", true)
    val maxDownloads = num("max_active_downloads", 3)
    val maxSeeds = num("max_active_uploads", 3)
    val maxActive = num("max_active_torrents", 5)
    val skipSlow = on("dont_count_slow_torrents")

    val ratioOn = on("max_ratio_enabled")
    val ratio = mutableStateOf(String.format(Locale.US, "%.2f", p.optDouble("max_ratio", 1.0).coerceAtLeast(0.0)))
    val seedTimeOn = on("max_seeding_time_enabled")
    val seedTime = num("max_seeding_time", 1440)
    val limitAction = mutableIntStateOf(ACTIONS.indexOf(p.optInt("max_ratio_act", 0)).coerceAtLeast(0))

    val diskIo = mutableIntStateOf(p.optInt("disk_io_type", 0).coerceIn(0, DISK_IO.lastIndex))
    val memory = num("memory_working_set_limit", 512)

    /** The changed preferences, ready for app/setPreferences. Throws with a readable message on a bad value. */
    fun changes(): JSONObject {
        val o = JSONObject()
        fun str(key: String, s: MutableState<String>) {
            val v = s.value.trim()
            if (v.isNotEmpty() && v != p.optString(key)) o.put(key, v)
        }
        fun int(key: String, s: MutableState<String>, min: Int, max: Int = Int.MAX_VALUE) {
            val v = s.value.trim().toIntOrNull()?.takeIf { it in min..max }
                ?: throw IllegalArgumentException(F.tf("Enter a number from {0} to {1}", min, max))
            if (v != p.optInt(key)) o.put(key, v)
        }
        fun bool(key: String, s: MutableState<Boolean>) { if (s.value != p.optBoolean(key)) o.put(key, s.value) }
        str("save_path", savePath); bool("temp_path_enabled", tempOn); str("temp_path", tempPath)
        bool("add_stopped_enabled", addStopped); bool("preallocate_all", preallocate); bool("incomplete_files_ext", qbExt)
        int("listen_port", port, 1024, 65535); bool("upnp", upnp)
        int("max_connec", maxConn, -1); int("max_connec_per_torrent", maxConnTorrent, -1)
        int("max_uploads", maxUploads, -1); int("max_uploads_per_torrent", maxUploadsTorrent, -1)
        bool("dht", dht); bool("pex", pex); bool("lsd", lsd); bool("anonymous_mode", anonymous)
        if (encryption.intValue != p.optInt("encryption")) o.put("encryption", encryption.intValue)
        bool("queueing_enabled", queueOn); int("max_active_downloads", maxDownloads, -1)
        int("max_active_uploads", maxSeeds, -1); int("max_active_torrents", maxActive, -1)
        bool("dont_count_slow_torrents", skipSlow)
        bool("max_ratio_enabled", ratioOn)
        val r = F.decimal(ratio.value)?.takeIf { it >= 0 }
            ?: throw IllegalArgumentException(F.tr("Enter a ratio of 0 or more"))
        if (r != p.optDouble("max_ratio")) o.put("max_ratio", r)
        bool("max_seeding_time_enabled", seedTimeOn); int("max_seeding_time", seedTime, 1)
        if (ACTIONS[limitAction.intValue] != p.optInt("max_ratio_act")) o.put("max_ratio_act", ACTIONS[limitAction.intValue])
        if (diskIo.intValue != p.optInt("disk_io_type")) o.put("disk_io_type", diskIo.intValue)
        int("memory_working_set_limit", memory, 64, 16384)
        return o
    }

    /** Connection state as qBittorrent reports it: the first thing to check when nothing downloads. */
    fun statusPanel(free: Long): Block.Panel {
        val conn = when (transfer.optString("connection_status")) {
            "connected" -> F.tr("Connected")
            "firewalled" -> F.tr("Firewalled: incoming connections are blocked, downloads still work")
            else -> F.tr("Disconnected: no network connection for qBittorrent")
        }
        val rows = arrayListOf<Block>(
            Block.KV("Version", ltr(version)),
            Block.KV("Connection", conn),
            Block.KV("DHT nodes", ltr(transfer.optLong("dht_nodes").toString())),
            Block.KV("Listening port", ltr(p.optInt("listen_port").toString())),
        )
        if (free >= 0) rows.add(Block.KV("Free space", ltr(F.size(free))))
        return Block.Panel("qBittorrent", rows)
    }

    fun blocks(): List<Block> = listOf(
        Block.Panel("Downloads", listOf(
            Block.Field("Default save folder", savePath, mono = true),
            Block.Toggle("Keep incomplete files in another folder", null, tempOn),
            Block.Field("Incomplete files folder", tempPath, mono = true),
            Block.Toggle("Add torrents stopped", "New torrents wait until you start them.", addStopped),
            Block.Toggle("Reserve disk space for whole files", "Avoids running out of space halfway.", preallocate),
            Block.Toggle("Add .!qB to unfinished files", null, qbExt),
        )),
        Block.Panel("Connection", listOf(
            Block.Field("Listening port", port, number = true),
            Block.Toggle("UPnP / NAT-PMP port forwarding", "Asks the router to open the port.", upnp),
            Block.Field("Global connection limit (-1 = none)", maxConn, number = true),
            Block.Field("Connections per torrent", maxConnTorrent, number = true),
            Block.Field("Global upload slots", maxUploads, number = true),
            Block.Field("Upload slots per torrent", maxUploadsTorrent, number = true),
        )),
        Block.Panel("BitTorrent", listOf(
            Block.Toggle("DHT", "Finds peers without a tracker.", dht),
            Block.Toggle("Peer exchange (PeX)", null, pex),
            Block.Toggle("Local peer discovery", null, lsd),
            Block.Choice("Encryption", ENCRYPTION, encryption),
            Block.Toggle("Anonymous mode", "Hides the client name; some private trackers refuse it.", anonymous),
        )),
        Block.Panel("Queue", listOf(
            Block.Toggle("Limit active torrents", null, queueOn),
            Block.Field("Max active downloads", maxDownloads, number = true),
            Block.Field("Max active uploads", maxSeeds, number = true),
            Block.Field("Max active torrents", maxActive, number = true),
            Block.Toggle("Do not count slow torrents", "Stalled torrents do not hold a download slot.", skipSlow),
        )),
        Block.Panel("Seeding limits", listOf(
            Block.Toggle("Stop at ratio", null, ratioOn),
            Block.Field("Ratio", ratio, number = true),
            Block.Toggle("Stop after seeding for", null, seedTimeOn),
            Block.Field("Minutes", seedTime, number = true),
            Block.Choice("When a limit is reached", ACTION_LABELS, limitAction),
        )),
        Block.Panel("Advanced", listOf(
            Block.Choice("Disk access", DISK_IO, diskIo),
            Block.Field("Memory limit (MiB)", memory, number = true),
            Block.Body("Plain reads and writes need little memory and work on every phone. Changes to disk access apply after qBittorrent restarts.",
                small = true),
        )),
    )

    companion object {
        val ENCRYPTION = listOf("Prefer encryption", "Require encryption", "Disable encryption")
        /** qBittorrent's max_ratio_act values, in the order of [ACTION_LABELS]. */
        val ACTIONS = listOf(0, 1, 3, 2)
        val ACTION_LABELS = listOf("Stop the torrent", "Remove the torrent", "Remove the torrent and its files", "Super seeding")
        /** In the order of qBittorrent's disk_io_type values. */
        val DISK_IO = listOf("Default", "Memory-mapped files", "POSIX (less memory)", "Plain reads and writes (recommended)")
    }
}
