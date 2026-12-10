package com.jellyarr.app.services

import android.content.Context
import android.util.Log
import com.jellyarr.app.MediaStorageManager
import org.json.JSONArray
import java.util.Locale

/**
 * Links the stack services to each other (root folders, download client, Prowlarr applications, indexers).
 * Every step is idempotent; progress lines go to [log]. The HTTP calls live in [ArrApi] / [ArrHttp].
 */
internal class StackWiring(private val ctx: Context, private val mgr: MediaServiceManager) {

    private fun up(port: Int) = mgr.isPortOccupied(port)

    private fun storage() = MediaStorageManager.getInstance(ctx)

    private fun key(id: String): String? = ArrApi.serviceApiKey(id)

    private fun prowlarrCommandSync(prowlarrKey: String) {
        ArrHttp.post("http://127.0.0.1:9696/api/v1/command?apiKey=$prowlarrKey", "{\"name\":\"ApplicationIndexerSync\"}")
    }

    /** Registers [name] in Prowlarr when missing, then asks Prowlarr to sync. */
    private fun linkIntoProwlarr(name: String, baseUrl: String, appKey: String, contract: String, log: StringBuilder) {
        if (!up(9696)) return
        val prowlarrKey = key("prowlarr") ?: return
        if (!ArrApi.hasProwlarrApp(prowlarrKey, name)) {
            val body = ArrApi.prowlarrAppJson(name, baseUrl, appKey, contract)
            if (ArrHttp.post("http://127.0.0.1:9696/api/v1/applications?apiKey=$prowlarrKey", body)) {
                log.append("[OK] $name registered in Prowlarr\n")
            }
        } else {
            log.append("[OK] $name verified in Prowlarr\n")
        }
        prowlarrCommandSync(prowlarrKey)
    }

    private fun wireArr(
        name: String, port: Int, id: String, contract: String,
        folder: java.io.File, importExisting: (String) -> Unit, quality: (String) -> Unit, log: StringBuilder
    ): Boolean {
        if (!up(port)) {
            log.append("[SKIP] $name is not running (Port $port offline)\n")
            return false
        }
        val apiKey = key(id)
        if (apiKey == null) {
            log.append("[FAIL] Could not read $name API key\n")
            return false
        }
        if (!folder.exists()) folder.mkdirs()

        // 1. Root folder configuration
        if (!ArrApi.hasRootFolder(port, apiKey, folder.absolutePath)) {
            if (ArrHttp.post("http://127.0.0.1:$port/api/v3/rootfolder?apiKey=$apiKey", "{\"path\":\"${folder.absolutePath}\"}")) {
                log.append("[OK] $name root folder linked -> ${folder.absolutePath}\n")
            } else {
                log.append("[WARN] $name root folder linking pending\n")
            }
        } else {
            log.append("[OK] $name root folder verified -> ${folder.absolutePath}\n")
        }

        // 2. Discover and auto-import existing media from disk
        importExisting(apiKey)

        // 3. Configure Media Management (atomic move / hardlinks)
        ArrApi.configureMediaManagement(port, apiKey, false) // plain copy: hard links do not work on phone storage

        // 4. Link the chosen download engine (Transmission or aria2) if running
        val engine = DownloadEngine.get(ctx)
        var clientOk = true
        if (up(if (engine == DownloadEngine.ARIA2) Aria2Rpc.PORT else 9091)) {
            clientOk = ArrApi.useEngine(ctx, port, apiKey, id, engine, log)
            ArrApi.repairIndexerDownloadClients(port, apiKey, log)
        }

        // 5. Link into Prowlarr if running
        linkIntoProwlarr(name, "http://127.0.0.1:$port", apiKey, contract, log)

        // 6. Quality profiles. Once the user applied Setup presets, quality and size are theirs: the old built-in
        // rules (no 4K, 100 MB/min cap, delete 4K profiles) would undo them on every sync.
        if (StackPresets.wasApplied(ctx)) {
            log.append("[OK] $name quality: managed by Setup presets\n")
        } else {
            quality(apiKey)
        }
        return clientOk
    }

