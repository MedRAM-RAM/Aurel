package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Part of the automatic account / stack sync: one set of folders shared by every service.
 *
 *  - Folders: Downloads/radarr and Downloads/sonarr (where Transmission downloads for Radarr / Sonarr),
 *    Movies and TV (the libraries).
 *  - Radarr / Sonarr: the library folder is a root folder, and the Transmission download client uses the
 *    Transmission download folder (= Downloads/radarr, Downloads/sonarr; no category, see fixClient),
 *    corrected when it points elsewhere.
 *  - Jellyfin: the same Movies / TV folders are libraries (added to an existing library of that type, or a new
 *    library is created).
 *  - Jellyfin API keys "Radarr" and "Sonarr" are created and each service gets an "Emby / Jellyfin"
 *    connection with its key, so every import or rename refreshes the Jellyfin library.
 *  - Moving is done by Radarr / Sonarr themselves, never by the app: completed download handling is on, and
 *    they rename and move each finished download from their own Transmission download folder into their root
 *    folder (renaming on). Torrents saved by hand in Downloads/radarr or Downloads/sonarr are picked up too,
 *    because Radarr / Sonarr import non-grabbed downloads that sit in their folder.
 *
 * API keys travel only in headers and request bodies, never in a URL or a log line.
 */
object StackFolderSync {
    private const val TAG = "StackFolderSync"
    private val RADARR get() = Ports.radarr
    private val SONARR get() = Ports.sonarr
    private val JELLYFIN get() = Ports.jellyfin

    private val EVENTS = arrayOf(
        "onDownload", "onUpgrade", "onRename", "onImportComplete",
        "onMovieDelete", "onMovieFileDelete", "onMovieFileDeleteForUpgrade",
        "onSeriesDelete", "onEpisodeFileDelete", "onEpisodeFileDeleteForUpgrade",
    )

    // ------------------------------------------------------------------ folders + links

    /** Blocking. Safe to call often: every step checks first and only changes what is missing or wrong. */
    @JvmStatic
    @Synchronized
    fun syncFolders(ctx: Context, log: StringBuilder?) {
        val app = ctx.applicationContext
        val sm = MediaStorageManager.getInstance(app) ?: return
        val movies = sm.moviesDir
        val tv = sm.tvDir
        val dlRadarr = sm.radarrDownloadsDir
        val dlSonarr = sm.sonarrDownloadsDir
        for (f in arrayOf(movies, tv, dlRadarr, dlSonarr)) {
            try { if (!f.exists()) f.mkdirs() } catch (_: Throwable) {}
        }
        val mgr = MediaServiceManager.getInstance(app)

        if (portOpen(RADARR)) {
            val key = mgr.getServiceApiKey("radarr")
            if (!key.isNullOrEmpty()) {
                ensureRootFolder(RADARR, key, movies.absolutePath, "Radarr", log)
                fixClient(RADARR, key, "movie", dlRadarr.absolutePath, "radarr", "Radarr", log)
                moveGrabbedTorrents(app, sm, RADARR, key, "radarr", "Radarr", log)
                letServiceImport(RADARR, key, "renameMovies", "Radarr", log)
            }
        }
        if (portOpen(SONARR)) {
            val key = mgr.getServiceApiKey("sonarr")
            if (!key.isNullOrEmpty()) {
                ensureRootFolder(SONARR, key, tv.absolutePath, "Sonarr", log)
                fixClient(SONARR, key, "tv", dlSonarr.absolutePath, "sonarr", "Sonarr", log)
                moveGrabbedTorrents(app, sm, SONARR, key, "sonarr", "Sonarr", log)
                letServiceImport(SONARR, key, "renameEpisodes", "Sonarr", log)
            }
        }
        if (portOpen(JELLYFIN)) {
            var changed = false
            changed = ensureJellyfinLibrary(app, "Movies", "movies", movies.absolutePath, log) or changed
            changed = ensureJellyfinLibrary(app, "TV Shows", "tvshows", tv.absolutePath, log) or changed
            if (changed) {
                try { JellyfinLibraryClient.refreshLibraries(app) } catch (_: Throwable) {}
            }
            if (portOpen(RADARR)) linkToJellyfin(app, mgr, "radarr", RADARR, "Radarr", log)
            if (portOpen(SONARR)) linkToJellyfin(app, mgr, "sonarr", SONARR, "Sonarr", log)
        }
    }

    private fun norm(p: String?): String {
        if (p == null) return ""
        var s = p.trim().replace('\\', '/')
        while (s.length > 1 && s.endsWith("/")) s = s.substring(0, s.length - 1)
        return s
    }

