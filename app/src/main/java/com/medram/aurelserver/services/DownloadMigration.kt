package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Counts the torrents of the running download client (the switch between Transmission and qBittorrent is refused
 * while it holds any), and adds the ones that 5.0.38 / 5.0.39 moved into a pending list to the client now selected:
 * the files on disk are never touched, the client checks them and continues. Radarr / Sonarr keep finding them: the
 * folder (Transmission) and category (qBittorrent) match.
 */
internal object DownloadMigration {
    private fun file(ctx: Context) = File(ctx.filesDir, "download_migration.json")

    /** Torrents in the running client: (unfinished, total). Null when it does not answer. */
    fun count(ctx: Context): Pair<Int, Int>? = runCatching {
        val rows = listing(ctx)
        Pair(rows.count { !it.second }, rows.size)
    }.getOrNull()

    /** Adds the pending torrents to the client now selected (call once it answers). Returns how many were added. */
    @Synchronized
    fun importPending(ctx: Context): Int {
        val pending = load(ctx)
        if (pending.length() == 0) return 0
        val qbit = QBit.enabled(ctx)
        val have = runCatching { listing(ctx).map { it.first }.toSet() }.getOrElse { return 0 }
        val sm = MediaStorageManager.getInstance(ctx)
        val left = JSONArray()
        var added = 0
        for (i in 0 until pending.length()) {
            val e = pending.getJSONObject(i)
            if (e.getString("hash") in have) continue
            val args = JSONObject().put("download-dir", e.getString("dir")).put("paused", e.optBoolean("stopped"))
            val torrent = e.optString("torrent")
            if (torrent.isNotEmpty()) args.put("metainfo", torrent) else args.put("filename", e.getString("magnet"))
            if (qbit) args.put("category", category(e, sm))
            else e.optString("label").takeIf { it.isNotEmpty() }?.let { args.put("labels", JSONArray().put(it)) }
            val ok = runCatching { TransmissionApi.get(ctx).rpc("torrent-add", args) }.isSuccess
            if (ok) added++ else left.put(e)
        }
        save(ctx, left)
        return added
    }

    fun hasPending(ctx: Context) = load(ctx).length() > 0

    /** qBittorrent category for a torrent from Transmission: Radarr / Sonarr's own folder decides. */
    private fun category(e: JSONObject, sm: MediaStorageManager): String {
        e.optString("label").takeIf { it == "radarr" || it == "sonarr" }?.let { return it }
        val dir = e.getString("dir").trimEnd('/')
        return when (dir) {
            sm.radarrDownloadsDir.absolutePath.trimEnd('/') -> "radarr"
            sm.sonarrDownloadsDir.absolutePath.trimEnd('/') -> "sonarr"
            else -> ""
        }
    }

    /** The running client's torrents as (lower-case hash, finished). */
    private fun listing(ctx: Context): List<Pair<String, Boolean>> {
        if (QBit.enabled(ctx)) {
            val rows = JSONArray(QBit(ctx).get("torrents/info"))
            return (0 until rows.length()).map { i ->
                val t = rows.getJSONObject(i)
                Pair(t.getString("hash").lowercase(), t.optDouble("progress") >= 1.0)
            }
        }
        val args = JSONObject().put("fields", JSONArray(listOf("hashString", "percentDone")))
        val rows = TransmissionApi.get(ctx).rpc("torrent-get", args).optJSONArray("torrents") ?: JSONArray()
        return (0 until rows.length()).map { i ->
            val t = rows.getJSONObject(i)
            Pair(t.getString("hashString").lowercase(), t.optDouble("percentDone") >= 1.0)
        }
    }

    private fun load(ctx: Context): JSONArray =
        runCatching { JSONArray(file(ctx).readText()) }.getOrElse { JSONArray() }

    private fun save(ctx: Context, a: JSONArray) {
        val f = file(ctx)
        if (a.length() == 0) { f.delete(); return }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(a.toString())
        check(tmp.renameTo(f)) { "Could not save the downloads to move" }
    }
}