    fun radarr(log: StringBuilder): Boolean = wireArr(
        "Radarr", 7878, "radarr", "RadarrSettings", storage().moviesDir,
        { ArrLibraryImport.movies(7878, it, storage().moviesDir, log) },
        { ArrQuality.configureRadarr(it, log) }, log
    )

    fun sonarr(log: StringBuilder): Boolean = wireArr(
        "Sonarr", 8989, "sonarr", "SonarrSettings", storage().tvDir,
        { ArrLibraryImport.series(8989, it, storage().tvDir, log) },
        { ArrQuality.configureSonarr(it, log) }, log
    )

    fun prowlarr(log: StringBuilder): Boolean {
        if (!up(9696)) {
            log.append("[SKIP] Prowlarr is not running (Port 9696 offline)\n")
            return false
        }
        val prowlarrKey = key("prowlarr")
        if (prowlarrKey == null) {
            log.append("[FAIL] Could not read Prowlarr API key\n")
            return false
        }

        syncRecommendedIndexers(prowlarrKey, log)

        // Link into Radarr if running
        if (up(7878)) {
            key("radarr")?.let {
                ArrApi.ensureProwlarrApp(prowlarrKey, "Radarr", "http://127.0.0.1:7878", it, "RadarrSettings")
                ArrApi.cleanupRadarrCorruptIndexers(it)
                log.append("[OK] Radarr configured in Prowlarr (fullSync)\n")
            }
        }

        // Link into Sonarr if running
        if (up(8989)) {
            key("sonarr")?.let {
                ArrApi.ensureProwlarrApp(prowlarrKey, "Sonarr", "http://127.0.0.1:8989", it, "SonarrSettings")
                log.append("[OK] Sonarr configured in Prowlarr (fullSync)\n")
            }
        }

        // Ensure obsolete Byparr proxy is purged from Prowlarr
        removeProxy(prowlarrKey, "Byparr")

        // Wire native in-app Chromium solver proxy (listening on 127.0.0.1:8191)
        if (up(8191)) {
            val cfTagId = ArrApi.ensureProwlarrTag(prowlarrKey, "flaresolverr")
            if (!hasProxy(prowlarrKey, "FlareSolverr")) {
                val proxyBody = ArrApi.flareSolverrProxyJson("FlareSolverr", "http://127.0.0.1:8191/", 60, cfTagId)
                if (ArrHttp.post("http://127.0.0.1:9696/api/v1/indexerproxy?apiKey=$prowlarrKey", proxyBody)) {
                    log.append("[OK] Native Cloudflare Solver registered in Prowlarr\n")
                } else {
                    log.append("[WARN] Failed to register Native Cloudflare Solver in Prowlarr\n")
                }
            } else {
                ArrApi.ensureProxyTagged(prowlarrKey, "FlareSolverr", cfTagId)
                log.append("[OK] Native Cloudflare Solver already active in Prowlarr\n")
            }
            ArrApi.ensureIndexersTagged(prowlarrKey, cfTagId)
        }

        // Trigger sync command to push indexers to Radarr and Sonarr
        prowlarrCommandSync(prowlarrKey)
        log.append("[OK] ApplicationIndexerSync triggered\n")
        return true
    }

    fun aria2(log: StringBuilder): Boolean {
        if (DownloadEngine.get(ctx) != DownloadEngine.ARIA2) return true
        if (!up(Aria2Rpc.PORT)) {
            log.append("[SKIP] aria2 is not running (Port ${Aria2Rpc.PORT} offline)\n")
            return false
        }
        for ((port, id) in listOf(7878 to "radarr", 8989 to "sonarr")) {
            if (!up(port)) continue
            key(id)?.let {
                ArrApi.useEngine(ctx, port, it, id, DownloadEngine.ARIA2, log)
                ArrApi.repairIndexerDownloadClients(port, it, log)
            }
        }
        return true
    }