    /** True when [folder] is [root] or inside it. */
    private fun covers(root: String?, folder: String?): Boolean {
        val r = norm(root)
        val f = norm(folder)
        if (r.isEmpty() || f.isEmpty()) return false
        return f.equals(r, ignoreCase = true) || f.lowercase(Locale.ROOT).startsWith(r.lowercase(Locale.ROOT) + "/")
    }

    private fun ensureRootFolder(port: Int, key: String, path: String, name: String, log: StringBuilder?) {
        try {
            val roots = JSONArray(http("GET", port, "/api/v3/rootfolder", key, null))
            for (i in 0 until roots.length()) {
                val r = roots.optJSONObject(i)
                if (r != null && norm(r.optString("path")).equals(norm(path), ignoreCase = true)) return
            }
            http("POST", port, "/api/v3/rootfolder", key, JSONObject().put("path", path).toString())
            append(log, "[OK] $name root folder linked -> $path")
        } catch (t: Throwable) {
            append(log, "[WARN] $name root folder: ${t.message}")
        }
    }

    /**
     * Every Transmission download client of this service: directory = the service's own folder
     * (Downloads/radarr or Downloads/sonarr, never shared), no category (Radarr / Sonarr reject a client with both a
     * category and a directory: "Cannot use Category and Directory"), remove completed downloads after import.
     * Radarr / Sonarr list only the torrents inside their own folder, and also import finished torrents
     * they did not grab themselves when they sit in it.
     */
    private fun fixClient(port: Int, key: String, prefix: String, dir: String, category: String, name: String, log: StringBuilder?) {
        try {
            val arr = JSONArray(http("GET", port, "/api/v3/downloadclient", key, null))
            for (i in 0 until arr.length()) {
                val cl = arr.optJSONObject(i)
                if (cl == null || !"Transmission".equals(cl.optString("implementation"), ignoreCase = true)) continue
                var change = false
                if (!norm(fieldValue(cl, prefix + "Directory")).equals(norm(dir), ignoreCase = true)) {
                    setField(cl, prefix + "Directory", dir)
                    change = true
                }
                if (fieldValue(cl, prefix + "Category").isNotEmpty()) {
                    setField(cl, prefix + "Category", "")
                    change = true
                }
                if (!cl.optBoolean("enable", true)) continue
                if (!cl.optBoolean("removeCompletedDownloads", false)) { cl.put("removeCompletedDownloads", true); change = true }
                if (!change) continue
                http("PUT", port, "/api/v3/downloadclient/${cl.optInt("id")}?forceSave=true", key, cl.toString())
                append(log, "[OK] $name: Transmission downloads to $dir")
            }
        } catch (t: Throwable) {
            append(log, "[WARN] $name download client folder: ${t.message}")
        }
    }

    /**
     * Torrents this service grabbed while the client had a shared directory sit in Transmission's folder itself,
     * outside the service's own folder, so the service does not list them and never imports them. They are moved
     * (Transmission moves the data) into Downloads/radarr or Downloads/sonarr, where the service finds them and
     * imports them with its completed download handling. Only torrents in the service's own grab history are touched.
     */
    private fun moveGrabbedTorrents(app: Context, sm: MediaStorageManager, port: Int, key: String, category: String, name: String, log: StringBuilder?) {
        if (!portOpen(QBit.port(app))) return
        try {
            val grabbed = HashSet<String>()
            val hist = JSONObject(http("GET", port, "/api/v3/history?page=1&pageSize=500&sortKey=date&sortDirection=descending", key, null))
            val recs = hist.optJSONArray("records") ?: return
            for (i in 0 until recs.length()) {
                val id = recs.optJSONObject(i)?.optString("downloadId", "").orEmpty()
                if (id.isNotEmpty()) grabbed.add(id.uppercase(Locale.ROOT))
            }
            if (grabbed.isEmpty()) return
            val root = norm(sm.transmissionDownloadsDir.absolutePath)
            val target = if (category == "radarr") sm.radarrDownloadsDir else sm.sonarrDownloadsDir
            val tr = TransmissionApi.get(app).torrentGet(arrayOf("id", "hashString", "downloadDir"), null)
            val ids = ArrayList<Int>()
            for (i in 0 until tr.length()) {
                val t = tr.optJSONObject(i) ?: continue
                if (!norm(t.optString("downloadDir")).equals(root, ignoreCase = true)) continue
                if (t.optString("hashString").uppercase(Locale.ROOT) in grabbed) ids.add(t.optInt("id"))
            }
            if (ids.isEmpty()) return
            if (!target.exists()) target.mkdirs()
            TransmissionApi.get(app).torrentSetLocation(ids.toIntArray(), target.absolutePath, true)
            append(log, "[OK] $name: ${ids.size} torrent(s) moved into ${target.name}/ so $name imports them")
        } catch (t: Throwable) {
            append(log, "[WARN] $name torrent folder: ${t.message}")
        }
    }

