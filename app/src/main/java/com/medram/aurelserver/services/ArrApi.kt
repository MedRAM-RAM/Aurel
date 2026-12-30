package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.UnifiedAccount
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Calls to the local Radarr / Sonarr / Prowlarr APIs that the auto-wire engine needs: API keys, root folders,
 * the Transmission download client, Prowlarr applications, and the FlareSolverr tag. All idempotent; failures are
 * logged (without keys) and reported as false / -1.
 */
object ArrApi {
    private const val TAG = "ArrApi"

    @JvmStatic
    fun prefix(port: Int): String = if (port == 8686 || port == Ports.prowlarr) "/api/v1" else "/api/v3"

    private fun local(port: Int) = "http://127.0.0.1:$port${prefix(port)}"

    private fun getOrNull(url: String): String? = try { ArrHttp.get(url) } catch (e: Exception) { null }

    private fun arrayOrNull(url: String): JSONArray? {
        val r = getOrNull(url)?.trim() ?: return null
        return if (r.startsWith("[")) JSONArray(r) else null
    }

    // -- Keys and checks ------------------------------------------------------------------------

    @JvmStatic
    fun readApiKey(configXml: File): String? {
        if (!configXml.exists()) return null
        try {
            for (raw in configXml.readLines(Charsets.UTF_8)) {
                val line = raw.trim()
                if (line.startsWith("<ApiKey>") && line.endsWith("</ApiKey>")) {
                    return line.replace("<ApiKey>", "").replace("</ApiKey>", "").trim()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "readApiKey error: $configXml", e)
        }
        return null
    }

    @JvmStatic
    fun serviceApiKey(serviceId: String?): String? {
        if (serviceId == null) return null
        val home = TermuxConstants.TERMUX_HOME_DIR
        return when (serviceId.lowercase(Locale.ROOT)) {
            "radarr" -> readApiKey(File(home, ".config/Radarr/config.xml"))
            "sonarr" -> readApiKey(File(home, ".config/Sonarr/config.xml"))
            "prowlarr" -> readApiKey(File(home, ".config/Prowlarr/config.xml"))
            else -> null
        }
    }

    @JvmStatic
    fun verifyApiKey(port: Int, apiKey: String?): Boolean {
        if (apiKey == null || apiKey.trim().isEmpty()) return false
        return try {
            // The key goes in the header only (never in a URL, where it ends up in logs).
            val url = URL("http://127.0.0.1:$port${prefix(port)}/system/status")
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 3000
                conn.readTimeout = 3000
                conn.requestMethod = "GET"
                conn.setRequestProperty("X-Api-Key", apiKey.trim())
                conn.responseCode == 200
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            false
        }
    }

    @JvmStatic
    fun verifyIndexersSynced(port: Int, apiKey: String): Boolean {
        val r = getOrNull("${local(port)}/indexer?apiKey=$apiKey")
        return r != null && r.trim().startsWith("[") && r.length > 5
    }

    @JvmStatic
    fun hasDownloadClient(port: Int, apiKey: String, name: String): Boolean =
        getOrNull("${local(port)}/downloadclient?apiKey=$apiKey")?.contains("\"$name\"") == true

    @JvmStatic
    fun hasProwlarrApp(apiKey: String, name: String): Boolean =
        getOrNull("http://127.0.0.1:${Ports.prowlarr}/api/v1/applications?apiKey=$apiKey")?.contains("\"$name\"") == true

    @JvmStatic
    fun hasRootFolder(port: Int, apiKey: String, path: String): Boolean =
        getOrNull("${local(port)}/rootfolder?apiKey=$apiKey")?.contains(path) == true

    // -- Radarr / Sonarr settings ---------------------------------------------------------------

    @JvmStatic
    fun configureMediaManagement(port: Int, apiKey: String, copyUsingHardlinks: Boolean): Boolean {
        return try {
            val base = local(port)
            val resp = ArrHttp.get("$base/config/mediamanagement?apiKey=$apiKey")
            if (!resp.trim().startsWith("{")) return false
            val json = JSONObject(resp)
            val id = json.optInt("id", 1)
            json.put("copyUsingHardlinks", copyUsingHardlinks)
            json.put("skipFreeSpaceCheckWhenImporting", true)
            json.put("minimumFreeSpaceWhenImporting", 100)
            json.put("deleteEmptyFolders", true)
            json.put("importExtraFiles", true)
            if (port == Ports.radarr) json.put("autoUnmonitorPreviouslyDownloadedMovies", true)
            else if (port == Ports.sonarr) json.put("autoUnmonitorPreviouslyDownloadedEpisodes", true)
            if (port != 8686) json.put("extraFileExtensions", "srt")
            ArrHttp.put("$base/config/mediamanagement/$id?apiKey=$apiKey", json.toString())
        } catch (e: Exception) {
            Log.w(TAG, "configureMediaManagement failed for port $port: ${e.message}")
            false
        }
    }

    private fun transmissionAuthFields(ctx: Context): String {
        if (!UnifiedAccount.isConfigured(ctx)) return ""
        return ",{\"name\":\"username\",\"value\":${JSONObject.quote(UnifiedAccount.getUsername(ctx))}}" +
            ",{\"name\":\"password\",\"value\":${JSONObject.quote(UnifiedAccount.getPassword(ctx))}}"
    }

    /**
     * The Transmission client of one Radarr / Sonarr. Each service has its OWN folder (Downloads/radarr,
     * Downloads/sonarr): they tell Transmission to save there and list only the torrents inside it. The same directory
     * on both (the old setup) made both claim every torrent. The category is sent EMPTY: Radarr / Sonarr reject a
     * client that has both ("Cannot use Category and Directory"), and leaving the field out gives the default
     * ("radarr" / "tv-sonarr"), which is rejected the same way.
     */
    internal fun transmissionClientJson(ctx: Context, forService: String): String {
        val isRadarr = "radarr".equals(forService, ignoreCase = true)
        val sm = MediaStorageManager.getInstance(ctx)
        val dir = (if (isRadarr) sm.radarrDownloadsDir else sm.sonarrDownloadsDir).absolutePath
        return transmissionClientJson(isRadarr, dir, transmissionAuthFields(ctx))
    }

    internal fun transmissionClientJson(isRadarr: Boolean, dir: String, authFields: String = ""): String {
        val categoryField = if (isRadarr) "movieCategory" else "tvCategory"
        val dirField = if (isRadarr) "movieDirectory" else "tvDirectory"
        return "{\"enable\":true,\"protocol\":\"torrent\",\"priority\":1," +
            "\"removeCompletedDownloads\":true,\"removeFailedDownloads\":true," +
            "\"name\":\"Transmission\",\"implementation\":\"Transmission\"," +
            "\"configContract\":\"TransmissionSettings\"," +
            "\"fields\":[" +
            "{\"name\":\"host\",\"value\":\"127.0.0.1\"}," +
            "{\"name\":\"port\",\"value\":${Ports.transmission}}," +
            "{\"name\":\"urlBase\",\"value\":\"/transmission/\"}," +
            "{\"name\":\"$categoryField\",\"value\":\"\"}," +
            "{\"name\":\"$dirField\",\"value\":${JSONObject.quote(dir)}}," +
            "{\"name\":\"useSsl\",\"value\":false}" + authFields + "]," +
            "\"tags\":[]}"
    }

    /** True when an existing client must be rewritten: wrong folder, or a category (which Radarr / Sonarr reject). */
    internal fun transmissionNeedsUpdate(client: JSONObject, isRadarr: Boolean, ownDir: String): Boolean {
        val dirField = if (isRadarr) "movieDirectory" else "tvDirectory"
        val catField = if (isRadarr) "movieCategory" else "tvCategory"
        var dir = ""
        var cat = ""
        val fields = client.optJSONArray("fields") ?: return true
        for (j in 0 until fields.length()) {
            val f = fields.optJSONObject(j) ?: continue
            when (f.optString("name")) {
                dirField -> dir = f.optString("value", "").trim().trimEnd('/')
                catField -> cat = f.optString("value", "").trim()
            }
        }
        return cat.isNotEmpty() || !dir.equals(ownDir.trimEnd('/'), ignoreCase = true) || !client.optBoolean("enable", true)
    }

    @JvmStatic
    fun useTransmission(ctx: Context, port: Int, apiKey: String, forService: String, log: StringBuilder?): Boolean =
        ensureTransmissionClient(ctx, port, apiKey, forService, log)

    /**
     * Indexers in Radarr / Sonarr can name a download client by id. When the Transmission client is re-created it
     * gets a new id and those indexers point to a client that no longer exists; Prowlarr then cannot update them
     * ("DownloadClientId: Download Client does not exist", HTTP 400 on every indexer sync). Clear such references
     * (0 = any client).
     */
    @JvmStatic
    fun repairIndexerDownloadClients(port: Int, apiKey: String, log: StringBuilder?) {
        try {
            val base = local(port)
            val clients = arrayOrNull("$base/downloadclient?apiKey=$apiKey") ?: return
            val indexers = arrayOrNull("$base/indexer?apiKey=$apiKey") ?: return
            val ids = HashSet<Int>()
            for (i in 0 until clients.length()) {
                val c = clients.getJSONObject(i)
                if (c.optString("name") in listOf("Transmission", "qBittorrent") && !c.optBoolean("enable")) continue
                ids.add(c.optInt("id"))
            }
            var fixed = 0
            for (i in 0 until indexers.length()) {
                val o = indexers.getJSONObject(i)
                val ref = o.optInt("downloadClientId", 0)
                if (ref <= 0 || ids.contains(ref)) continue
                o.put("downloadClientId", 0)
                if (ArrHttp.put("$base/indexer/${o.optInt("id")}?forceSave=true&apiKey=$apiKey", o.toString())) fixed++
            }
            if (fixed > 0 && log != null) {
                log.append("[OK] ").append(if (port == Ports.radarr) "Radarr" else "Sonarr").append(": ").append(fixed)
                    .append(" indexer(s) pointed to a removed download client, fixed\n")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "repairIndexerDownloadClients($port): ${t.message}")
        }
    }

    internal fun qbitClient(service: String, user: String, password: String): JSONObject {
        val fields = JSONArray()
        fun field(name: String, value: Any) {
            fields.put(JSONObject().put("name", name).put("value", value))
        }
        field("host", "127.0.0.1")
        field("port", Ports.qbittorrent)
        field("useSsl", false)
        field("username", user)
        field("password", password)
        field(if (service == "radarr") "movieCategory" else "tvCategory", service)
        return JSONObject().put("name", "qBittorrent").put("implementation", "QBittorrent")
            .put("configContract", "QBittorrentSettings").put("protocol", "torrent")
            .put("enable", false).put("priority", 1).put("tags", JSONArray()).put("fields", fields)
            .put("removeCompletedDownloads", true).put("removeFailedDownloads", true)
    }

    internal fun clientUpdates(current: JSONArray, clients: List<JSONObject>, selected: String): List<JSONObject> {
        require(clients.count { it.getString("name") == selected } == 1)
        return clients.sortedBy { it.getString("name") == selected }.map { body ->
            val name = body.getString("name")
            body.put("enable", name == selected)
            for (i in 0 until current.length()) {
                val existing = current.getJSONObject(i)
                if (!name.equals(existing.optString("name"), true)) continue
                require(existing.optString("implementation").equals(body.getString("implementation"), true)) {
                    "A different download client is already named $name"
                }
                body.put("id", existing.getInt("id"))
                existing.optJSONArray("tags")?.let { body.put("tags", it) }
                break
            }
            body
        }
    }

    /** Keep both client IDs stable. Save the inactive client first, even when its daemon is offline. */
    @JvmStatic @Synchronized
    fun ensureTransmissionClient(ctx: Context, port: Int, apiKey: String, forService: String, log: StringBuilder?): Boolean {
        return try {
            val base = local(port) + "/downloadclient"
            val current = arrayOrNull("$base?apiKey=$apiKey") ?: return false
            val selected = QBit.name(ctx)
            val online = MediaServiceManager.getInstance(ctx).isPortOccupied(QBit.port(ctx))
            val clients = listOf(JSONObject(transmissionClientJson(ctx, forService)),
                qbitClient(forService.lowercase(Locale.ROOT), QBit.user(ctx), QBit.password(ctx)))
            for (body in clientUpdates(current, clients, selected)) {
                val name = body.getString("name")
                if (!online && body.getBoolean("enable")) {
                    if (body.has("id")) continue
                    body.put("enable", false)
                }
                val path = if (body.has("id")) "/${body.getInt("id")}" else ""
                val error = ArrHttp.submit(if (path.isEmpty()) "POST" else "PUT",
                    "$base$path?forceSave=true&apiKey=$apiKey", body.toString())
                if (error != null) {
                    log?.append("[FAIL] $forService: $name: $error\n")
                    return false
                }
            }
            if (QBit.name(ctx) == selected) {
                ctx.getSharedPreferences("fishbowl", 0).edit().putBoolean("switch_$forService", !online).apply()
            }
            val status = if (online) "active" else "waiting for"
            log?.append("[OK] $forService: Transmission + qBittorrent, $status: $selected\n")
            true
        } catch (e: Exception) {
            log?.append("[FAIL] $forService: ${e.message}\n")
            false
        }
    }

    @JvmStatic
    fun cleanupRadarrCorruptIndexers(radarrKey: String?) {
        if (radarrKey == null) return
        try {
            val arr = arrayOrNull("http://127.0.0.1:${Ports.radarr}/api/v3/indexer?apiKey=$radarrKey") ?: return
            for (i in 0 until arr.length()) {
                val idx = arr.optJSONObject(i) ?: continue
                val id = idx.optInt("id", -1)
                if (idx.optString("name", "").contains("The Pirate Bay") && idx.toString().contains("/${Ports.prowlarr}/1/")) {
                    ArrHttp.delete("http://127.0.0.1:${Ports.radarr}/api/v3/indexer/$id?apiKey=$radarrKey")
                    Log.i(TAG, "[AutoWire] Cleaned up mis-mapped Radarr indexer id $id")
                }
            }
        } catch (ignored: Throwable) {}
    }

    // -- Prowlarr -------------------------------------------------------------------------------

    @JvmStatic
    fun prowlarrAppJson(name: String, baseUrl: String, apiKey: String, configContract: String): String {
        val syncCategories = if ("RadarrSettings" == configContract) "[2000,2010,2020,2030,2040,2045,2050,2060,2070,2080,8000]"
        else "[5000,5010,5020,5030,5040,5045,5050,5060,5070,5080,8000]"
        return "{\"syncLevel\":\"fullSync\",\"animeSyncLevel\":\"fullSync\"," +
            "\"name\":\"$name\"," +
            "\"implementation\":\"$name\"," +
            "\"implementationName\":\"$name\"," +
            "\"configContract\":\"$configContract\"," +
            "\"fields\":[" +
            "{\"name\":\"prowlarrUrl\",\"value\":\"http://127.0.0.1:${Ports.prowlarr}\"}," +
            "{\"name\":\"baseUrl\",\"value\":\"$baseUrl\"}," +
            "{\"name\":\"apiKey\",\"value\":\"$apiKey\"}," +
            "{\"name\":\"syncCategories\",\"value\":$syncCategories}]," +
            "\"tags\":[]}"
    }

    @JvmStatic
    fun ensureProwlarrApp(prowlarrKey: String, name: String, baseUrl: String, appKey: String, configContract: String) {
        try {
            val arr = arrayOrNull("http://127.0.0.1:${Ports.prowlarr}/api/v1/applications?apiKey=$prowlarrKey")
            var existingId = -1
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val app = arr.optJSONObject(i)
                    if (app != null && name.equals(app.optString("name", ""), ignoreCase = true)) {
                        existingId = app.optInt("id", -1)
                        break
                    }
                }
            }
            val body = prowlarrAppJson(name, baseUrl, appKey, configContract)
            if (existingId > 0) {
                val obj = JSONObject(body)
                obj.put("id", existingId)
                ArrHttp.put("http://127.0.0.1:${Ports.prowlarr}/api/v1/applications/$existingId?apiKey=$prowlarrKey", obj.toString())
            } else {
                ArrHttp.post("http://127.0.0.1:${Ports.prowlarr}/api/v1/applications?apiKey=$prowlarrKey", body)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ensureProwlarrApp error for $name: ${t.message}")
        }
    }

