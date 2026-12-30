package com.medram.aurelserver.services

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Thin client for the local Prowlarr v1 REST API (http://127.0.0.1:9696/api/v1) used by the Prowlarr tab.
 * Every method blocks: call it from a background thread. Failures are thrown as [ApiException].
 */
class ProwlarrApi private constructor(private val key: String) {

    /** Error of one Prowlarr call. [status] is the HTTP status, 0 when Prowlarr could not be reached. */
    class ApiException(
        message: String,
        @JvmField val status: Int,
        @JvmField val offline: Boolean,
        /** Raw error body (validation failures), for callers that want to offer "save anyway". */
        @JvmField val body: String?
    ) : Exception(message)

    private class Raw(val code: Int, val body: String)

    // ------------------------------------------------------------------ transport

    @Throws(ApiException::class)
    private fun exchange(method: String, path: String, body: String?, timeoutMs: Int): Raw {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(BASE + path).openConnection() as HttpURLConnection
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
                throw ApiException("Prowlarr is not running", 0, true, null)
            }
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            return Raw(code, readAll(if (code >= 400) conn.errorStream else conn.inputStream))
        } catch (e: ApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ApiException("Prowlarr did not answer in time. Try again.", 0, false, null)
        } catch (e: ConnectException) {
            throw ApiException("Prowlarr is not running", 0, true, null)
        } catch (e: Exception) {
            throw ApiException("Connection to Prowlarr failed: " + e.javaClass.simpleName, 0, false, null)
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
    private fun arr(path: String, timeoutMs: Int = 30000): JSONArray {
        val r = call("GET", path, null, timeoutMs).trim()
        return if (r.isEmpty()) JSONArray() else JSONArray(r)
    }

    @Throws(Exception::class)
    private fun obj(path: String): JSONObject {
        val r = call("GET", path, null, 30000).trim()
        return if (r.isEmpty()) JSONObject() else JSONObject(r)
    }

    // ------------------------------------------------------------------ indexers

    @Throws(Exception::class)
    fun indexers(): JSONArray = arr("/indexer")

    @Throws(Exception::class)
    fun indexer(id: Int): JSONObject = obj("/indexer/$id")

    /** All indexer definitions that can be added (each carries its configurable "fields"). Large answer. */
    @Throws(Exception::class)
    fun indexerSchema(): JSONArray = arr("/indexer/schema", 90000)

    /**
     * POST /indexer. Without forceSave Prowlarr tests the indexer first and answers 400 with the validation
     * failures when the test fails; with forceSave it saves anyway (like "Save anyway" in the web UI).
     */
    @Throws(Exception::class)
    fun addIndexer(indexer: JSONObject, forceSave: Boolean) {
        call("POST", "/indexer" + (if (forceSave) "?forceSave=true" else ""), indexer.toString(), 90000)
    }

    @Throws(Exception::class)
    fun updateIndexer(indexer: JSONObject, forceSave: Boolean) {
        call("PUT", "/indexer/" + indexer.getInt("id") + (if (forceSave) "?forceSave=true" else ""), indexer.toString(), 90000)
    }

    @Throws(Exception::class)
    fun deleteIndexer(id: Int) { call("DELETE", "/indexer/$id", null, 30000) }

    @Throws(Exception::class)
    fun testIndexer(indexer: JSONObject) { call("POST", "/indexer/test", indexer.toString(), 90000) }

    /**
     * POST /indexer/testall. Answers 200, or 400 when any indexer failed; both carry
     * [{id, isValid, validationFailures[]}], which is returned either way.
     */
    @Throws(Exception::class)
    fun testAllIndexers(): JSONArray {
        val r = exchange("POST", "/indexer/testall", null, 240000)
        val b = r.body.trim()
        if (b.startsWith("[")) return JSONArray(b)
        if (r.code >= 400) throw httpError(r.code, r.body)
        return JSONArray()
    }

    @Throws(Exception::class)
    fun indexerCategories(): JSONArray = arr("/indexer/categories")

    @Throws(Exception::class)
    fun appProfiles(): JSONArray = arr("/appprofile")

    /** {indexers: [{indexerId, indexerName, averageResponseTime, numberOfQueries, numberOfGrabs, ...}], userAgents, hosts}. */
    @Throws(Exception::class)
    fun indexerStats(): JSONObject = obj("/indexerstats")

    /** [{indexerId, disabledTill, mostRecentFailure, initialFailure}] for indexers in failure back-off. */
    @Throws(Exception::class)
    fun indexerStatus(): JSONArray = arr("/indexerstatus")

    // ------------------------------------------------------------------ search

    /**
     * GET /search. type: search, tvsearch, movie, music, book. indexerIds / categories may be null or empty:
     * no indexerIds means every enabled indexer.
     */
    @Throws(Exception::class)
    fun search(query: String?, type: String?, indexerIds: IntArray?, categories: IntArray?): JSONArray {
        val sb = StringBuilder("/search?query=").append(enc(query))
        sb.append("&type=").append(enc(if (type.isNullOrEmpty()) "search" else type))
        sb.append("&limit=100&offset=0")
        indexerIds?.forEach { sb.append("&indexerIds=").append(it) }
        categories?.forEach { sb.append("&categories=").append(it) }
        return arr(sb.toString(), 150000)
    }

    /** POST /search with the release {guid, indexerId}: Prowlarr sends it to its own download client. */
    @Throws(Exception::class)
    fun grab(release: JSONObject) {
        val b = JSONObject()
        b.put("guid", release.optString("guid"))
        b.put("indexerId", release.optInt("indexerId"))
        call("POST", "/search", b.toString(), 45000)
    }

    // ------------------------------------------------------------------ applications / clients / tags

    @Throws(Exception::class)
    fun applications(): JSONArray = arr("/applications")

    @Throws(Exception::class)
    fun testApplication(app: JSONObject) { call("POST", "/applications/test", app.toString(), 60000) }

    @Throws(Exception::class)
    fun deleteApplication(id: Int) { call("DELETE", "/applications/$id", null, 30000) }

    @Throws(Exception::class)
    fun downloadClients(): JSONArray = arr("/downloadclient")

    @Throws(Exception::class)
    fun tags(): JSONArray = arr("/tag")

    @Throws(Exception::class)
    fun createTag(label: String): JSONObject {
        val r = call("POST", "/tag", JSONObject().put("label", label).toString(), 30000).trim()
        return if (r.isEmpty()) JSONObject() else JSONObject(r)
    }

    // ------------------------------------------------------------------ history

    /** Paging object {page, pageSize, totalRecords, records: [{indexerId, date, successful, eventType, data{}}]}. */
    @Throws(Exception::class)
    fun history(page: Int, pageSize: Int): JSONObject =
        obj("/history?page=$page&pageSize=$pageSize&sortKey=date&sortDirection=descending")

    // ------------------------------------------------------------------ system / commands

    @Throws(Exception::class)
    fun status(): JSONObject = obj("/system/status")

    @Throws(Exception::class)
    fun health(): JSONArray = arr("/health")

    @Throws(Exception::class)
    fun tasks(): JSONArray = arr("/system/task")

    @Throws(Exception::class)
    fun command(body: JSONObject) { call("POST", "/command", body.toString(), 20000) }

    /** Queues a command such as ApplicationIndexerSync, CheckHealth, Backup or Housekeeping. */
    @Throws(Exception::class)
    fun simpleCommand(name: String) { command(JSONObject().put("name", name)) }

    companion object {
        val PORT: Int get() = Ports.prowlarr
        private val HOST get() = "http://127.0.0.1:$PORT"
        private val BASE get() = "$HOST/api/v1"

        @JvmStatic
        fun isOffline(t: Throwable?): Boolean = t is ApiException && t.offline

        /** True for an HTTP 400 validation answer (the indexer / app test failed). */
        @JvmStatic
        fun isValidationError(t: Throwable?): Boolean = t is ApiException && t.status == 400

        /** Returns a client, or throws: offline when Prowlarr is not listening, otherwise "no API key yet". */
        @JvmStatic
        @Throws(ApiException::class)
        fun get(ctx: Context): ProwlarrApi {
            var k: String? = null
            try {
                k = MediaServiceManager.getInstance(ctx.applicationContext)?.getServiceApiKey("prowlarr")
            } catch (ignored: Throwable) {
                // treated as "no key" below
            }
            if (k.isNullOrEmpty()) {
                if (!isPortOpen()) throw ApiException("Prowlarr is not running", 0, true, null)
                throw ApiException("Prowlarr API key not found yet. Wait for the first start to finish, then retry.", 0, false, null)
            }
            return ProwlarrApi(k)
        }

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

        private fun readAll(stream: InputStream?): String =
            stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""

        private fun httpError(code: Int, body: String?): ApiException {
            val detail = RadarrApi.readableError(body)
            val msg = when {
                code == 401 || code == 403 -> "Prowlarr refused the API key (HTTP $code)"
                detail.isEmpty() -> "Prowlarr returned HTTP $code"
                else -> "Prowlarr returned HTTP $code: $detail"
            }
            return ApiException(msg, code, false, body)
        }
    }
}