    /** Completed download handling and renaming on: the service itself renames and moves finished downloads. */
    private fun letServiceImport(port: Int, key: String, renameField: String, name: String, log: StringBuilder?) {
        try {
            val dc = JSONObject(http("GET", port, "/api/v3/config/downloadclient", key, null))
            var change = false
            // hard links do not work on phone storage: always a plain copy
            if (dc.optBoolean("copyUsingHardlinks", false)) { dc.put("copyUsingHardlinks", false); change = true }
            if (!dc.optBoolean("enableCompletedDownloadHandling", false)) { dc.put("enableCompletedDownloadHandling", true); change = true }
            if (dc.has("autoRedownloadFailed") && !dc.optBoolean("autoRedownloadFailed", false)) { dc.put("autoRedownloadFailed", true); change = true }
            if (change) {
                http("PUT", port, "/api/v3/config/downloadclient/" + dc.optInt("id", 1), key, dc.toString())
                append(log, "[OK] $name: completed download handling on (it imports finished downloads itself)")
            }
        } catch (t: Throwable) {
            append(log, "[WARN] $name completed download handling: ${t.message}")
        }
        try {
            val nc = JSONObject(http("GET", port, "/api/v3/config/naming", key, null))
            if (!nc.optBoolean(renameField, false)) {
                nc.put(renameField, true)
                http("PUT", port, "/api/v3/config/naming/" + nc.optInt("id", 1), key, nc.toString())
                append(log, "[OK] $name: renaming on import enabled")
            }
        } catch (t: Throwable) {
            append(log, "[WARN] $name naming: ${t.message}")
        }
    }

    /**
     * Asks Radarr / Sonarr to rescan their library after files were deleted outside them (library auto-delete), so
     * they notice the missing files and, with "unmonitor deleted", do not download them again.
     */
    @JvmStatic
    fun rescanAfterDelete(ctx: Context, movies: Boolean, episodes: Boolean) {
        val mgr = MediaServiceManager.getInstance(ctx.applicationContext) ?: return
        try {
            if (movies && portOpen(RADARR)) {
                mgr.getServiceApiKey("radarr")?.let { http("POST", RADARR, "/api/v3/command", it, "{\"name\":\"RescanMovie\"}") }
            }
        } catch (t: Throwable) { Log.w(TAG, "Radarr rescan: ${t.message}") }
        try {
            if (episodes && portOpen(SONARR)) {
                mgr.getServiceApiKey("sonarr")?.let { http("POST", SONARR, "/api/v3/command", it, "{\"name\":\"RescanSeries\"}") }
            }
        } catch (t: Throwable) { Log.w(TAG, "Sonarr rescan: ${t.message}") }
    }

    /** Returns true when a library was created or a folder added. */
    private fun ensureJellyfinLibrary(app: Context, name: String, type: String, path: String, log: StringBuilder?): Boolean {
        try {
            val libs = JellyfinLibraryClient.virtualFolders(app)
            var sameType: JSONObject? = null
            val names = HashSet<String>()
            for (i in 0 until libs.length()) {
                val lib = libs.optJSONObject(i) ?: continue
                names.add(lib.optString("Name", "").lowercase(Locale.ROOT))
                val locs = lib.optJSONArray("Locations")
                if (locs != null) {
                    for (j in 0 until locs.length()) {
                        if (covers(locs.optString(j), path)) return false // already shown by Jellyfin
                    }
                }
                if (sameType == null && type.equals(lib.optString("CollectionType", ""), ignoreCase = true)) sameType = lib
            }
            if (sameType != null) {
                JellyfinLibraryClient.addLibraryPath(app, sameType.optString("Name"), path)
                append(log, "[OK] Jellyfin library '${sameType.optString("Name")}' now includes $path")
                return true
            }
            val libName = if (names.contains(name.lowercase(Locale.ROOT))) "$name (Aurel Server)" else name
            JellyfinLibraryClient.createLibrary(app, libName, type, path)
            append(log, "[OK] Jellyfin library '$libName' created -> $path")
            return true
        } catch (t: Throwable) {
            append(log, "[WARN] Jellyfin library $name: ${t.message}")
            return false
        }
    }

    // ------------------------------------------------------------------ Radarr / Sonarr -> Jellyfin (API key)

