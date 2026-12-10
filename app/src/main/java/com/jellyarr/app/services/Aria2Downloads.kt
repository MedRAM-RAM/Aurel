package com.jellyarr.app.services

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** aria2's downloads as plain data, and the commands the Downloads tab and the engine switch need. */
object Aria2Downloads {

    class Item(
        val gid: String,
        val name: String,
        /** active, waiting, paused, error, complete, removed */
        val status: String,
        val total: Long,
        val done: Long,
        val down: Long,
        val up: Long,
        val errorMessage: String,
        val dir: String,
        val files: List<String>,
        val infoHash: String,
        /** A magnet's metadata step: it is replaced by the real download ([followedBy]) once the metadata is in. */
        val isMetadataOnly: Boolean,
        val queuePos: Int,
    ) {
        val finished: Boolean get() = status == "complete" || (total > 0 && done >= total)
    }

    private val KEYS = JSONArray(listOf(
        "gid", "status", "totalLength", "completedLength", "downloadSpeed", "uploadSpeed", "errorCode", "errorMessage",
        "dir", "files", "bittorrent", "infoHash", "followedBy",
    ))

    /** Every download aria2 knows (active, waiting, paused, finished), or null when aria2 does not answer. */
    @JvmStatic
    fun list(): List<Item>? {
        val active = Aria2Rpc.call("aria2.tellActive", JSONArray().put(KEYS), 5000) as? JSONArray ?: return null
        val waiting = Aria2Rpc.call("aria2.tellWaiting", JSONArray().put(0).put(1000).put(KEYS), 5000) as? JSONArray ?: JSONArray()
        val stopped = Aria2Rpc.call("aria2.tellStopped", JSONArray().put(0).put(1000).put(KEYS), 5000) as? JSONArray ?: JSONArray()
        val out = ArrayList<Item>()
        var pos = 0
        for (arr in listOf(active, waiting, stopped)) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val item = parse(o, pos++)
                if (item.status == "removed") continue
                // the finished metadata step of a magnet: the real download carries on under another gid
                if (item.isMetadataOnly && (o.optJSONArray("followedBy")?.length() ?: 0) > 0) continue
                out.add(item)
            }
        }
        return out
    }

    @JvmStatic
    fun parse(o: JSONObject, pos: Int): Item {
        val files = ArrayList<String>()
        o.optJSONArray("files")?.let { fa -> for (j in 0 until fa.length()) fa.optJSONObject(j)?.optString("path")?.let { if (it.isNotEmpty()) files.add(it) } }
        val btName = o.optJSONObject("bittorrent")?.optJSONObject("info")?.optString("name").orEmpty()
        val metadata = files.firstOrNull()?.startsWith("[METADATA]") == true
        val name = when {
            btName.isNotEmpty() -> btName
            metadata -> files.first().removePrefix("[METADATA]")
            files.isNotEmpty() -> File(files.first()).name
            else -> o.optString("gid")
        }
        return Item(
            gid = o.optString("gid"),
            name = name,
            status = o.optString("status"),
            total = o.optString("totalLength", "0").toLongOrNull() ?: 0,
            done = o.optString("completedLength", "0").toLongOrNull() ?: 0,
            down = o.optString("downloadSpeed", "0").toLongOrNull() ?: 0,
            up = o.optString("uploadSpeed", "0").toLongOrNull() ?: 0,
            errorMessage = if (o.optString("status") == "error") o.optString("errorMessage", "Error " + o.optString("errorCode")) else "",
            dir = o.optString("dir"),
            files = files,
            infoHash = o.optString("infoHash").lowercase(),
            isMetadataOnly = metadata,
            queuePos = pos,
        )
    }

    private fun ok(method: String, params: JSONArray): Boolean = Aria2Rpc.call(method, params, 8000) != null

    @JvmStatic fun pause(gid: String) = ok("aria2.forcePause", JSONArray().put(gid))
    @JvmStatic fun unpause(gid: String) = ok("aria2.unpause", JSONArray().put(gid))
    @JvmStatic fun pauseAll() = ok("aria2.forcePauseAll", JSONArray())
    @JvmStatic fun unpauseAll() = ok("aria2.unpauseAll", JSONArray())
    @JvmStatic fun moveTop(gid: String) = ok("aria2.changePosition", JSONArray().put(gid).put(0).put("POS_SET"))

    /** Takes the download out of aria2. Files stay unless [deleteFiles]; aria2's own `.aria2` control files always go. */
    @JvmStatic
    fun remove(item: Item, deleteFiles: Boolean): Boolean {
        if (item.status == "active" || item.status == "waiting" || item.status == "paused") {
            Aria2Rpc.call("aria2.forceRemove", JSONArray().put(item.gid), 8000)
            for (i in 0 until 20) {
                val st = (Aria2Rpc.call("aria2.tellStatus", JSONArray().put(item.gid).put(JSONArray().put("status"))) as? JSONObject)?.optString("status")
                if (st == null || st == "removed") break
                Thread.sleep(150)
            }
        }
        Aria2Rpc.call("aria2.removeDownloadResult", JSONArray().put(item.gid))
        val dir = File(item.dir)
        val root = if (item.files.isNotEmpty() && !item.isMetadataOnly) topEntry(dir, File(item.files.first())) else null
        root?.let { File(it.path + ".aria2").delete() }
        item.files.forEach { File("$it.aria2").delete() }
        if (deleteFiles && root != null && inside(root, dir)) root.deleteRecursively()
        return true
    }

    /** The file or folder directly inside [dir] that holds [file] (the torrent's own folder or its single file). */
    private fun topEntry(dir: File, file: File): File? {
        val d = dir.absoluteFile.normalize()
        var f: File? = file.absoluteFile.normalize()
        while (f != null && f.parentFile != null && f.parentFile != d) f = f.parentFile
        return if (f?.parentFile == d) f else null
    }

    private fun inside(f: File, dir: File): Boolean =
        f.absoluteFile.normalize().path.startsWith(dir.absoluteFile.normalize().path + File.separator)

    private fun options(dir: String?, paused: Boolean, verify: Boolean): JSONObject = JSONObject().apply {
        if (!dir.isNullOrBlank()) put("dir", dir)
        if (paused) put("pause", "true")
        if (verify) put("check-integrity", "true")
    }

    /** A magnet or http(s) link. Returns the new gid, or null. */
    @JvmStatic
    fun addUri(uri: String, dir: String?, paused: Boolean, verify: Boolean = false): String? =
        Aria2Rpc.call("aria2.addUri", JSONArray().put(JSONArray().put(uri)).put(options(dir, paused, verify)), 20000) as? String

    /** A .torrent file; [verify] checks data already on disk so nothing is downloaded twice. */
    @JvmStatic
    fun addTorrent(bytes: ByteArray, dir: String?, paused: Boolean, verify: Boolean): String? =
        Aria2Rpc.call("aria2.addTorrent", JSONArray().put(Base64.encodeToString(bytes, Base64.NO_WRAP)).put(JSONArray())
            .put(options(dir, paused, verify)), 20000) as? String

    /** Where aria2 keeps the .torrent of a download (bt-save-metadata / rpc-save-upload-metadata), if it is there. */
    @JvmStatic
    fun torrentFile(item: Item): File? = if (item.infoHash.isEmpty()) null else File(item.dir, item.infoHash + ".torrent").takeIf { it.isFile }

    @JvmStatic
    fun globalOptions(): JSONObject? = Aria2Rpc.call("aria2.getGlobalOption", JSONArray(), 4000) as? JSONObject

    @JvmStatic
    fun changeGlobal(opts: JSONObject): Boolean = ok("aria2.changeGlobalOption", JSONArray().put(opts))
}
