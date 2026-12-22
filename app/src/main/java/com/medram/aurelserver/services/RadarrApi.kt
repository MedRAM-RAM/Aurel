package com.medram.aurelserver.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Thin client for the local Radarr REST API (http://127.0.0.1:7878/api/v3, Radarr v3 - v6) used by the Radarr tab.
 * Every method blocks: call it from a background thread.
 *
 * All failures are thrown as [ApiException], which tells "Radarr is not running" (no connection)
 * apart from HTTP errors and carries the server's own validation message when there is one.
 */
class RadarrApi internal constructor(private val key: String, private val base: String = BASE) {

    /** Error of one Radarr call. [status] is the HTTP status, 0 when Radarr could not be reached. */
    class ApiException(message: String, @JvmField val status: Int, @JvmField val offline: Boolean) : Exception(message)

    private class Raw(val code: Int, val body: String)

    // ------------------------------------------------------------------ transport

    @Throws(ApiException::class)
    private fun exchange(method: String, path: String, body: String?, timeoutMs: Int): Raw {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(base + path).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = timeoutMs
            conn.requestMethod = method
            conn.setRequestProperty("X-Api-Key", key)
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
            }
            try {
                conn.connect()
            } catch (e: Exception) {
                throw ApiException("Radarr is not running", 0, true)
            }
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream: InputStream? = if (code >= 400) conn.errorStream else conn.inputStream
            return Raw(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "")
        } catch (e: ApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ApiException("Radarr did not answer in time. Try again.", 0, false)
        } catch (e: ConnectException) {
            throw ApiException("Radarr is not running", 0, true)
        } catch (e: Exception) {
            throw ApiException("Connection to Radarr failed: " + e.javaClass.simpleName, 0, false)
        } finally {
            conn?.disconnect()
        }
    }

    @Throws(ApiException::class)
    private fun call(method: String, path: String, body: String?, timeoutMs: Int): String {
        val r = exchange(method, path, body, timeoutMs)
        if (r.code >= 400) throw httpError(r.code, r.body)
        return r.body
    }

    @Throws(Exception::class)
    private fun arr(path: String, timeoutMs: Int = 30000): JSONArray = parseArray(call("GET", path, null, timeoutMs))

    @Throws(Exception::class)
    private fun obj(path: String): JSONObject = objectOf(call("GET", path, null, 30000))

    private fun parseArray(raw: String): JSONArray = raw.trim().let { if (it.isEmpty()) JSONArray() else JSONArray(it) }

    private fun objectOf(raw: String): JSONObject = raw.trim().let { if (it.isEmpty()) JSONObject() else JSONObject(it) }

    /** Object answer, or an empty one when the answer is not a JSON object. */
    private fun objectOrEmpty(raw: String): JSONObject = raw.trim().let { if (it.startsWith("{")) JSONObject(it) else JSONObject() }

    // ------------------------------------------------------------------ images

    /**
     * Downloads and decodes a poster, sub-sampled to roughly [reqWidthPx]. Accepts Radarr's local
     * MediaCover path (served resized as poster-250 / poster-500) or a remote TMDb URL. Returns null on failure.
     */
    fun loadPoster(url: String?, reqWidthPx: Int): Bitmap? {
        if (url.isNullOrEmpty()) return null
        if (!url.startsWith("http")) {
            val path = if (url.startsWith("/")) url else "/$url"
            val sized = path.replace("/poster.jpg", if (reqWidthPx <= 260) "/poster-250.jpg" else "/poster-500.jpg")
            var b = fetchBitmap(HOST + sized, reqWidthPx, true)
            if (b == null && sized != path) b = fetchBitmap(HOST + path, reqWidthPx, true)
            return b
        }
        var remote = url
        if (remote.contains("image.tmdb.org/t/p/original/")) {
            remote = remote.replace("/t/p/original/", if (reqWidthPx <= 200) "/t/p/w185/" else "/t/p/w342/")
        }
        return fetchBitmap(remote, reqWidthPx, false)
    }

    private fun fetchBitmap(full: String, reqWidthPx: Int, withKey: Boolean): Bitmap? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(full).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 15000
            if (withKey) conn.setRequestProperty("X-Api-Key", key)
            if (conn.responseCode >= 400) return null
            val bos = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    if (bos.size() > MAX_IMAGE_BYTES) return null
                }
            }
            return decodeSampled(bos.toByteArray(), reqWidthPx)
        } catch (t: Throwable) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    // ------------------------------------------------------------------ movies

    @Throws(Exception::class)
    fun movies(): JSONArray = arr("/movie", 60000)

    @Throws(Exception::class)
    fun movie(id: Int): JSONObject = obj("/movie/$id")

    /** GET /movie/lookup?term= (TMDb search through Radarr). */
    @Throws(Exception::class)
    fun lookup(term: String?): JSONArray = arr("/movie/lookup?term=" + enc(term), 45000)

    /** PUT /movie/{id}?moveFiles=false with the full movie resource. Returns the updated movie. */
    @Throws(Exception::class)
    fun putMovie(movie: JSONObject): JSONObject {
        val copy = JSONObject(movie.toString())
        copy.remove("movieFile")
        val r = call("PUT", "/movie/" + copy.getInt("id") + "?moveFiles=false", copy.toString(), 30000).trim()
        return if (r.startsWith("{")) JSONObject(r) else copy
    }

    /** DELETE /movie/{id}?deleteFiles=&addImportExclusion= (Radarr's name; Sonarr's addImportListExclusion is ignored by Radarr). */
    @Throws(Exception::class)
    fun deleteMovie(id: Int, deleteFiles: Boolean, addImportExclusion: Boolean) {
        call("DELETE", "/movie/$id?deleteFiles=$deleteFiles&addImportExclusion=$addImportExclusion", null, 60000)
    }

    /**
     * POST /movie from a lookup result. The body keeps the lookup fields (tmdbId, title, year, titleSlug, images)
     * and sets rootFolderPath, qualityProfileId, monitored, minimumAvailability (announced / inCinemas / released)
     * and addOptions {searchForMovie, monitor}. Returns the created movie.
     */
    @Throws(Exception::class)
    fun addMovie(
        lookup: JSONObject, rootFolder: String?, qualityProfileId: Int, monitored: Boolean,
        minimumAvailability: String?, searchForMovie: Boolean
    ): JSONObject {
        val body = JSONObject(lookup.toString())
        body.remove("id")
        body.remove("path")
        body.remove("movieFile")
        if (body.optInt("tmdbId", 0) <= 0) throw ApiException("This result has no TMDb id and cannot be added.", 0, false)
        if (body.optString("title", "").isEmpty()) body.put("title", lookup.optString("originalTitle", "Movie"))
        body.put("rootFolderPath", rootFolder)
        body.put("qualityProfileId", qualityProfileId)
        body.put("monitored", monitored)
        body.put("minimumAvailability", minimumAvailability)
        if (body.optJSONArray("tags") == null) body.put("tags", JSONArray())
        val opts = JSONObject()
        opts.put("searchForMovie", searchForMovie)
        opts.put("monitor", if (monitored) "movieOnly" else "none")
        body.put("addOptions", opts)
        return objectOrEmpty(call("POST", "/movie", body.toString(), 60000))
    }

    @Throws(Exception::class)
    fun deleteMovieFile(movieFileId: Int) {
        call("DELETE", "/moviefile/$movieFileId", null, 30000)
    }

    // ------------------------------------------------------------------ commands

    @Throws(Exception::class)
    fun command(body: JSONObject) {
        call("POST", "/command", body.toString(), 20000)
    }

    private fun ids(id: Int): JSONArray = JSONArray().put(id)

    @Throws(Exception::class)
    fun searchMovie(movieId: Int) = command(JSONObject().put("name", "MoviesSearch").put("movieIds", ids(movieId)))

    @Throws(Exception::class)
    fun refreshMovie(movieId: Int) = command(JSONObject().put("name", "RefreshMovie").put("movieIds", ids(movieId)))

    @Throws(Exception::class)
    fun rescanMovie(movieId: Int) = command(JSONObject().put("name", "RescanMovie").put("movieId", movieId))

    @Throws(Exception::class)
    fun searchMissing() = command(JSONObject().put("name", "MissingMoviesSearch").put("monitored", true))

    @Throws(Exception::class)
    fun searchCutoffUnmet() = command(JSONObject().put("name", "CutoffUnmetMoviesSearch").put("monitored", true))

    /** Name-only commands: RssSync, RefreshMonitoredDownloads, Backup, RefreshMovie (all), RescanMovie (all). */
    @Throws(Exception::class)
    fun simpleCommand(name: String) = command(JSONObject().put("name", name))

    // ------------------------------------------------------------------ releases (interactive search)

    /** GET /release?movieId= : searches every indexer, can take a minute or more. */
    @Throws(Exception::class)
    fun releasesForMovie(movieId: Int): JSONArray = arr("/release?movieId=$movieId", 150000)

    /** POST /release with {guid, indexerId}; Radarr looks the release up in its search cache by both. */
    @Throws(Exception::class)
    fun grabRelease(release: JSONObject) {
        val b = JSONObject()
        b.put("guid", release.optString("guid"))
        b.put("indexerId", release.optInt("indexerId"))
        call("POST", "/release", b.toString(), 45000)
    }

    /** POST /release/push: a Prowlarr result; Radarr grabs it when it accepts it, otherwise the reason is thrown. */
    @Throws(Exception::class)
    fun pushRelease(release: JSONObject) {
        ReleasePush.refusal(call("POST", "/release/push", ReleasePush.body(release), 60000))?.let { throw Exception(it) }
    }

    // ------------------------------------------------------------------ queue / history / calendar / wanted

    /** Paging object {page, pageSize, totalRecords, records[]}; records carry "movie" (includeMovie=true). */
    @Throws(Exception::class)
    fun queue(page: Int, pageSize: Int): JSONObject =
        obj("/queue?page=$page&pageSize=$pageSize&includeMovie=true&includeUnknownMovieItems=true")

    @Throws(Exception::class)
    fun removeQueueItem(id: Int, removeFromClient: Boolean, blocklist: Boolean) {
        call("DELETE", "/queue/$id?removeFromClient=$removeFromClient&blocklist=$blocklist&skipRedownload=false", null, 30000)
    }

    @Throws(Exception::class)
    fun history(page: Int, pageSize: Int): JSONObject =
        obj("/history?page=$page&pageSize=$pageSize&sortKey=date&sortDirection=descending&includeMovie=true")

    /** start / end as yyyy-MM-dd. */
    @Throws(Exception::class)
    fun calendar(startDate: String?, endDate: String?): JSONArray =
        arr("/calendar?start=" + enc(startDate) + "&end=" + enc(endDate) + "&unmonitored=false")

    @Throws(Exception::class)
    private fun wanted(kind: String, page: Int, pageSize: Int): JSONObject {
        val base = "/wanted/$kind?page=$page&pageSize=$pageSize&monitored=true"
        val known = workingSortKey
        if (known != null) return obj(base + sortQuery(known))
        var last: ApiException? = null
        for (k in SORT_KEYS) {
            try {
                val o = obj(base + sortQuery(k))
                workingSortKey = k
                return o
            } catch (e: ApiException) {
                // Retry only for "bad request / server error" answers; offline, auth and 404 are final.
                if (e.offline || e.status == 0 || e.status == 401 || e.status == 403 || e.status == 404) throw e
                last = e
            }
        }
        throw last ?: ApiException("Radarr wanted list failed", 0, false)
    }

    @Throws(Exception::class)
    fun wantedMissing(page: Int, pageSize: Int): JSONObject = wanted("missing", page, pageSize)

    @Throws(Exception::class)
    fun wantedCutoff(page: Int, pageSize: Int): JSONObject = wanted("cutoff", page, pageSize)

    /**
     * Fallback for Radarr builds without /wanted: builds the same paging object from /movie.
     * Missing = monitored, available, no file. Cutoff unmet = monitored with a file whose qualityCutoffNotMet is true.
     */
    @Throws(Exception::class)
    fun wantedFromLibrary(cutoff: Boolean, page: Int, pageSize: Int): JSONObject {
        val all = movies()
        val hits = ArrayList<JSONObject>()
        for (i in 0 until all.length()) {
            val m = all.optJSONObject(i)
            if (m == null || !m.optBoolean("monitored")) continue
            if (cutoff) {
                val f = m.optJSONObject("movieFile")
                if (m.optBoolean("hasFile") && f != null && f.optBoolean("qualityCutoffNotMet")) hits.add(m)
            } else if (!m.optBoolean("hasFile") && m.optBoolean("isAvailable", true)) {
                hits.add(m)
            }
        }
        hits.sortWith { a, b ->
            a.optString("sortTitle", a.optString("title")).compareTo(b.optString("sortTitle", b.optString("title")), ignoreCase = true)
        }
        val recs = JSONArray()
        val from = maxOf(0, (page - 1) * pageSize)
        var i = from
        while (i < hits.size && i < from + pageSize) {
            recs.put(hits[i])
            i++
        }
        return JSONObject().put("page", page).put("pageSize", pageSize).put("totalRecords", hits.size).put("records", recs)
    }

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

    /** Files Radarr could import from [folder] (GET /manualimport). Scanning a large folder can take a while. */
    @Throws(Exception::class)
    fun manualImportCandidates(folder: String?): JSONArray =
        arr("/manualimport?folder=" + enc(folder) + "&filterExistingFiles=true", 120000)

    /** Imports the given candidates; [mode] is "move" or "copy". */
    @Throws(Exception::class)
    fun manualImport(files: JSONArray, mode: String) =
        command(JSONObject().put("name", "ManualImport").put("files", files).put("importMode", mode))

    /**
     * Points every movie stored under [oldRoot] to [newRoot] without moving files (the files were
     * already moved). Adds [newRoot] as a root folder and removes [oldRoot] when it was one.
     * Returns how many movies were updated.
     */
    @Throws(Exception::class)
    fun repointRoot(oldRoot: String, newRoot: String): Int {
        val prefix = if (oldRoot.endsWith("/")) oldRoot else "$oldRoot/"
        val all = movies()
        val ids = JSONArray()
        for (i in 0 until all.length()) {
            val m = all.optJSONObject(i)
            if (m != null && m.optString("path", "").startsWith(prefix)) ids.put(m.optInt("id"))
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
            val body = JSONObject().put("movieIds", ids).put("rootFolderPath", newRoot).put("moveFiles", false)
            call("PUT", "/movie/editor", body.toString(), 120000)
        }
        if (oldId >= 0) {
            try { deleteRootFolder(oldId) } catch (ignored: Throwable) { /* still referenced: harmless */ }
        }
        return ids.length()
    }

    /** Renames every movie file to the current naming format (the "Organize" action). Returns how many movies were queued. */
    @Throws(Exception::class)
    fun renameAllMovies(): Int {
        val all = movies()
        val ids = JSONArray()
        for (i in 0 until all.length()) {
            val m = all.optJSONObject(i)
            if (m != null && m.optBoolean("hasFile", false)) ids.put(m.optInt("id"))
        }
        if (ids.length() > 0) command(JSONObject().put("name", "RenameMovie").put("movieIds", ids))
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

    /**
     * POST /{kind}/testall (kind: indexer | downloadclient). Radarr answers 200, or 400 when at least one
     * provider failed; both carry [{id, isValid, validationFailures[]}], which is returned either way.
     */
    @Throws(Exception::class)
    fun testAll(kind: String): JSONArray {
        val r = exchange("POST", "/$kind/testall", null, 180000)
        val b = r.body.trim()
        if (b.startsWith("[")) return JSONArray(b)
        if (r.code >= 400) throw httpError(r.code, r.body)
        return JSONArray()
    }

    companion object {
        const val PORT = 7878
        private const val HOST = "http://127.0.0.1:$PORT"
        private const val BASE = "$HOST/api/v3"
        private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

        // Wanted sort keys are not documented and changed when Radarr moved metadata into MovieMetadata (v4+).
        // Try the current key first, then let the server use its default order; remember what worked.
        private val SORT_KEYS = arrayOf("movieMetadata.sortTitle", "")

        @Volatile
        private var workingSortKey: String? = null

        /** True when the error means Radarr is not running / not reachable. */
        @JvmStatic
        fun isOffline(t: Throwable?): Boolean = t is ApiException && t.offline

        /** HTTP status of the error, or 0. */
        @JvmStatic
        fun statusOf(t: Throwable?): Int = if (t is ApiException) t.status else 0

        /** Returns a client, or throws: offline when Radarr is not listening, otherwise "no API key yet". */
        @JvmStatic
        @Throws(ApiException::class)
        fun get(ctx: Context): RadarrApi {
            var k: String? = null
            try {
                k = MediaServiceManager.getInstance(ctx.applicationContext)?.getServiceApiKey("radarr")
            } catch (ignored: Throwable) {
                // treated as "no key" below
            }
            if (k.isNullOrEmpty()) {
                if (!isPortOpen()) throw ApiException("Radarr is not running", 0, true)
                throw ApiException("Radarr API key not found yet. Wait for the first start to finish, then retry.", 0, false)
            }
            return RadarrApi(k)
        }

        /** Quick TCP probe of 127.0.0.1:7878. */
        @JvmStatic
        fun isPortOpen(): Boolean {
            val s = Socket()
            return try {
                s.connect(InetSocketAddress("127.0.0.1", PORT), 700)
                true
            } catch (t: Throwable) {
                false
            } finally {
                try { s.close() } catch (ignored: Throwable) {}
            }
        }

        @JvmStatic
        fun enc(s: String?): String = try {
            URLEncoder.encode(s ?: "", "UTF-8")
        } catch (e: Exception) {
            s ?: ""
        }

        private fun sortQuery(k: String): String = if (k.isEmpty()) "" else "&sortKey=" + enc(k) + "&sortDirection=ascending"

        private fun trimSlash(p: String): String = if (p.endsWith("/") && p.length > 1) p.substring(0, p.length - 1) else p

        @JvmStatic
        fun httpError(code: Int, body: String?): ApiException {
            val detail = readableError(body)
            val msg = when {
                code == 401 || code == 403 -> "Radarr refused the API key (HTTP $code)"
                detail.isEmpty() -> "Radarr returned HTTP $code"
                else -> "Radarr returned HTTP $code: $detail"
            }
            return ApiException(msg, code, false)
        }

        /**
         * Turns an *arr error body into one short line: validation failure arrays
         * ([{propertyName, errorMessage}]), provider test results ([{isValid, validationFailures}]),
         * {message} objects and ASP.NET problem details ({title, errors}).
         */
        @JvmStatic
        fun readableError(body: String?): String {
            try {
                val t = body?.trim() ?: ""
                if (t.isEmpty()) return ""
                if (t.startsWith("[")) {
                    val parts = ArrayList<String>()
                    collectMessages(JSONArray(t), parts)
                    return join(parts, 3)
                }
                if (t.startsWith("{")) {
                    val o = JSONObject(t)
                    var m = o.optString("message", "")
                    if (m.isEmpty()) m = o.optString("errorMessage", "")
                    val parts = ArrayList<String>()
                    val errs = o.optJSONObject("errors")
                    if (errs != null) {
                        val it = errs.keys()
                        while (it.hasNext()) {
                            val a = errs.optJSONArray(it.next())
                            var i = 0
                            while (a != null && i < a.length()) {
                                parts.add(a.optString(i))
                                i++
                            }
                        }
                    }
                    if (m.isEmpty() && parts.isNotEmpty()) m = join(parts, 2)
                    if (m.isEmpty()) m = o.optString("title", "")
                    val desc = o.optString("description", "")
                    if (desc.isNotEmpty() && desc != m && desc.length < 160) m = if (m.isEmpty()) desc else "$m ($desc)"
                    return m
                }
                if (t.startsWith("<")) return ""
                return if (t.length > 160) t.substring(0, 160) else t
            } catch (e: Throwable) {
                return ""
            }
        }

        private fun collectMessages(a: JSONArray, out: MutableList<String>) {
            var i = 0
            while (i < a.length() && out.size < 6) {
                val o = a.optJSONObject(i)
                i++
                if (o == null) continue
                val nested = o.optJSONArray("validationFailures")
                if (nested != null) {
                    collectMessages(nested, out)
                    continue
                }
                var m = o.optString("errorMessage", "")
                if (m.isEmpty()) m = o.optString("message", "")
                if (m.isNotEmpty() && !out.contains(m)) out.add(m)
            }
        }

        private fun join(parts: List<String>, max: Int): String = parts.take(max).joinToString("; ")

        /** Decodes with inSampleSize so the result is at least [reqWidthPx] wide but not much more (RGB_565). */
        @JvmStatic
        fun decodeSampled(data: ByteArray?, reqWidthPx: Int): Bitmap? {
            if (data == null || data.isEmpty()) return null
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= maxOf(1, reqWidthPx)) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            o2.inPreferredConfig = Bitmap.Config.RGB_565
            return BitmapFactory.decodeByteArray(data, 0, data.size, o2)
        }

        /** Null-safe string field: JSON null and missing keys both become "". */
        @JvmStatic
        fun str(o: JSONObject?, k: String): String {
            if (o == null || o.isNull(k)) return ""
            return o.optString(k, "")
        }
    }
}
