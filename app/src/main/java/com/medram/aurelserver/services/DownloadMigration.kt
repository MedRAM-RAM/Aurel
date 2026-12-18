package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Moves the torrents from one download client to the other when the user switches between Transmission and
 * qBittorrent. The files on disk are never touched: each torrent is taken out of the old client without its data,
 * kept in a pending list (with its .torrent file) and added to the new client in the same folder, which checks the
 * files and continues. Radarr / Sonarr keep finding them: the folder (Transmission) and category (qBittorrent) match.
 */
internal object DownloadMigration {
    private fun file(ctx: Context) = File(ctx.filesDir, "download_migration.json")

    /** Torrents in the running client: (unfinished, total). Null when it does not answer. */
    fun count(ctx: Context): Pair<Int, Int>? = runCatching {
        val rows = read(ctx)
        Pair(rows.count { !it.optBoolean("done") }, rows.size)
    }.getOrNull()

    /** Moves every torrent of the running client into the pending list, then takes them out of it (data kept). */
    @Synchronized
    fun export(ctx: Context): Int {
        val rows = read(ctx)
        if (rows.isEmpty()) return 0
        val pending = load(ctx)
        val known = (0 until pending.length()).map { pending.getJSONObject(it).optString("hash") }.toMutableSet()
        for (r in rows) if (known.add(r.getString("hash"))) pending.put(r)
        save(ctx, pending)
        if (QBit.enabled(ctx)) {
            QBit(ctx).post("torrents/delete", "hashes" to rows.joinToString("|") { it.getString("hash") }, "deleteFiles" to false)
        } else {
            val ids = JSONArray(rows.map { it.getInt("tid") })
            TransmissionApi.get(ctx).rpc("torrent-remove", JSONObject().put("ids", ids).put("delete-local-data", false))
        }
        return rows.size
    }

    /** Adds the pending torrents to the client now selected (call once it answers). Returns how many were added. */
    @Synchronized
    fun importPending(ctx: Context): Int {
        val pending = load(ctx)
        if (pending.length() == 0) return 0
        val qbit = QBit.enabled(ctx)
        val have = runCatching { read(ctx).map { it.getString("hash") }.toSet() }.getOrElse { return 0 }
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

    /** The running client's torrents as pending entries: hash, name, dir, stopped, done, label, torrent / magnet. */
    private fun read(ctx: Context): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        if (QBit.enabled(ctx)) {
            val q = QBit(ctx)
            val rows = JSONArray(q.get("torrents/info"))
            for (i in 0 until rows.length()) {
                val t = rows.getJSONObject(i)
                val hash = t.getString("hash")
                val state = t.optString("state")
                out.add(entry(hash, t.optString("name"), t.optString("save_path"),
                    state.startsWith("stopped") || state.startsWith("paused"), t.optDouble("progress") >= 1.0,
                    t.optString("category"), q.exportTorrent(hash), t.optString("magnet_uri")))
            }
        } else {
            val args = JSONObject().put("fields", JSONArray(listOf("id", "hashString", "name", "downloadDir", "status",
                "percentDone", "torrentFile", "magnetLink", "labels")))
            val rows = TransmissionApi.get(ctx).rpc("torrent-get", args).optJSONArray("torrents") ?: JSONArray()
            for (i in 0 until rows.length()) {
                val t = rows.getJSONObject(i)
                val bytes = t.optString("torrentFile").takeIf { it.isNotEmpty() }?.let { File(it) }
                    ?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
                out.add(entry(t.getString("hashString"), t.optString("name"), t.optString("downloadDir"),
                    t.optInt("status") == 0, t.optDouble("percentDone") >= 1.0,
                    t.optJSONArray("labels")?.optString(0).orEmpty(), bytes, t.optString("magnetLink")).put("tid", t.optInt("id")))
            }
        }
        return out
    }

    internal fun entry(hash: String, name: String, dir: String, stopped: Boolean, done: Boolean, label: String,
                       torrent: ByteArray?, magnet: String): JSONObject = JSONObject()
        .put("hash", hash.lowercase()).put("name", name).put("dir", dir).put("stopped", stopped).put("done", done)
        .put("label", label).put("magnet", magnet.ifEmpty { "magnet:?xt=urn:btih:$hash" })
        .put("torrent", torrent?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")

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