    @JvmStatic
    fun flareSolverrProxyJson(name: String, hostUrl: String, timeoutSec: Int, tagId: Int): String {
        val tags = if (tagId > 0) "[$tagId]" else "[]"
        return "{\"name\":\"$name\"," +
            "\"implementation\":\"FlareSolverr\"," +
            "\"implementationName\":\"FlareSolverr\"," +
            "\"configContract\":\"FlareSolverrSettings\"," +
            "\"fields\":[" +
            "{\"name\":\"host\",\"value\":\"$hostUrl\"}," +
            "{\"name\":\"requestTimeout\",\"value\":$timeoutSec}]," +
            "\"tags\":$tags}"
    }

    private fun findTag(apiKey: String, label: String): Int? {
        val arr = arrayOrNull("http://127.0.0.1:${Ports.prowlarr}/api/v1/tag?apiKey=$apiKey") ?: return null
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i)
            if (t != null && label.equals(t.optString("label"), ignoreCase = true)) return t.optInt("id", -1)
        }
        return null
    }

    /** The id of the Prowlarr tag [label] (created when missing), or -1. */
    @JvmStatic
    fun ensureProwlarrTag(apiKey: String, label: String): Int {
        try {
            findTag(apiKey, label)?.let { return it }
            ArrHttp.post("http://127.0.0.1:${Ports.prowlarr}/api/v1/tag?apiKey=$apiKey", "{\"label\":\"$label\"}")
            findTag(apiKey, label)?.let { return it }
        } catch (ignored: Throwable) {}
        return -1
    }

    private fun addTag(obj: JSONObject, tagId: Int): Boolean {
        var tags = obj.optJSONArray("tags")
        if (tags != null) {
            for (j in 0 until tags.length()) if (tags.optInt(j) == tagId) return false
        } else {
            tags = JSONArray()
            obj.put("tags", tags)
        }
        tags.put(tagId)
        return true
    }

    @JvmStatic
    fun ensureProxyTagged(apiKey: String, name: String, tagId: Int) {
        if (tagId <= 0) return
        try {
            val arr = arrayOrNull("http://127.0.0.1:${Ports.prowlarr}/api/v1/indexerproxy?apiKey=$apiKey") ?: return
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i)
                if (p == null || !name.equals(p.optString("name"), ignoreCase = true)) continue
                val host = "http://127.0.0.1:${Ports.solver}/"
                val field = p.optJSONArray("fields")?.let { f -> (0 until f.length()).mapNotNull { f.optJSONObject(it) }.firstOrNull { it.optString("name") == "host" } }
                val moved = field != null && field.optString("value") != host
                if (moved) field!!.put("value", host)
                if (addTag(p, tagId) || moved) {
                    val id = p.optInt("id", -1)
                    if (id > 0) ArrHttp.put("http://127.0.0.1:${Ports.prowlarr}/api/v1/indexerproxy/$id?apiKey=$apiKey", p.toString())
                }
            }
        } catch (ignored: Throwable) {}
    }

    private val CLOUDFLARE_SITES = arrayOf("1337x", "uindex", "52bt", "kickass", "torrentdownload")

    /** Tag the indexers that sit behind Cloudflare so Prowlarr sends them through FlareSolverr. */
    @JvmStatic
    fun ensureIndexersTagged(apiKey: String, tagId: Int) {
        if (tagId <= 0) return
        try {
            val arr = arrayOrNull("http://127.0.0.1:${Ports.prowlarr}/api/v1/indexer?apiKey=$apiKey") ?: return
            for (i in 0 until arr.length()) {
                val idx = arr.optJSONObject(i) ?: continue
                val name = idx.optString("name", "").lowercase(Locale.ROOT)
                val def = idx.optString("definitionName", "").lowercase(Locale.ROOT)
                val raw = idx.toString().lowercase(Locale.ROOT)
                val needsSolver = CLOUDFLARE_SITES.any { name.contains(it) || def.contains(it) } ||
                    raw.contains("flaresolverr") || raw.contains("cloudflare")
                if (needsSolver && addTag(idx, tagId)) {
                    val id = idx.optInt("id", -1)
                    if (id > 0) ArrHttp.put("http://127.0.0.1:${Ports.prowlarr}/api/v1/indexer/$id?apiKey=$apiKey", idx.toString())
                }
            }
        } catch (ignored: Throwable) {}
    }
}
