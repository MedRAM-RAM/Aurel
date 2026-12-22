package com.medram.aurelserver.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Thin client for the local Sonarr REST API (http://127.0.0.1:8989/api/v3; the v3 API is also what
 * Sonarr v4 serves). Every method blocks: call it from a background thread.
 *
 * Errors are [ApiException]s with readable messages: "not running" for a refused connection,
 * and the server's own validation `errorMessage` / `message` for 4xx answers.
 */
class SonarrApi internal constructor(private val key: String, private val base: String = BASE) {

    /** Readable failure with a coarse kind so the screen can show a "not running" state. */
    class ApiException(@JvmField val kind: Int, @JvmField val httpCode: Int, message: String) : Exception(message) {
        companion object {
            const val OTHER = 0
            const val NOT_RUNNING = 1
            const val AUTH = 2
            const val TIMEOUT = 3
            const val NO_KEY = 4
        }
    }

    // ------------------------------------------------------------------ transport

    @Throws(Exception::class)
    private fun call(method: String, path: String, body: String?, timeoutMs: Int): String {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(base + path).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.requestMethod = method
            conn.setRequestProperty("X-Api-Key", key)
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = readAll(if (code >= 400) conn.errorStream else conn.inputStream, MAX_BODY_BYTES)
            if (code == 401) {
                cachedKey = null
                throw ApiException(
                    ApiException.AUTH, code,
                    "Sonarr rejected the API key (HTTP 401). Restart it in Settings > Start & stop services, then try again."
                )
            }
            if (code >= 400) throw ApiException(ApiException.OTHER, code, errorMessage(code, text))
            return text
        } catch (e: ConnectException) {
            throw ApiException(ApiException.NOT_RUNNING, 0, NOT_RUNNING)
        } catch (e: NoRouteToHostException) {
            throw ApiException(ApiException.NOT_RUNNING, 0, NOT_RUNNING)
        } catch (e: SocketTimeoutException) {
            throw ApiException(ApiException.TIMEOUT, 0, "Sonarr did not answer in time. It may be busy; try again shortly.")
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            val m = e.message.toString()
            if (m.contains("ECONNREFUSED") || m.contains("Failed to connect") || m.contains("Connection refused")) {
                throw ApiException(ApiException.NOT_RUNNING, 0, NOT_RUNNING)
            }
            throw ApiException(ApiException.OTHER, 0, "Sonarr connection failed: $m")
        } finally {
            conn?.disconnect()
        }
    }

    @Throws(Exception::class)
    private fun arr(path: String, timeoutMs: Int = 30000): JSONArray {
        val r = call("GET", path, null, timeoutMs).trim()
        if (r.isEmpty()) return JSONArray()
        try {
            return JSONArray(r)
        } catch (e: JSONException) {
            throw ApiException(ApiException.OTHER, 0, "Sonarr sent an unexpected response.")
        }
    }

    @Throws(Exception::class)
    private fun obj(path: String): JSONObject {
        val r = call("GET", path, null, 30000).trim()
        if (r.isEmpty()) return JSONObject()
        try {
            return JSONObject(r)
        } catch (e: JSONException) {
            throw ApiException(ApiException.OTHER, 0, "Sonarr sent an unexpected response.")
        }
    }

    private fun objectOrEmpty(raw: String): JSONObject = raw.trim().let { if (it.startsWith("{")) JSONObject(it) else JSONObject() }

    private fun objectOf(raw: String): JSONObject = raw.trim().let { if (it.isEmpty()) JSONObject() else JSONObject(it) }

    // ------------------------------------------------------------------ images

    /**
     * Downloads and decodes a cover image (local MediaCover path or a remote URL). For local posters the
     * small "-250" variant Sonarr generates is tried first. Returns null on failure.
     */
    fun loadImage(url: String?, maxWidthPx: Int): Bitmap? {
        if (url.isNullOrEmpty()) return null
        val full = if (url.startsWith("http")) url else HOST + (if (url.startsWith("/")) "" else "/") + url
        if (full.startsWith(HOST) && maxWidthPx <= 400) {
            val small = full.replaceFirst(Regex("/poster\\.jpg"), "/poster-250.jpg")
            if (small != full) fetchBitmap(small, maxWidthPx)?.let { return it }
        }
        return fetchBitmap(full, maxWidthPx)
    }

    private fun fetchBitmap(full: String, maxWidthPx: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(full).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            if (full.startsWith(HOST)) conn.setRequestProperty("X-Api-Key", key)
            if (conn.responseCode >= 400) return null
            val bos = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    bos.write(buf, 0, n)
                    if (bos.size() > MAX_IMAGE_BYTES) return null
                }
            }
            val data = bos.toByteArray()
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= maxOf(1, maxWidthPx)) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            o2.inPreferredConfig = Bitmap.Config.RGB_565
            return BitmapFactory.decodeByteArray(data, 0, data.size, o2)
        } catch (t: Throwable) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    // ------------------------------------------------------------------ series

    @Throws(Exception::class)
    fun series(): JSONArray = arr("/series", 60000)

    @Throws(Exception::class)
    fun series(id: Int): JSONObject = obj("/series/$id")

    @Throws(Exception::class)
    fun lookup(term: String?): JSONArray = arr("/series/lookup?term=" + enc(term), 60000)

    /** PUT /series/{id}: monitored flags and season monitoring (Sonarr updates the season's episodes too). */
    @Throws(Exception::class)
    fun putSeries(series: JSONObject) {
        call("PUT", "/series/" + series.getInt("id"), series.toString(), 30000)
    }

    @Throws(Exception::class)
    fun deleteSeries(id: Int, deleteFiles: Boolean) {
        call("DELETE", "/series/$id?deleteFiles=$deleteFiles&addImportListExclusion=false", null, 120000)
    }

    /**
     * POST /series from a lookup result. monitor (MonitorTypes): all, future, missing, existing, pilot,
     * firstSeason, lastSeason, none.
     */
    @Throws(Exception::class)
    fun addSeries(
        lookup: JSONObject, rootFolder: String?, qualityProfileId: Int, monitor: String?,
        seasonFolder: Boolean, seriesType: String?, searchMissing: Boolean
    ): JSONObject {
        val body = JSONObject(lookup.toString())
        body.remove("id")
        body.put("rootFolderPath", rootFolder)
        body.put("qualityProfileId", qualityProfileId)
        body.put("monitored", "none" != monitor)
        body.put("seasonFolder", seasonFolder)
        body.put("seriesType", seriesType)
        if (!body.has("tags")) body.put("tags", JSONArray())
        if (!body.has("languageProfileId")) {
            try {
                // Sonarr v3 requires a language profile; v4 keeps a single deprecated one (or none).
                val lp = arr("/languageprofile")
                val first = if (lp.length() > 0) lp.optJSONObject(0) else null
                if (first != null) body.put("languageProfileId", first.optInt("id", 1))
            } catch (ignored: Throwable) {
                // not available: v4
            }
        }
        val opts = JSONObject()
        opts.put("monitor", monitor)
        opts.put("searchForMissingEpisodes", searchMissing)
        opts.put("searchForCutoffUnmetEpisodes", false)
        opts.put("ignoreEpisodesWithFiles", false)
        opts.put("ignoreEpisodesWithoutFiles", false)
        body.put("addOptions", opts)
        return objectOrEmpty(call("POST", "/series", body.toString(), 60000))
    }

    // ------------------------------------------------------------------ episodes

    @Throws(Exception::class)
    fun episodes(seriesId: Int): JSONArray = arr("/episode?seriesId=$seriesId&includeEpisodeFile=true", 60000)

    /** PUT /episode/monitor {episodeIds, monitored} (EpisodesMonitoredResource). */
    @Throws(Exception::class)
    fun monitorEpisodes(episodeIds: IntArray, monitored: Boolean) {
        val ids = JSONArray()
        for (id in episodeIds) ids.put(id)
        val b = JSONObject()
        b.put("episodeIds", ids)
        b.put("monitored", monitored)
        call("PUT", "/episode/monitor", b.toString(), 20000)
    }

    @Throws(Exception::class)
    fun deleteEpisodeFile(episodeFileId: Int) {
        call("DELETE", "/episodefile/$episodeFileId", null, 30000)
    }

    // ------------------------------------------------------------------ commands

    @Throws(Exception::class)
    fun command(json: String) {
        call("POST", "/command", json, 20000)
    }

    @Throws(Exception::class)
    fun searchSeries(seriesId: Int) = command("{\"name\":\"SeriesSearch\",\"seriesId\":$seriesId}")

    @Throws(Exception::class)
    fun searchSeason(seriesId: Int, season: Int) =
        command("{\"name\":\"SeasonSearch\",\"seriesId\":$seriesId,\"seasonNumber\":$season}")

    @Throws(Exception::class)
    fun searchEpisode(episodeId: Int) = command("{\"name\":\"EpisodeSearch\",\"episodeIds\":[$episodeId]}")

    @Throws(Exception::class)
    fun searchAllMissing() = command("{\"name\":\"MissingEpisodeSearch\",\"monitored\":true}")

    /** v4 reads "seriesIds", v3 reads "seriesId"; each ignores the other, so one series is refreshed either way. */
    @Throws(Exception::class)
    fun refreshSeries(seriesId: Int) =
        command("{\"name\":\"RefreshSeries\",\"seriesIds\":[$seriesId],\"seriesId\":$seriesId}")

    @Throws(Exception::class)
    fun rescanSeries(seriesId: Int) = command("{\"name\":\"RescanSeries\",\"seriesId\":$seriesId}")

    @Throws(Exception::class)
    fun simpleCommand(name: String) = command(JSONObject().put("name", name).toString())

    // ------------------------------------------------------------------ releases (interactive search)

    @Throws(Exception::class)
    fun releasesForEpisode(episodeId: Int): JSONArray = arr("/release?episodeId=$episodeId", 180000)

    @Throws(Exception::class)
    fun releasesForSeason(seriesId: Int, season: Int): JSONArray = arr("/release?seriesId=$seriesId&seasonNumber=$season", 180000)

    /**
     * POST /release with the release's guid + indexerId (Sonarr finds the cached search result by them;
     * the cache expires about 30 minutes after the search).
     */
    @Throws(Exception::class)
    fun grabRelease(release: JSONObject) {
        val b = JSONObject()
        b.put("guid", release.optString("guid"))
        b.put("indexerId", release.optInt("indexerId"))
        call("POST", "/release", b.toString(), 60000)
    }

    /** POST /release/push: a Prowlarr result; Sonarr grabs it when it accepts it, otherwise the reason is thrown. */
    @Throws(Exception::class)
    fun pushRelease(release: JSONObject) {
        ReleasePush.refusal(call("POST", "/release/push", ReleasePush.body(release), 60000))?.let { throw Exception(it) }
    }

    // ------------------------------------------------------------------ queue / history / calendar / wanted

    /** Paging resource: {page, pageSize, totalRecords, records[]}. */
    @Throws(Exception::class)
    fun queue(page: Int, pageSize: Int): JSONObject =
        obj("/queue?page=$page&pageSize=$pageSize&includeUnknownSeriesItems=false&includeSeries=true&includeEpisode=true")

    /**
     * DELETE /queue/{id}. skipRedownload=false lets Sonarr search for a replacement after blocklisting
     * (Sonarr v4; ignored by v3).
     */
    @Throws(Exception::class)
    fun removeQueueItem(id: Int, removeFromClient: Boolean, blocklist: Boolean, skipRedownload: Boolean) {
        call("DELETE", "/queue/$id?removeFromClient=$removeFromClient&blocklist=$blocklist&skipRedownload=$skipRedownload", null, 30000)
    }

    /** Paging resource: {page, pageSize, totalRecords, records[]}. */
    @Throws(Exception::class)
    fun history(page: Int, pageSize: Int): JSONObject =
        obj("/history?page=$page&pageSize=$pageSize&includeSeries=true&includeEpisode=true&sortKey=date&sortDirection=descending")

    /** start / end are ISO-8601 UTC instants, see [isoUtc]. */
    @Throws(Exception::class)
    fun calendar(startIsoUtc: String?, endIsoUtc: String?): JSONArray =
        arr("/calendar?start=" + enc(startIsoUtc) + "&end=" + enc(endIsoUtc) + "&unmonitored=false&includeSeries=true&includeEpisodeFile=false")

    /** Paging resource of monitored missing episodes, newest air date first. */
    @Throws(Exception::class)
    fun wantedMissing(page: Int, pageSize: Int): JSONObject =
        obj("/wanted/missing?page=$page&pageSize=$pageSize&monitored=true&includeSeries=true&sortKey=episodes.airDateUtc&sortDirection=descending")

    // ------------------------------------------------------------------ system / settings

    @Throws(Exception::class)
    fun status(): JSONObject = obj("/system/status")

    @Throws(Exception::class)
    fun health(): JSONArray = arr("/health")

    @Throws(Exception::class)
    fun diskSpace(): JSONArray = arr("/diskspace")

    @Throws(Exception::class)
    fun rootFolders(): JSONArray = arr("/rootfolder")

    @Throws(Exception::class)
    fun addRootFolder(path: String) {
        call("POST", "/rootfolder", JSONObject().put("path", path).toString(), 30000)
    }

    @Throws(Exception::class)
    fun deleteRootFolder(id: Int) {
        call("DELETE", "/rootfolder/$id", null, 30000)
    }

    // ------------------------------------------------------------------ file management (media management / naming / import)

    @Throws(Exception::class)
    fun mediaManagementConfig(): JSONObject = obj("/config/mediamanagement")

    @Throws(Exception::class)
    fun saveMediaManagementConfig(cfg: JSONObject) {
        call("PUT", "/config/mediamanagement/" + cfg.optInt("id", 1), cfg.toString(), 30000)
    }

    @Throws(Exception::class)
    fun namingConfig(): JSONObject = obj("/config/naming")

    @Throws(Exception::class)
    fun saveNamingConfig(cfg: JSONObject) {
        call("PUT", "/config/naming/" + cfg.optInt("id", 1), cfg.toString(), 30000)
    }

    /** POST /command and returns the queued command (its "id" is used with [commandStatus]). */
    @Throws(Exception::class)
    fun startCommand(body: JSONObject): JSONObject = objectOrEmpty(call("POST", "/command", body.toString(), 30000))

    /** GET /command/{id}: status (queued, started, completed, failed...), message and exception. */
    @Throws(Exception::class)
    fun commandStatus(id: Int): JSONObject = obj("/command/$id")

    /** Recent "downloadFolderImported" history records (data.droppedPath = the file that was imported). */
    @Throws(Exception::class)
    fun recentImports(pageSize: Int): JSONArray {
        val r = call("GET", "/history?page=1&pageSize=$pageSize&sortKey=date&sortDirection=descending", null, 60000)
        val recs = objectOrEmpty(r).optJSONArray("records")
        val out = JSONArray()
        for (i in 0 until (recs?.length() ?: 0)) {
            val h = recs!!.optJSONObject(i)
            if (h != null && "downloadFolderImported".equals(h.optString("eventType"), ignoreCase = true)) out.put(h)
        }
        return out
    }

    /** Files Sonarr could import from [folder] (GET /manualimport). Scanning a large folder can take a while. */
    @Throws(Exception::class)
    fun manualImportCandidates(folder: String?): JSONArray {
        val r = call("GET", "/manualimport?folder=" + enc(folder) + "&filterExistingFiles=true", null, 120000).trim()
        return if (r.isEmpty()) JSONArray() else JSONArray(r)
    }

    /** Imports the given candidates; [mode] is "move" or "copy". */
    @Throws(Exception::class)
    fun manualImport(files: JSONArray, mode: String) {
        val o = JSONObject()
        o.put("name", "ManualImport")
        o.put("files", files)
        o.put("importMode", mode)
        command(o.toString())
    }

    /**
     * Points every series stored under [oldRoot] to [newRoot] without moving files (the files were
     * already moved). Adds [newRoot] as a root folder and removes [oldRoot] when it was one.
     * Returns how many series were updated.
     */
    @Throws(Exception::class)
    fun repointRoot(oldRoot: String, newRoot: String): Int {
        val prefix = if (oldRoot.endsWith("/")) oldRoot else "$oldRoot/"
        val all = series()
        val ids = JSONArray()
        for (i in 0 until all.length()) {
            val s = all.optJSONObject(i)
            if (s != null && s.optString("path", "").startsWith(prefix)) ids.put(s.optInt("id"))
        }
        var haveNew = false
        var oldId = -1
        val roots = rootFolders()
        for (i in 0 until roots.length()) {
            val r = roots.optJSONObject(i) ?: continue
            val p = trimSlash(r.optString("path", ""))
            if (p == trimSlash(newRoot)) haveNew = true
            if (p == trimSlash(oldRoot)) oldId = r.optInt("id", -1)
        }
        if (!haveNew && (ids.length() > 0 || oldId >= 0)) addRootFolder(newRoot)
        if (ids.length() > 0) {
            val body = JSONObject()
            body.put("seriesIds", ids)
            body.put("rootFolderPath", newRoot)
            body.put("moveFiles", false)
            call("PUT", "/series/editor", body.toString(), 120000)
        }
        if (oldId >= 0) {
            try { deleteRootFolder(oldId) } catch (ignored: Throwable) { /* still referenced: harmless */ }
        }
        return ids.length()
    }

    /** Renames every episode file to the current naming format (the "Organize" action). Returns how many series were queued. */
    @Throws(Exception::class)
    fun renameAllSeries(): Int {
        val all = series()
        val ids = JSONArray()
        for (i in 0 until all.length()) {
            val s = all.optJSONObject(i) ?: continue
            val st = s.optJSONObject("statistics")
            if (st != null && st.optInt("episodeFileCount", 0) > 0) ids.put(s.optInt("id"))
        }
        if (ids.length() > 0) {
            val o = JSONObject()
            o.put("name", "RenameSeries")
            o.put("seriesIds", ids)
            command(o.toString())
        }
        return ids.length()
    }

    @Throws(Exception::class)
    fun qualityProfiles(): JSONArray = arr("/qualityprofile")

    // ---- preset support: quality profiles, quality definitions and custom formats


    @Throws(Exception::class)
    fun qualityProfileSchema(): JSONObject = obj("/qualityprofile/schema")

    @Throws(Exception::class)
    fun addQualityProfile(profile: JSONObject): JSONObject = objectOf(call("POST", "/qualityprofile", profile.toString(), 30000))

    @Throws(Exception::class)
    fun updateQualityProfile(profile: JSONObject) {
        call("PUT", "/qualityprofile/" + profile.getInt("id"), profile.toString(), 30000)
    }

    @Throws(Exception::class)
    fun qualityDefinitions(): JSONArray = arr("/qualitydefinition")

    @Throws(Exception::class)
    fun updateQualityDefinition(def: JSONObject) {
        call("PUT", "/qualitydefinition/" + def.getInt("id"), def.toString(), 30000)
    }

    /** Custom formats exist in Radarr 4+ and Sonarr 4+; older versions answer 404. */
    @Throws(Exception::class)
    fun customFormats(): JSONArray = arr("/customformat")

    @Throws(Exception::class)
    fun addCustomFormat(format: JSONObject): JSONObject = objectOf(call("POST", "/customformat", format.toString(), 30000))

    @Throws(Exception::class)
    fun updateCustomFormat(format: JSONObject) {
        call("PUT", "/customformat/" + format.getInt("id"), format.toString(), 30000)
    }

    @Throws(Exception::class)
    fun indexers(): JSONArray = arr("/indexer")

    @Throws(Exception::class)
    fun downloadClients(): JSONArray = arr("/downloadclient")

    @Throws(Exception::class)
    fun tags(): JSONArray = arr("/tag")

    /** kind: indexer | downloadclient */
    @Throws(Exception::class)
    fun testAll(kind: String): String = call("POST", "/$kind/testall", null, 120000)

    companion object {
        private const val HOST = "http://127.0.0.1:8989"
        private const val BASE = "$HOST/api/v3"
        private const val MAX_BODY_BYTES = 48 * 1024 * 1024
        private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
        private const val KEY_TTL_MS = 60_000L

        const val NOT_RUNNING = "The series service is off. Start it, then try again."
        const val NO_KEY = "Sonarr API key not found. Start Sonarr once so it creates its config."

        @Volatile
        private var cachedKey: String? = null

        @Volatile
        private var cachedKeyAt = 0L

        @JvmStatic
        fun isNotRunning(t: Throwable?): Boolean = t is ApiException && t.kind == ApiException.NOT_RUNNING

        @JvmStatic
        fun isNoKey(t: Throwable?): Boolean = t is ApiException && t.kind == ApiException.NO_KEY

        @JvmStatic
        fun isAuthError(t: Throwable?): Boolean = t is ApiException && t.kind == ApiException.AUTH

        /** Returns a client, or throws a readable error when Sonarr has no API key yet. */
        @JvmStatic
        @Throws(Exception::class)
        fun get(ctx: Context): SonarrApi {
            var k = cachedKey
            if (k == null || System.currentTimeMillis() - cachedKeyAt > KEY_TTL_MS) {
                k = MediaServiceManager.getInstance(ctx.applicationContext)?.getServiceApiKey("sonarr")
                if (k == null || k.trim().isEmpty()) {
                    cachedKey = null
                    throw ApiException(ApiException.NO_KEY, 0, NO_KEY)
                }
                k = k.trim()
                cachedKey = k
                cachedKeyAt = System.currentTimeMillis()
            }
            return SonarrApi(k)
        }

        @JvmStatic
        fun enc(s: String?): String = try {
            URLEncoder.encode(s, "UTF-8")
        } catch (e: Exception) {
            s ?: ""
        }

        /** ISO-8601 UTC instant (what Sonarr's own UI sends for calendar ranges). */
        @JvmStatic
        fun isoUtc(epochMs: Long): String {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            return f.format(Date(epochMs))
        }

        private fun trimSlash(p: String): String = if (p.endsWith("/") && p.length > 1) p.substring(0, p.length - 1) else p

        /** Builds a readable message from Sonarr's error body (validation array or {message, description}). */
        private fun errorMessage(code: Int, detail: String?): String {
            val base = "Sonarr returned HTTP $code"
            val d = detail?.trim() ?: ""
            try {
                if (d.startsWith("[")) {
                    val a = JSONArray(d)
                    val msgs = ArrayList<String>()
                    var i = 0
                    while (i < a.length() && msgs.size < 3) {
                        val o = a.optJSONObject(i)
                        i++
                        if (o == null) continue
                        val m = o.optString("errorMessage", "").trim()
                        if (m.isNotEmpty() && !msgs.contains(m)) msgs.add(m)
                    }
                    if (msgs.isNotEmpty()) return msgs.joinToString("\n")
                } else if (d.startsWith("{")) {
                    val o = JSONObject(d)
                    var m = o.optString("message", "").trim()
                    if (m.isEmpty()) m = o.optString("errorMessage", "").trim()
                    if (m.isEmpty()) m = o.optString("title", "").trim()
                    val desc = o.optString("description", "").trim()
                    if (m.isNotEmpty() && desc.isNotEmpty() && desc != m && desc.length < 300) m = "$m ($desc)"
                    if (m.isNotEmpty()) return m
                }
            } catch (ignored: Throwable) {
                // fall through to the generic message
            }
            if (code == 404) return "$base: not found."
            if (code >= 500) return "$base: internal error. Check Sonarr's logs."
            return "$base."
        }

        @Throws(Exception::class)
        private fun readAll(stream: InputStream?, max: Int): String {
            if (stream == null) return ""
            try {
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    bos.write(buf, 0, n)
                    if (bos.size() > max) throw ApiException(ApiException.OTHER, 0, "Sonarr response is too large.")
                }
                return String(bos.toByteArray(), Charsets.UTF_8)
            } finally {
                try { stream.close() } catch (ignored: Exception) {}
            }
        }
    }
}
