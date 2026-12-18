package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.UnifiedAccount
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Local qBittorrent Web API v2 adapter for the shared download screens and background jobs. */
internal class QBit(private val ctx: Context) {
    companion object {
        const val VERSION = "5.3.1"
        const val URL_BINARY = "https://github.com/MedRAM-RAM/Aurel/releases/download/qbit-5.3.1-android-18/qbittorrent-nox-android-arm64.tar.gz"
        const val SHA256 = "4afa1b691d593e7ca961919e69c0088958112132d6fd5506dac3e55718d90260"
        private const val BASE = "http://127.0.0.1:9092"
        fun enabled(ctx: Context) = ctx.getSharedPreferences("fishbowl", 0).getBoolean("qbit", false)
        fun port(ctx: Context) = if (enabled(ctx)) 9092 else 9091
        fun name(ctx: Context) = if (enabled(ctx)) "qBittorrent" else "Transmission"
        fun user(ctx: Context) = if (UnifiedAccount.isConfigured(ctx)) UnifiedAccount.getUsername(ctx) else "admin"

        @Synchronized fun password(ctx: Context): String {
            if (UnifiedAccount.isConfigured(ctx)) return UnifiedAccount.getPassword(ctx)
            val prefs = ctx.getSharedPreferences("qbit_local", 0)
            return prefs.getString("secret", null) ?: UUID.randomUUID().toString().also {
                prefs.edit().putString("secret", it).apply()
            }
        }

        @Volatile private var cookie: String? = null

        fun verifyLogin(ctx: Context): Boolean {
            cookie = null
            return runCatching { QBit(ctx).get("app/version").startsWith("v") }.getOrDefault(false)
        }

        /** qBittorrent's own binary (built for Android with the NDK: bionic, so DNS works) and Transmission's daemon: either, both or neither can be installed. */
        fun binary(): File = File(com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR, "bin/qbittorrent-nox")
        /** The shared C++ runtime that ships with the binary; an older musl install lacks it and is installed again. */
        fun runtimeLib(): File = File(com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR, "lib/qbittorrent/libc++_shared.so")
        fun installed(): Boolean = binary().isFile && runtimeLib().isFile
        /** The SHA-256 of the archive the installed binary came from. */
        fun stamp(): File = File(com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR, "lib/qbittorrent/build")
        /** An installed binary from another build (5.0.36-5.0.38 crashed or could not download): replace it. */
        fun outdated(): Boolean = installed() && runCatching { stamp().readText().trim() }.getOrNull() != SHA256
        fun transmissionInstalled(): Boolean =
            File(com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR, "bin/transmission-daemon").exists()

        /** True while the download slot runs qBittorrent; for code without a Context (logos, sizes). */
        fun activeSlot(): Boolean =
            MediaServiceManager.getInstance()?.getService("transmission")?.manifest?.displayName == "qBittorrent"

        /**
         * Writes the Web UI login into qBittorrent.conf. qBittorrent reads it from the [Preferences] group as
         * `WebUI\Username` etc. (a [WebUI] group is ignored, which is why 5.0.34 could not sign in).
         */
        fun configure(ctx: Context, dir: File) {
            cookie = null
            dir.mkdirs()
            val config = File(dir, "qBittorrent.conf")
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
                .generateSecret(PBEKeySpec(password(ctx).toCharArray(), salt, 100000, 512)).encoded
            fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val text = if (config.exists()) config.readText() else ""
            File(dir, "qBittorrent.conf.new").apply {
                writeText(conf(text, user(ctx), "@ByteArray(${b64(salt)}:${b64(key)})"))
                check(renameTo(config))
            }
        }

        /** The config text with the login, port and address set; every other line is kept. */
        internal fun conf(old: String, user: String, hash: String): String {
            val web = linkedMapOf(
                "WebUI\\Enabled" to "true", "WebUI\\Address" to "*", "WebUI\\Port" to "9092",
                "WebUI\\LocalHostAuth" to "true",
                "WebUI\\Username" to "\"" + user.replace("\\", "\\\\").replace("\"", "\\\"") + "\"", "WebUI\\Password_PBKDF2" to "\"$hash\"",
            )
            val legal = mapOf("Accepted" to "true")
            val out = mutableListOf<String>()
            var group = ""
            val seen = HashSet<String>()
            fun flush() {
                val want = when (group) { "[Preferences]" -> web; "[LegalNotice]" -> legal; else -> return }
                if (seen.add(group)) want.forEach { (k, v) -> out.add("$k=$v") }
            }
            for (line in old.lines()) {
                val t = line.trim()
                if (t.startsWith("[")) {
                    flush()
                    group = t
                    // The ignored [WebUI] group written by 5.0.34 is dropped.
                    if (t == "[WebUI]") continue
                    out.add(line)
                    continue
                }
                if (group == "[WebUI]") continue
                val k = t.substringBefore('=')
                if (group == "[Preferences]" && k in web) continue
                if (group == "[LegalNotice]" && k in legal) continue
                out.add(line)
            }
            flush()
            for (g in listOf("[LegalNotice]", "[Preferences]")) if (g !in seen) {
                if (out.isNotEmpty() && out.last().isNotBlank()) out.add("")
                out.add(g)
                group = g
                flush()
            }
            while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.size - 1)
            return out.joinToString("\n", postfix = "\n")
        }