    fun transmission(log: StringBuilder): Boolean {
        if (DownloadEngine.get(ctx) != DownloadEngine.TRANSMISSION) return true
        if (!up(9091)) {
            log.append("[SKIP] Transmission is not running (Port 9091 offline)\n")
            return false
        }
        storage().setTransmissionSessionLimits(true, 0.0)
        log.append("[OK] Transmission session configured\n")

        for ((port, id) in listOf(7878 to "radarr", 8989 to "sonarr")) {
            if (!up(port)) continue
            key(id)?.let {
                ArrApi.useEngine(ctx, port, it, id, DownloadEngine.TRANSMISSION, log)
                ArrApi.repairIndexerDownloadClients(port, it, log)
            }
        }
        return true
    }

    private fun hasProxy(apiKey: String, name: String): Boolean = try {
        val resp = ArrHttp.get("http://127.0.0.1:9696/api/v1/indexerproxy?apiKey=$apiKey")
        resp.contains("\"$name\"")
    } catch (e: Exception) {
        false
    }

    private fun removeProxy(apiKey: String, name: String) {
        try {
            val resp = ArrHttp.get("http://127.0.0.1:9696/api/v1/indexerproxy?apiKey=$apiKey")
            if (!resp.contains(name)) return
            val arr = JSONArray(resp)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (name.equals(obj.optString("name"), ignoreCase = true)) {
                    val id = obj.optInt("id", -1)
                    if (id > 0) ArrHttp.delete("http://127.0.0.1:9696/api/v1/indexerproxy/$id?apiKey=$apiKey")
                }
            }
        } catch (ignored: Throwable) {}
    }

    private val cloudflareHints = listOf("1337x", "uindex", "52bt", "kickass", "torrentdownload")

    private fun syncRecommendedIndexers(prowlarrKey: String, log: StringBuilder): Boolean {
        try {
            val existing = ArrHttp.get("http://127.0.0.1:9696/api/v1/indexer?apiKey=$prowlarrKey")
            val existingLower = existing.lowercase(Locale.ROOT)

            val schemaResp = ArrHttp.get("http://127.0.0.1:9696/api/v1/indexer/schema?apiKey=$prowlarrKey")
            if (!schemaResp.trim().startsWith("[")) {
                log.append("[WARN] Prowlarr schema fetch skipped\n")
                return false
            }

            val cfTagId = ArrApi.ensureProwlarrTag(prowlarrKey, "flaresolverr")
            val schemas = JSONArray(schemaResp)
            var added = 0

            for (target in listOf("1337x", "uindex", "EZTV", "TorrentGalaxy", "YTS", "LimeTorrents")) {
                val t = target.lowercase(Locale.ROOT)
                if (existingLower.contains("\"name\":\"$t\"") ||
                    existingLower.contains("\"definitionname\":\"$t\"") ||
                    existingLower.contains("\"sortname\":\"$t\"")
                ) continue

                for (i in 0 until schemas.length()) {
                    val item = schemas.getJSONObject(i)
                    val name = item.optString("name", "")
                    val def = item.optString("definitionName", "")
                    if (!target.equals(name, ignoreCase = true) && !target.equals(def, ignoreCase = true)) continue

                    item.put("enable", true)
                    item.put("appProfileId", 1)
                    item.put("priority", 25)

                    val lowerName = name.lowercase(Locale.ROOT)
                    val lowerDef = def.lowercase(Locale.ROOT)
                    val raw = item.toString().lowercase(Locale.ROOT)
                    val needsSolver = cloudflareHints.any { lowerName.contains(it) || lowerDef.contains(it) } ||
                        raw.contains("flaresolverr") || raw.contains("cloudflare")
                    if (cfTagId > 0 && needsSolver) {
                        item.put("tags", JSONArray().put(cfTagId))
                    }

                    if (ArrHttp.post("http://127.0.0.1:9696/api/v1/indexer?apiKey=$prowlarrKey", item.toString())) {
                        added++
                        log.append("[OK] Added indexer: $target\n")
                    }
                    break
                }
            }

            if (added > 0) {
                prowlarrCommandSync(prowlarrKey)
                log.append("[OK] Synced indexers into Radarr & Sonarr\n")
            } else {
                log.append("[OK] All recommended indexers present\n")
            }
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "syncRecommendedIndexers error: " + t.message)
            log.append("[WARN] Indexers auto-sync skipped: ${t.message}\n")
            return false
        }
    }

    private companion object {
        const val TAG = "StackWiring"
    }
}
