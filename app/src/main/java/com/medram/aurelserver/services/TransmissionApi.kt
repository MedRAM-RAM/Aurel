package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import com.medram.aurelserver.UnifiedAccount
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Thin blocking client for the local Transmission daemon's legacy JSON RPC
 * (http://127.0.0.1:9091/transmission/rpc, see docs/rpc-spec.md in the Transmission repo).
 *
 * - CSRF: the daemon answers 409 with a fresh `X-Transmission-Session-Id`; the call is repeated once with it.
 * - Authentication: HTTP Basic. With the unified account configured, the generated settings.json turns
 *   `rpc-authentication-required` on with those credentials, so they are sent here. Otherwise the legacy
 *   default pair is sent (ignored by the daemon). A 401 becomes a clear "login failed" error.
 * - Connection refused means the daemon is not running ([RpcException.NOT_RUNNING]).
 *
 * Every method blocks: call it from a background thread.
 */
class TransmissionApi private constructor() {

    /** Readable failure with a coarse kind so screens can show a "not running" / "login failed" state. */
    class RpcException(@JvmField val kind: Int, message: String) : Exception(message) {
        companion object {
            const val OTHER = 0
            const val NOT_RUNNING = 1
            const val AUTH = 2
            const val TIMEOUT = 3
        }
    }

    // ------------------------------------------------------------------ transport

    /** Sends one RPC call and returns its "arguments" object. Throws a readable Exception on any failure. */
    @Throws(Exception::class)
    @JvmOverloads
    fun rpc(method: String, args: JSONObject?, timeoutMs: Int = 25000): JSONObject {
        appCtx?.takeIf { QBit.enabled(it) }?.let { return QBit(it).rpc(method, args ?: JSONObject()) }
        val req = JSONObject()
        req.put("method", method)
        if (args != null) req.put("arguments", args)
        val payload = req.toString().toByteArray(Charsets.UTF_8)
        val auth = authorizationHeader()

        for (attempt in 0 until 2) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(RPC_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = timeoutMs
                conn.useCaches = false
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Authorization", auth)
                sessionId?.let { conn.setRequestProperty("X-Transmission-Session-Id", it) }
                conn.outputStream.use { it.write(payload) }

                val code = conn.responseCode
                if (code == 409) {
                    // CSRF protection: remember the new id and repeat the request once.
                    val fresh = conn.getHeaderField("X-Transmission-Session-Id")
                    drain(conn.errorStream)
                    if (!fresh.isNullOrEmpty() && attempt == 0) {
                        sessionId = fresh
                        continue
                    }
                    throw RpcException(RpcException.OTHER, "Transmission session handshake failed (HTTP 409).")
                }
                if (code == 401) {
                    drain(conn.errorStream)
                    throw RpcException(RpcException.AUTH, AUTH_FAILED)
                }
                if (code == 403) {
                    drain(conn.errorStream)
                    throw RpcException(
                        RpcException.OTHER,
                        "Transmission blocked this request (HTTP 403). Check rpc-whitelist in its settings."
                    )
                }
                val body = readAll(if (code >= 400) conn.errorStream else conn.inputStream)
                if (code >= 400) throw RpcException(RpcException.OTHER, "Transmission returned HTTP $code.")
                val resp = if (body.trim().isEmpty()) JSONObject() else JSONObject(body)
                val result = resp.optString("result", "success")
                if ("success" != result) throw RpcException(RpcException.OTHER, "Transmission: $result")
                return resp.optJSONObject("arguments") ?: JSONObject()
            } catch (e: ConnectException) {
                throw RpcException(RpcException.NOT_RUNNING, NOT_RUNNING)
            } catch (e: NoRouteToHostException) {
                throw RpcException(RpcException.NOT_RUNNING, NOT_RUNNING)
            } catch (e: SocketTimeoutException) {
                throw RpcException(RpcException.TIMEOUT, "Transmission did not answer in time. It may be busy or not running.")
            } catch (e: RpcException) {
                throw e
            } catch (e: JSONException) {
                throw RpcException(RpcException.OTHER, "Transmission sent an unreadable response.")
            } catch (e: IOException) {
                val m = e.message.toString()
                if (m.contains("ECONNREFUSED") || m.contains("Failed to connect") || m.contains("Connection refused")) {
                    throw RpcException(RpcException.NOT_RUNNING, NOT_RUNNING)
                }
                throw RpcException(RpcException.OTHER, "Transmission connection failed: $m")
            } finally {
                conn?.disconnect()
            }
        }
        throw RpcException(RpcException.OTHER, "Transmission session handshake failed.")
    }

    // ------------------------------------------------------------------ torrents: read

    /** ids == null or empty returns every torrent. */
    @Throws(Exception::class)
    fun torrentGet(fields: Array<String>, ids: IntArray?): JSONArray {
        val a = withIds(ids)
        val f = JSONArray()
        for (s in fields) f.put(s)
        a.put("fields", f)
        return rpc("torrent-get", a).optJSONArray("torrents") ?: JSONArray()
    }

    @Throws(Exception::class)
    fun torrentList(): JSONArray = torrentGet(LIST_FIELDS, null)

    /** Full detail (files, fileStats, peers, trackerStats...) of one torrent. */
    @Throws(Exception::class)
    fun torrentDetails(id: Int): JSONObject {
        val t = torrentGet(DETAIL_FIELDS, intArrayOf(id))
        val o = if (t.length() == 0) null else t.optJSONObject(0)
        return o ?: throw RpcException(RpcException.OTHER, "Torrent not found (it may have been removed).")
    }

    // ------------------------------------------------------------------ torrents: add

    /**
     * Adds a magnet link, http(s) URL or local .torrent path (filename) and/or base64 metainfo.
     * The response holds "torrent-added" or "torrent-duplicate" (spec 3.4).
     */
    @Throws(Exception::class)
    fun torrentAdd(filename: String?, metainfoBase64: String?, downloadDir: String?, paused: Boolean): JSONObject {
        val a = JSONObject()
        if (!filename.isNullOrEmpty()) a.put("filename", filename)
        if (!metainfoBase64.isNullOrEmpty()) a.put("metainfo", metainfoBase64)
        if (!a.has("filename") && !a.has("metainfo")) throw RpcException(RpcException.OTHER, "Nothing to add.")
        if (downloadDir != null && downloadDir.trim().isNotEmpty()) a.put("download-dir", downloadDir.trim())
        a.put("paused", paused)
        return rpc("torrent-add", a, 60000)
    }

    /** Reads a local .torrent file and uploads it as base64 metainfo. */
    @Throws(Exception::class)
    fun torrentAddFile(torrentFile: File?, downloadDir: String?, paused: Boolean): JSONObject {
        if (torrentFile == null || !torrentFile.isFile) throw RpcException(RpcException.OTHER, "Torrent file not found.")
        if (torrentFile.length() > 8L * 1024 * 1024) throw RpcException(RpcException.OTHER, "Torrent file is too large.")
        val bytes = torrentFile.readBytes()
        return torrentAdd(null, Base64.encodeToString(bytes, Base64.NO_WRAP), downloadDir, paused)
    }

    // ------------------------------------------------------------------ torrents: control

    /** ids == null or empty applies to all torrents. */
    @Throws(Exception::class)
    fun torrentStart(ids: IntArray?) { rpc("torrent-start", withIds(ids)) }

    @Throws(Exception::class)
    fun torrentStartNow(ids: IntArray?) { rpc("torrent-start-now", withIds(ids)) }

    @Throws(Exception::class)
    fun torrentStop(ids: IntArray?) { rpc("torrent-stop", withIds(ids)) }

    @Throws(Exception::class)
    fun torrentVerify(ids: IntArray?) { rpc("torrent-verify", withIds(ids)) }

    @Throws(Exception::class)
    fun torrentReannounce(ids: IntArray?) { rpc("torrent-reannounce", withIds(ids)) }

    /** Never call with empty ids: torrent-remove without ids would remove every torrent. */
    @Throws(Exception::class)
    fun torrentRemove(ids: IntArray?, deleteLocalData: Boolean) {
        if (ids == null || ids.isEmpty()) throw RpcException(RpcException.OTHER, "No torrent selected.")
        val a = withIds(ids)
        a.put("delete-local-data", deleteLocalData)
        rpc("torrent-remove", a, 60000)
    }

    @Throws(Exception::class)
    fun torrentSetLocation(ids: IntArray?, location: String, move: Boolean) {
        if (ids == null || ids.isEmpty()) throw RpcException(RpcException.OTHER, "No torrent selected.")
        val a = withIds(ids)
        a.put("location", location)
        a.put("move", move)
        rpc("torrent-set-location", a, 120000)
    }

    @Throws(Exception::class)
    fun queueMoveTop(ids: IntArray?) { rpc("queue-move-top", withIds(ids)) }

    @Throws(Exception::class)
    fun queueMoveUp(ids: IntArray?) { rpc("queue-move-up", withIds(ids)) }

    @Throws(Exception::class)
    fun queueMoveDown(ids: IntArray?) { rpc("queue-move-down", withIds(ids)) }

    @Throws(Exception::class)
    fun queueMoveBottom(ids: IntArray?) { rpc("queue-move-bottom", withIds(ids)) }

    // ------------------------------------------------------------------ torrents: set

    /** Generic torrent-set; args holds keys like downloadLimit, files-wanted, priority-high, labels... */
    @Throws(Exception::class)
    fun torrentSet(ids: IntArray?, args: JSONObject?) {
        if (ids == null || ids.isEmpty()) throw RpcException(RpcException.OTHER, "No torrent selected.")
        val a = if (args == null) JSONObject() else JSONObject(args.toString())
        a.put("ids", idArray(ids))
        rpc("torrent-set", a)
    }

    @Throws(Exception::class)
    fun setFilesWanted(id: Int, fileIndexes: IntArray, wanted: Boolean) {
        val a = JSONObject()
        a.put(if (wanted) "files-wanted" else "files-unwanted", idArray(fileIndexes))
        torrentSet(intArrayOf(id), a)
    }

    /** priority: -1 low, 0 normal, 1 high. */
    @Throws(Exception::class)
    fun setFilePriority(id: Int, fileIndexes: IntArray, priority: Int) {
        val a = JSONObject()
        a.put(if (priority > 0) "priority-high" else if (priority < 0) "priority-low" else "priority-normal", idArray(fileIndexes))
        torrentSet(intArrayOf(id), a)
    }

    /** kB/s values; pass limited=false to remove the per-torrent limit. */
    @Throws(Exception::class)
    fun setTorrentSpeedLimits(id: Int, downLimited: Boolean, downKBps: Int, upLimited: Boolean, upKBps: Int) {
        val a = JSONObject()
        a.put("downloadLimited", downLimited)
        a.put("downloadLimit", maxOf(0, downKBps))
        a.put("uploadLimited", upLimited)
        a.put("uploadLimit", maxOf(0, upKBps))
        torrentSet(intArrayOf(id), a)
    }

    /** bandwidthPriority: -1 low, 0 normal, 1 high. */
    @Throws(Exception::class)
    fun setBandwidthPriority(ids: IntArray?, priority: Int) {
        val a = JSONObject()
        a.put("bandwidthPriority", priority.coerceIn(-1, 1))
        torrentSet(ids, a)
    }

    @Throws(Exception::class)
    fun setLabels(ids: IntArray?, labels: Array<String>) {
        val a = JSONObject()
        val l = JSONArray()
        for (s in labels) l.put(s)
        a.put("labels", l)
        torrentSet(ids, a)
    }

    /** mode: 0 = use global limit, 1 = use this torrent's limit, 2 = unlimited. */
    @Throws(Exception::class)
    fun setSeedRatio(ids: IntArray?, mode: Int, limit: Double) {
        val a = JSONObject()
        a.put("seedRatioMode", mode)
        a.put("seedRatioLimit", limit)
        torrentSet(ids, a)
    }

    // ------------------------------------------------------------------ session

    @Throws(Exception::class)
    fun sessionGet(): JSONObject = rpc("session-get", null)

    @Throws(Exception::class)
    fun sessionSet(args: JSONObject?) { rpc("session-set", args) }

    @Throws(Exception::class)
    fun sessionStats(): JSONObject = rpc("session-stats", null)

    /** Free bytes on the volume that holds path, or -1 when unknown. */
    @Throws(Exception::class)
    fun freeSpace(path: String?): Long {
        if (path == null || path.trim().isEmpty()) return -1L
        val a = JSONObject()
        a.put("path", path)
        return rpc("free-space", a).optLong("size-bytes", -1L)
    }

    @Throws(Exception::class)
    fun portTest(): Boolean = rpc("port-test", null, 30000).optBoolean("port-is-open", false)

    /** Returns the number of rules in the refreshed blocklist. */
    @Throws(Exception::class)
    fun blocklistUpdate(): Int = rpc("blocklist-update", null, 90000).optInt("blocklist-size", 0)

    companion object {
        const val RPC_URL = "http://127.0.0.1:9091/transmission/rpc"
        private const val LEGACY_USER = "fishbowl"
        private const val LEGACY_PASS = "fishbowl"
        private const val CONNECT_TIMEOUT_MS = 4000
        private const val MAX_BODY_BYTES = 32 * 1024 * 1024

        const val NOT_RUNNING =
            "Transmission is not running (cannot reach 127.0.0.1:9091). Start it from the Services tab, then retry."
        const val AUTH_FAILED = "Transmission login failed — check the account in Settings > Security & Identity"

        // torrent status codes (tr_torrent_activity)
        const val ST_STOPPED = 0
        const val ST_CHECK_WAIT = 1
        const val ST_CHECKING = 2
        const val ST_DOWNLOAD_WAIT = 3
        const val ST_DOWNLOADING = 4
        const val ST_SEED_WAIT = 5
        const val ST_SEEDING = 6

        // torrent "error" codes (tr_stat_errtype)
        const val ERR_NONE = 0
        const val ERR_TRACKER_WARNING = 1
        const val ERR_TRACKER_ERROR = 2
        const val ERR_LOCAL = 3

        @JvmField
        val LIST_FIELDS: Array<String> = arrayOf(
            "id", "name", "status", "percentDone", "rateDownload", "rateUpload", "eta", "totalSize",
            "sizeWhenDone", "leftUntilDone", "uploadRatio", "peersConnected", "peersSendingToUs",
            "peersGettingFromUs", "error", "errorString", "addedDate", "doneDate", "downloadDir",
            "labels", "isFinished", "queuePosition", "downloadedEver", "uploadedEver", "hashString",
            "recheckProgress", "metadataPercentComplete"
        )

        @JvmField
        val DETAIL_FIELDS: Array<String> = arrayOf(
            "id", "name", "status", "percentDone", "rateDownload", "rateUpload", "eta", "totalSize",
            "sizeWhenDone", "leftUntilDone", "uploadRatio", "peersConnected", "peersSendingToUs",
            "peersGettingFromUs", "error", "errorString", "addedDate", "doneDate", "downloadDir",
            "labels", "isFinished", "queuePosition", "downloadedEver", "uploadedEver", "hashString",
            "recheckProgress", "metadataPercentComplete", "files", "fileStats", "peers", "trackerStats",
            "comment", "creator", "dateCreated", "pieceCount", "pieceSize", "haveValid", "corruptEver",
            "downloadLimit", "downloadLimited", "uploadLimit", "uploadLimited", "seedRatioLimit",
            "seedRatioMode", "bandwidthPriority", "activityDate", "isPrivate", "magnetLink"
        )

        @Volatile
        private var sessionId: String? = null

        @Volatile
        private var appCtx: Context? = null

        /** Returns a client (no state besides the shared session id). */
        @JvmStatic
        fun get(ctx: Context?): TransmissionApi {
            if (ctx != null) appCtx = ctx.applicationContext ?: ctx
            return TransmissionApi()
        }

        @JvmStatic
        fun isNotRunning(t: Throwable?): Boolean = t is RpcException && t.kind == RpcException.NOT_RUNNING

        @JvmStatic
        fun isAuthError(t: Throwable?): Boolean = t is RpcException && t.kind == RpcException.AUTH

        /** Basic credentials: the unified account when configured, else the legacy default pair. */
        private fun authorizationHeader(): String {
            var user = LEGACY_USER
            var pass = LEGACY_PASS
            appCtx?.let { ac ->
                try {
                    if (UnifiedAccount.isConfigured(ac)) {
                        // Same value MediaServiceManager writes to rpc-username (and UnifiedAccount.authorize sends).
                        user = UnifiedAccount.getUsername(ac)
                        pass = UnifiedAccount.getPassword(ac)
                    }
                } catch (ignored: Throwable) {
                    // fall back to the legacy pair
                }
            }
            return "Basic " + Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }

        @Throws(Exception::class)
        private fun readAll(stream: InputStream?): String {
            if (stream == null) return ""
            try {
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    bos.write(buf, 0, n)
                    if (bos.size() > MAX_BODY_BYTES) throw RpcException(RpcException.OTHER, "Transmission response is too large.")
                }
                return String(bos.toByteArray(), Charsets.UTF_8)
            } finally {
                try { stream.close() } catch (ignored: Exception) {}
            }
        }

        private fun drain(stream: InputStream?) {
            if (stream == null) return
            try {
                val buf = ByteArray(1024)
                while (stream.read(buf) != -1) { /* discard */ }
            } catch (ignored: Throwable) {
            } finally {
                try { stream.close() } catch (ignored: Throwable) {}
            }
        }

        private fun idArray(ids: IntArray?): JSONArray {
            val a = JSONArray()
            if (ids != null) for (id in ids) a.put(id)
            return a
        }

        /** "ids" omitted means "all torrents" for the torrent-action methods (spec 3.1). */
        private fun withIds(ids: IntArray?): JSONObject {
            val a = JSONObject()
            if (ids != null && ids.isNotEmpty()) a.put("ids", idArray(ids))
            return a
        }
    }
}