        /** Signs in with the configured account; returns the session cookie (name=value) or null. */
        fun sessionCookie(ctx: Context): String? = runCatching {
            QBit(ctx).get("app/version")
            cookie
        }.getOrNull()

        /** What qBittorrent is doing, in words, when "Downloading" alone would hide it (for example no peers yet). */
        internal fun stateNote(state: String, t: JSONObject): String = when (state) {
            "metaDL", "forcedMetaDL" -> "Fetching metadata"
            "stalledDL" -> if (t.optInt("num_seeds") + t.optInt("num_leechs") == 0) "Stalled: no peers yet" else "Stalled: peers send nothing"
            "allocating" -> "Reserving disk space"
            "moving" -> "Moving files"
            "checkingResumeData", "checkingDL", "checkingUP" -> "Verifying"
            "missingFiles" -> "Files missing"
            "error" -> "Error"
            else -> ""
        }

        // IDs are never reused while the app is alive, even if two hashes have the same prefix.
        private val ids = mutableMapOf<String, Int>()
        @Synchronized private fun id(hash: String) = ids.getOrPut(hash) {
            var n = hash.hashCode() and Int.MAX_VALUE
            while (n == 0 || n in ids.values) n = (n + 1) and Int.MAX_VALUE
            n
        }
    }

    private fun form(fields: Array<out Pair<String, Any>>) = fields.joinToString("&") {
        it.first + "=" + URLEncoder.encode(it.second.toString(), "UTF-8")
    }

    fun get(path: String) = request(path, null)
    fun post(path: String, vararg fields: Pair<String, Any>) = request(path, form(fields).toByteArray())

    private fun request(path: String, data: ByteArray?, type: String = "application/x-www-form-urlencoded"): String =
        String(requestBytes(path, data, type), Charsets.UTF_8)

    /** A torrent's .torrent file (qBittorrent keeps it), or null for a magnet still without metadata. */
    fun exportTorrent(hash: String): ByteArray? = runCatching { requestBytes("torrents/export?hash=$hash", null) }
        .getOrNull()?.takeIf { it.isNotEmpty() && it[0] == 'd'.code.toByte() }

    private fun requestBytes(path: String, data: ByteArray?, type: String = "application/x-www-form-urlencoded", retry: Boolean = true): ByteArray {
        val login = path == "auth/login"
        if (!login && cookie == null) synchronized(Companion) {
            if (cookie == null) post("auth/login", "username" to user(ctx), "password" to password(ctx))
        }
        val conn = URL("$BASE/api/v2/$path").openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 2500
            conn.readTimeout = 15000
            conn.setRequestProperty("Referer", "$BASE/")
            if (!login) conn.setRequestProperty("Cookie", requireNotNull(cookie))
            if (data != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", type)
                conn.outputStream.use { it.write(data) }
            }
            val code = conn.responseCode
            if (!login && code == 403 && retry) {
                cookie = null
                return requestBytes(path, data, type, false)
            }
            if (login) {
                val sid = conn.getHeaderField("Set-Cookie")?.substringBefore(';')
                if (code !in 200..299 || sid.isNullOrBlank()) throw TransmissionApi.RpcException(
                    TransmissionApi.RpcException.AUTH, "qBittorrent login failed")
                cookie = sid
            }
            check(code in 200..299) { "qBittorrent ${path.substringBefore('?')} HTTP $code" }
            return conn.inputStream.use { it.readBytes() }
        } catch (e: java.net.ConnectException) {
            throw TransmissionApi.RpcException(TransmissionApi.RpcException.NOT_RUNNING, "qBittorrent is not running")
        } finally {
            conn.disconnect()
        }
    }

    fun syncFolders() {
        val sm = MediaStorageManager.getInstance(ctx)
        val prefs = JSONObject(get("app/preferences"))
        val path = ctx.getSharedPreferences("fishbowl", 0).getString("qbit_dir", null) ?: sm.torrents.absolutePath
        if (prefs.optString("save_path").trimEnd('/') != path.trimEnd('/')) {
            post("app/setPreferences", "json" to JSONObject().put("save_path", path))
        }
        val cats = JSONObject(get("torrents/categories"))
        for ((name, dir) in mapOf("radarr" to sm.radarrDownloadsDir, "sonarr" to sm.sonarrDownloadsDir)) {
            if (cats.optJSONObject(name)?.optString("savePath") == dir.absolutePath) continue
            val op = if (cats.has(name)) "editCategory" else "createCategory"
            post("torrents/$op", "category" to name, "savePath" to dir.absolutePath)
        }
    }

    private fun JSONArray.rows() = (0 until length()).map { getJSONObject(it) }

    private fun torrent(t: JSONObject, fields: String): JSONObject {
        val hash = t.getString("hash")
        val state = t.getString("state")
        val error = state in listOf("error", "missingFiles", "unknown")
        val status = when {
            error || state.startsWith("stopped") || state.startsWith("paused") -> 0
            state.startsWith("checking") -> 2
            state == "queuedDL" -> 3
            state == "queuedUP" -> 5
            state.endsWith("UP") || state == "uploading" -> 6
            else -> 4
        }
        val o = JSONObject().put("id", id(hash)).put("hashString", hash).put("status", status)
            .put("error", if (error) 3 else 0).put("errorString", if (error) state else "")
            .put("isFinished", t.optDouble("progress", 0.0) >= 1)
            .put("peersConnected", t.optInt("num_seeds") + t.optInt("num_leechs"))
            .put("metadataPercentComplete", if (state.contains("meta", true)) 0 else 1)
            .put("labels", JSONArray(t.optString("tags").split(", ").filter { it.isNotBlank() }))
            .put("eta", t.optInt("eta").let { if (it >= 8640000) -1 else it })
            .put("stateNote", stateNote(state, t))
        for ((key, src) in mapOf("name" to "name", "percentDone" to "progress", "rateDownload" to "dlspeed",
            "rateUpload" to "upspeed", "totalSize" to "total_size", "sizeWhenDone" to "size", "leftUntilDone" to "amount_left",
            "uploadRatio" to "ratio", "addedDate" to "added_on", "doneDate" to "completion_on", "downloadDir" to "save_path",
            "queuePosition" to "priority", "downloadedEver" to "downloaded", "uploadedEver" to "uploaded",
            "magnetLink" to "magnet_uri", "activityDate" to "last_activity", "peersSendingToUs" to "num_seeds",
            "peersGettingFromUs" to "num_leechs")) o.put(key, t.opt(src))
        for ((key, src) in mapOf("download" to "dl_limit", "upload" to "up_limit")) {
            val limit = t.optLong(src)
            o.put("${key}Limited", limit > 0).put("${key}Limit", limit.coerceAtLeast(0) / 1024)
        }
        if ("files" in fields) {
            val files = JSONArray()
            for (f in JSONArray(get("torrents/files?hash=$hash")).rows()) {
                val size = f.getLong("size")
                files.put(JSONObject().put("name", f.getString("name")).put("length", size)
                    .put("bytesCompleted", (size * f.optDouble("progress", 0.0)).toLong())
                    .put("wanted", f.optInt("priority") != 0).put("priority", if (f.optInt("priority") > 1) 1 else 0))
            }
            o.put("files", files).put("fileStats", files)
        }
        if ("tracker" in fields || "isPrivate" in fields) {
            val props = JSONObject(get("torrents/properties?hash=$hash"))
            o.put("isPrivate", t.optBoolean("private", props.optBoolean("is_private", true)))
            for (k in listOf("comment", "creator")) o.put(k, props.optString(k))
            val trackers = JSONArray(get("torrents/trackers?hash=$hash")).rows().filter { !it.optString("url").startsWith("**") }
            o.put("trackerList", trackers.joinToString("\n") { it.optString("url") })
            o.put("trackerStats", JSONArray(trackers.map { it.put("announce", it.optString("url"))
                .put("lastAnnounceResult", it.optString("msg")).put("lastAnnounceSucceeded", it.optInt("status") == 2)
                .put("seederCount", it.optInt("num_seeds")).put("leecherCount", it.optInt("num_leeches")) }))
        }
        if ("\"peers\"" in fields) {
            val peers = JSONObject(get("sync/torrentPeers?hash=$hash")).optJSONObject("peers") ?: JSONObject()
            o.put("peers", JSONArray(peers.keys().asSequence().map { peers.getJSONObject(it) }.map {
                it.put("address", it.optString("ip")).put("clientName", it.optString("client"))
                    .put("rateToClient", it.optLong("dl_speed")).put("rateToPeer", it.optLong("up_speed"))
            }.toList()))
        }
        return o
    }

    private val preferences = mapOf(
        "download-dir" to "save_path", "incomplete-dir" to "temp_path", "incomplete-dir-enabled" to "temp_path_enabled",
        "seedRatioLimited" to "max_ratio_enabled", "seedRatioLimit" to "max_ratio",
        "idle-seeding-limit-enabled" to "max_inactive_seeding_time_enabled",
        "idle-seeding-limit" to "max_inactive_seeding_time", "peer-limit-global" to "max_connec",
        "peer-limit-per-torrent" to "max_connec_per_torrent", "download-queue-enabled" to "queueing_enabled",
        "download-queue-size" to "max_active_downloads", "seed-queue-size" to "max_active_uploads",
        "dht-enabled" to "dht", "pex-enabled" to "pex", "lpd-enabled" to "lsd"
    )

    private fun session(a: JSONObject?): JSONObject {
        val o = JSONObject()
        val prefs = if (a == null) JSONObject(get("app/preferences")) else JSONObject()
        for ((field, key) in preferences) {
            if (a == null) o.put(field, prefs.opt(key))
            else if (a.has(field)) prefs.put(key, a.get(field))
        }
        for ((direction, key) in mapOf("down" to "dl_limit", "up" to "up_limit")) {
            val field = "speed-limit-$direction"
            val alt = "alt-speed-$direction"
            if (a == null) {
                o.put(field, prefs.optLong(key) / 1024).put("$field-enabled", prefs.optLong(key) > 0)
                o.put(alt, prefs.optLong("alt_$key") / 1024)
            } else {
                if (a.has(field) || a.has("$field-enabled")) prefs.put(key,
                    if (a.optBoolean("$field-enabled", true)) a.optLong(field) * 1024 else 0L)
                if (a.has(alt)) prefs.put("alt_$key", a.optLong(alt) * 1024)
            }
        }
        if (a == null) return o.put("version", get("app/version").trim().removePrefix("v")).put("rpc-version", 2)
            .put("encryption", when (prefs.optInt("encryption")) { 1 -> "required"; 2 -> "tolerated"; else -> "preferred" })
            .put("start-added-torrents", !prefs.optBoolean("add_stopped_enabled"))
            .put("seed-queue-enabled", prefs.optBoolean("queueing_enabled"))
            .put("alt-speed-enabled", get("transfer/speedLimitsMode").trim() == "1")
        if (a.has("encryption")) prefs.put("encryption", when (a.getString("encryption")) {
            "required" -> 1; "tolerated" -> 2; else -> 0
        })
        if (a.has("start-added-torrents")) prefs.put("add_stopped_enabled", !a.getBoolean("start-added-torrents"))
        if (a.has("alt-speed-enabled") && a.getBoolean("alt-speed-enabled") != (get("transfer/speedLimitsMode").trim() == "1"))
            post("transfer/toggleSpeedLimitsMode")
        if (prefs.length() > 0) post("app/setPreferences", "json" to prefs)
        if (a.has("download-dir")) ctx.getSharedPreferences("fishbowl", 0).edit().putString("qbit_dir", a.getString("download-dir")).apply()
        return o
    }

    private fun add(a: JSONObject) {
        val boundary = UUID.randomUUID().toString()
        val bytes = java.io.ByteArrayOutputStream()
        fun line(s: String) = bytes.write((s + "\r\n").toByteArray())
        fun field(name: String, value: String) {
            line("--$boundary")
            line("Content-Disposition: form-data; name=\"$name\"")
            line("")
            line(value)
        }
        field("stopped", a.optBoolean("paused").toString())
        if (a.has("download-dir")) field("savepath", a.getString("download-dir"))
        if (a.optString("category").isNotEmpty()) field("category", a.getString("category"))
        if (a.has("filename")) field("urls", a.getString("filename"))
        else {
            line("--$boundary")
            line("Content-Disposition: form-data; name=\"torrents\"; filename=\"download.torrent\"")
            line("Content-Type: application/x-bittorrent")
            line("")
            bytes.write(Base64.decode(a.getString("metainfo"), Base64.DEFAULT))
            line("")
        }
        line("--$boundary--")
        check(request("torrents/add", bytes.toByteArray(), "multipart/form-data; boundary=$boundary").trim() != "Fails.") {
            "qBittorrent rejected the torrent"
        }
    }

    fun rpc(method: String, a: JSONObject): JSONObject {
        val out = JSONObject()
        when (method) {
            "session-get" -> return session(null)
            "session-set" -> return session(a)
            "session-stats" -> {
                val stats = JSONObject(get("transfer/info"))
                val current = JSONObject().put("downloadedBytes", stats.optLong("dl_info_data"))
                    .put("uploadedBytes", stats.optLong("up_info_data"))
                return out.put("downloadSpeed", stats.optLong("dl_info_speed")).put("uploadSpeed", stats.optLong("up_info_speed"))
                    .put("current-stats", current)
            }
            "free-space" -> return out.put("size-bytes", File(a.getString("path")).usableSpace)
            "torrent-add" -> { add(a); return out.put("torrent-added", JSONObject()) }
            // qBittorrent's own settings screen: its preferences as they are, plus the live connection status.
            "qbit-prefs" -> return out.put("prefs", JSONObject(get("app/preferences")))
                .put("transfer", JSONObject(get("transfer/info")))
                .put("version", get("app/version").trim().removePrefix("v"))
            "qbit-prefs-set" -> { post("app/setPreferences", "json" to a); return out }
            "qbit-log" -> return out.put("log", JSONArray(get("log/main?last_known_id=${a.optInt("after", -1)}")))
            "port-test" -> return out.put("port-is-open", JSONObject(get("transfer/info")).optString("connection_status") == "connected")
        }
        val requested = a.optJSONArray("ids")?.let { array -> (0 until array.length()).map { array.getInt(it) }.toSet() }
        val rows = JSONArray(get("torrents/info")).rows().filter { requested == null || id(it.getString("hash")) in requested }
        if (method == "torrent-get") return out.put("torrents", JSONArray(rows.map { torrent(it, a.optString("fields")) }))
        if (requested != null) check(requested.isNotEmpty() && rows.size == requested.size) { "Torrent no longer available" }
        val hashes = rows.joinToString("|") { it.getString("hash") }
        if (hashes.isEmpty()) return out
        fun action(name: String, vararg extra: Pair<String, Any>) {
            post("torrents/$name", "hashes" to hashes, *extra)
        }
        when (method) {
            "torrent-start" -> action("start")
            "torrent-start-now" -> action("setForceStart", "value" to true)
            "torrent-stop" -> action("stop")
            "torrent-verify" -> action("recheck")
            "torrent-reannounce" -> action("reannounce")
            "torrent-remove" -> action("delete", "deleteFiles" to a.optBoolean("delete-local-data"))
            "torrent-set-location" -> action("setLocation", "location" to a.getString("location"))
            "queue-move-top" -> action("topPrio")
            "queue-move-up" -> action("increasePrio")
            "queue-move-down" -> action("decreasePrio")
            "queue-move-bottom" -> action("bottomPrio")
            "torrent-set" -> {
                if (a.has("trackerList")) {
                    val t = rows.single()
                    check(!t.optBoolean("private", true)) { "Private torrent" }
                    post("torrents/addTrackers", "hash" to hashes, "urls" to a.getString("trackerList"))
                }
                for ((key, priority) in mapOf("files-wanted" to 1, "files-unwanted" to 0, "priority-high" to 6,
                    "priority-normal" to 1, "priority-low" to 1)) {
                    val indexes = a.optJSONArray(key) ?: continue
                    post("torrents/filePrio", "hash" to hashes, "id" to indexes.join("|"), "priority" to priority)
                }
                for (dir in listOf("download", "upload")) if (a.has("${dir}Limited")) {
                    val limit = if (a.getBoolean("${dir}Limited")) a.getLong("${dir}Limit") * 1024 else -1L
                    action(if (dir == "download") "setDownloadLimit" else "setUploadLimit", "limit" to limit)
                }
                if (a.has("labels")) {
                    val labels = a.getJSONArray("labels")
                    action("removeTags", "tags" to "")
                    if (labels.length() > 0) action("addTags", "tags" to (0 until labels.length()).joinToString(",") { labels.getString(it) })
                }
                if (a.has("seedRatioMode")) action("setShareLimits",
                    "ratioLimit" to when (a.optInt("seedRatioMode")) { 1 -> a.optDouble("seedRatioLimit"); 2 -> -1.0; else -> -2.0 },
                    "seedingTimeLimit" to -2, "inactiveSeedingTimeLimit" to -2)
                if (a.has("bandwidthPriority")) action(when (a.optInt("bandwidthPriority")) {
                    1 -> "topPrio"; -1 -> "bottomPrio"; else -> "increasePrio"
                })
            }
            else -> error("Unsupported qBittorrent command: $method")
        }
        return out
    }
}