    /**
     * Creates (or reuses) a Jellyfin API key named after the service and registers an "Emby / Jellyfin" connection
     * in the service with it, so Jellyfin refreshes its library after each import, upgrade, rename or delete.
     */
    private fun linkToJellyfin(app: Context, mgr: MediaServiceManager, id: String, port: Int, name: String, log: StringBuilder?) {
        try {
            val arrKey = mgr.getServiceApiKey(id)
            if (arrKey.isNullOrEmpty()) return
            val jfKey = JellyfinLibraryClient.ensureApiKey(app, name)

            val existing = JSONArray(http("GET", port, "/api/v3/notification", arrKey, null))
            var current: JSONObject? = null
            for (i in 0 until existing.length()) {
                val n = existing.optJSONObject(i)
                if (n == null || !"MediaBrowser".equals(n.optString("implementation"), ignoreCase = true)) continue
                val host = fieldValue(n, "host")
                if (host.isEmpty() || "127.0.0.1" == host || "localhost".equals(host, ignoreCase = true)) {
                    current = n
                    break
                }
            }
            if (current != null) {
                val change = setField(current, "host", "127.0.0.1") or
                    setField(current, "port", JELLYFIN) or
                    setField(current, "useSsl", false) or
                    setField(current, "apiKey", jfKey) or
                    setField(current, "updateLibrary", true) or
                    enableEvents(current)
                if (change) {
                    http("PUT", port, "/api/v3/notification/${current.optInt("id")}?forceSave=true", arrKey, current.toString())
                    append(log, "[OK] $name -> Jellyfin connection updated (API key '$name')")
                } else {
                    append(log, "[OK] $name -> Jellyfin connection verified")
                }
                return
            }

            val schema = JSONArray(http("GET", port, "/api/v3/notification/schema", arrKey, null))
            var n: JSONObject? = null
            for (i in 0 until schema.length()) {
                val s = schema.optJSONObject(i)
                if (s != null && "MediaBrowser".equals(s.optString("implementation"), ignoreCase = true)) { n = s; break }
            }
            if (n == null) {
                append(log, "[WARN] $name has no Emby / Jellyfin connection type")
                return
            }
            n.remove("id")
            n.put("name", "Jellyfin")
            n.put("tags", JSONArray())
            setField(n, "host", "127.0.0.1")
            setField(n, "port", JELLYFIN)
            setField(n, "useSsl", false)
            setField(n, "apiKey", jfKey)
            setField(n, "notify", false)
            setField(n, "updateLibrary", true)
            enableEvents(n)
            http("POST", port, "/api/v3/notification?forceSave=true", arrKey, n.toString())
            append(log, "[OK] $name linked to Jellyfin (API key '$name' created in Jellyfin)")
        } catch (t: Throwable) {
            append(log, "[WARN] $name -> Jellyfin link: ${t.message}")
        }
    }

    /** Turns on the library-changing events the connection supports. */
    private fun enableEvents(n: JSONObject): Boolean {
        var change = false
        for (ev in EVENTS) {
            val sup = "supports" + ev[0].uppercaseChar() + ev.substring(1)
            if (!n.has(ev)) continue
            if (n.has(sup) && !n.optBoolean(sup, true)) continue
            if (!n.optBoolean(ev, false)) {
                n.put(ev, true)
                change = true
            }
        }
        return change
    }

    private fun fieldValue(n: JSONObject, field: String): String {
        val fields = n.optJSONArray("fields") ?: return ""
        for (i in 0 until fields.length()) {
            val f = fields.optJSONObject(i)
            if (f != null && field.equals(f.optString("name"), ignoreCase = true)) return f.optString("value", "")
        }
        return ""
    }

    /** Sets a field value; returns true when it changed. */
    private fun setField(n: JSONObject, field: String, value: Any): Boolean {
        var fields = n.optJSONArray("fields")
        if (fields == null) {
            fields = JSONArray()
            n.put("fields", fields)
        }
        for (i in 0 until fields.length()) {
            val f = fields.optJSONObject(i)
            if (f == null || !field.equals(f.optString("name"), ignoreCase = true)) continue
            val old = f.opt("value")
            if (old != null && old.toString() == value.toString()) return false
            f.put("value", value)
            return true
        }
        fields.put(JSONObject().put("name", field).put("value", value))
        return true
    }

    // ------------------------------------------------------------------ http

    private fun append(log: StringBuilder?, line: String) {
        log?.append(line)?.append('\n')
        Log.i(TAG, line)
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }
        true
    } catch (_: Throwable) {
        false
    }

    /** Local *arr call; the key goes in the X-Api-Key header only. */
    @Throws(Exception::class)
    private fun http(method: String, port: Int, path: String, apiKey: String, body: String?): String {
        var c: HttpURLConnection? = null
        try {
            c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 20000
            c.requestMethod = method
            c.setRequestProperty("X-Api-Key", apiKey)
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { r -> r.lineSequence().joinToString("") } ?: ""
            if (code >= 400) {
                val msg = if (text.length > 160) text.substring(0, 160) else text
                throw Exception("HTTP $code at " + path.replace(Regex("\\?.*"), "") + if (msg.isEmpty()) "" else ": $msg")
            }
            return text
        } finally {
            c?.disconnect()
        }
    }
}
