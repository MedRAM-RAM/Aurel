package com.jellyarr.app.services

import android.content.Context
import android.util.Log
import com.jellyarr.app.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * Switches the torrent engine (Transmission <-> aria2) and carries everything over: the downloads (same folder,
 * paused ones stay paused, data already on disk is verified instead of downloaded again), the shared limits, the
 * Radarr / Sonarr download client and the public trackers. Blocking; call it off the main thread.
 */
object EngineSwitcher {
    private const val TAG = "EngineSwitcher"

    class Result(val ok: Boolean, val moved: Int, val failed: Int, val message: String)

    /** One download as both engines understand it. */
    class Transfer(
        val hash: String, val name: String, val dir: String, val torrent: File?, val paused: Boolean,
        val oldTransmissionId: Int = 0, val oldAria2: Aria2Downloads.Item? = null,
    ) {
        fun magnet(trackers: List<String>): String = "magnet:?xt=urn:btih:$hash&dn=" + URLEncoder.encode(name, "UTF-8") +
            trackers.take(20).joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }
    }

    @Volatile private var running = false

    @JvmStatic
    fun switchTo(ctx: Context, target: String, step: (String) -> Unit): Result {
        if (running) return Result(false, 0, 0, "A switch is already running.")
        running = true
        try {
            return doSwitch(ctx.applicationContext, target, step)
        } catch (t: Throwable) {
            Log.e(TAG, "switch failed", t)
            return Result(false, 0, 0, t.message ?: t.javaClass.simpleName)
        } finally {
            running = false
        }
    }

    private fun doSwitch(ctx: Context, target: String, step: (String) -> Unit): Result {
        val mgr = MediaServiceManager.getInstance(ctx)
        val old = DownloadEngine.other(target)
        val tSvc = mgr.getService(target)
        if (tSvc == null || !tSvc.isInstalled) return Result(false, 0, 0, DownloadEngine.displayName(target) + " is not installed. Install it from Settings > Companion services.")

        // 1. read the old engine (start it for a moment if it is installed but stopped)
        var transfers = emptyList<Transfer>()
        var limits = DownloadEngine.limits(ctx)
        val oSvc = mgr.getService(old)
        if (oSvc != null && oSvc.isInstalled) {
            step("Reading the downloads in " + DownloadEngine.displayName(old) + "…")
            if (!mgr.isServiceRunning(old)) mgr.startService(old)
            if (waitReady(old, 60)) {
                transfers = runCatching { readAll(ctx, old) }.getOrElse { Log.w(TAG, "read $old: ${it.message}"); emptyList() }
                limits = runCatching { readLimits(ctx, old, limits) }.getOrDefault(limits)
            }
        }
        DownloadEngine.saveLimits(ctx, limits)

        // 2. start the new engine with the same settings
        DownloadEngine.set(ctx, target)
        step("Starting " + DownloadEngine.displayName(target) + "…")
        if (target == DownloadEngine.ARIA2) ServiceConfig.writeAria2Conf(ctx) else ServiceConfig.ensureSanitized(ctx, target)
        if (!mgr.isServiceRunning(target)) mgr.startService(target)
        if (!waitReady(target, 90)) {
            val why = tSvc.lastError?.takeIf { it.isNotBlank() } ?: "it did not answer within 90 s"
            DownloadEngine.set(ctx, old)
            return Result(false, 0, 0, DownloadEngine.displayName(target) + " did not start: " + why)
        }
        runCatching { applyLimits(ctx, target, limits) }

        // 3. move every download, then take it out of the old engine (files stay)
        var moved = 0
        var failed = 0
        val have = runCatching { hashesIn(ctx, target) }.getOrDefault(emptySet())
        val trackers = TrackerList.current(ctx)
        transfers.forEachIndexed { i, t ->
            step("Moving downloads… " + (i + 1) + " / " + transfers.size)
            val added = t.hash in have || runCatching { add(ctx, target, t, trackers) }.getOrElse { Log.w(TAG, "add ${t.name}: ${it.message}"); false }
            if (added) {
                runCatching { removeFromOld(ctx, old, t) }
                moved++
            } else {
                failed++
            }
        }
        if (target == DownloadEngine.TRANSMISSION) runCatching { TrackerList.applyToTransmission(ctx) }

        // 4. stop the old engine and point Radarr / Sonarr at the new one
        step("Linking Radarr and Sonarr…")
        if (mgr.isServiceRunning(old)) mgr.stopService(old)
        val latch = java.util.concurrent.CountDownLatch(1)
        mgr.wireService(target) { _, _ -> latch.countDown() }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        val msg = DownloadEngine.displayName(target) + " is now the download engine." +
            (if (transfers.isNotEmpty()) " $moved / ${transfers.size} downloads moved." else "")
        return Result(failed == 0, moved, failed, msg)
    }

    private fun waitReady(engine: String, seconds: Int): Boolean {
        for (i in 0 until seconds * 2) {
            val up = if (engine == DownloadEngine.ARIA2) Aria2Rpc.call("aria2.getVersion", timeoutMs = 1500) != null
            else MediaServiceManager.getInstance()?.isPortOccupied(9091) == true
            if (up) return true
            Thread.sleep(500)
        }
        return false
    }

    // ---- reading -----------------------------------------------------------------------------

    @JvmStatic
    fun readAll(ctx: Context, engine: String): List<Transfer> = if (engine == DownloadEngine.ARIA2) {
        (Aria2Downloads.list() ?: emptyList()).filter { it.infoHash.isNotEmpty() && !it.isMetadataOnly }.map {
            Transfer(it.infoHash, it.name, it.dir, Aria2Downloads.torrentFile(it), it.status == "paused", oldAria2 = it)
        }
    } else {
        val ts = TransmissionApi.get(ctx).torrentGet(arrayOf("id", "hashString", "name", "downloadDir", "torrentFile", "status"), null)
        (0 until ts.length()).mapNotNull { i ->
            val t = ts.optJSONObject(i) ?: return@mapNotNull null
            val hash = t.optString("hashString").lowercase()
            if (hash.isEmpty()) return@mapNotNull null
            Transfer(hash, t.optString("name"), t.optString("downloadDir"),
                File(t.optString("torrentFile")).takeIf { it.isFile }, t.optInt("status") == 0, oldTransmissionId = t.optInt("id"))
        }
    }

    private fun hashesIn(ctx: Context, engine: String): Set<String> = readAll(ctx, engine).map { it.hash }.toSet()

    private fun readLimits(ctx: Context, engine: String, fallback: DownloadEngine.Limits): DownloadEngine.Limits =
        if (engine == DownloadEngine.ARIA2) Aria2Downloads.globalOptions()?.let { DownloadEngine.Limits.fromAria2(it, fallback) } ?: fallback
        else DownloadEngine.Limits.fromTransmission(TransmissionApi.get(ctx).sessionGet(), fallback)

    /** Applies [l] to the running [engine] and remembers it (the Downloads tab's limits for aria2 come here too). */
    @JvmStatic
    fun applyLimits(ctx: Context, engine: String, l: DownloadEngine.Limits) {
        DownloadEngine.saveLimits(ctx, l)
        if (engine == DownloadEngine.ARIA2) Aria2Downloads.changeGlobal(l.toAria2()) else TransmissionApi.get(ctx).sessionSet(l.toTransmission())
    }

    // ---- writing -----------------------------------------------------------------------------

    private fun add(ctx: Context, engine: String, t: Transfer, trackers: List<String>): Boolean {
        val bytes = t.torrent?.takeIf { it.length() in 1..(8L * 1024 * 1024) }?.readBytes()
        File(t.dir).mkdirs()
        if (engine == DownloadEngine.ARIA2) {
            val gid = if (bytes != null) Aria2Downloads.addTorrent(bytes, t.dir, t.paused, verify = true)
            else Aria2Downloads.addUri(t.magnet(trackers), t.dir, t.paused, verify = true)
            return gid != null
        }
        val api = TransmissionApi.get(ctx)
        val r = if (bytes != null) api.torrentAdd(null, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP), t.dir, true)
        else api.torrentAdd(t.magnet(trackers), null, t.dir, true)
        val o = r.optJSONObject("torrent-added") ?: r.optJSONObject("torrent-duplicate") ?: return false
        val id = o.optInt("id")
        if (id > 0) {
            // Radarr / Sonarr find their downloads by label: give it back from the folder it lives in
            labelFor(ctx, t.dir)?.let { label ->
                runCatching { api.rpc("torrent-set", JSONObject().put("ids", JSONArray().put(id)).put("labels", JSONArray().put(label))) }
            }
            runCatching { api.torrentVerify(intArrayOf(id)) }
            if (!t.paused) runCatching { api.torrentStart(intArrayOf(id)) }
        }
        return true
    }

    private fun labelFor(ctx: Context, dir: String): String? {
        val sm = MediaStorageManager.getInstance(ctx)
        val d = File(dir).absoluteFile.normalize()
        return when (d) {
            sm.radarrDownloadsDir.absoluteFile.normalize() -> "radarr"
            sm.sonarrDownloadsDir.absoluteFile.normalize() -> "sonarr"
            else -> null
        }
    }

    private fun removeFromOld(ctx: Context, old: String, t: Transfer) {
        if (old == DownloadEngine.ARIA2) t.oldAria2?.let { Aria2Downloads.remove(it, false) }
        else if (t.oldTransmissionId > 0) TransmissionApi.get(ctx).torrentRemove(intArrayOf(t.oldTransmissionId), false)
    }
}
