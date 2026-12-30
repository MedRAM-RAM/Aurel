package com.medram.aurelserver.services

import com.medram.aurelserver.notifications.NotificationCenter
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.model.ServiceState
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps Prowlarr, Radarr, Sonarr and Transmission working through internet outages.
 *
 *  - When the internet comes back after an outage, the services that were running are restarted first (their
 *    connections, DNS answers and failure back-off are stale), then Prowlarr's indexers and Radarr's / Sonarr's
 *    indexers and download clients are tested again and again until they are healthy. A service that stays broken
 *    is restarted again.
 *  - The same check runs every few minutes while online, and restarts a service that is stuck.
 *  - Jellyfin is never stopped or restarted because the internet went away (everything it plays is local). It is
 *    restarted only when it answers on 127.0.0.1 but no longer on the phone's network address, which happens when
 *    it was started before Wi-Fi was up and so never listened on it.
 */
class NetworkRecovery private constructor(c: Context, private val manager: MediaServiceManager) {

    private val ctx: Context = c.applicationContext
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val executor: ScheduledExecutorService
    /** Long jobs (recovery takes up to 20 minutes) run here, so network changes keep being noticed meanwhile. */
    private val worker: ExecutorService
    private val recovering = AtomicBoolean(false)
    private val activeAtOutage: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val badRounds = HashMap<String, Int>()
    private val lastRestart = HashMap<String, Long>()
    private var pending: ScheduledFuture<*>? = null
    @Volatile private var online = true
    @Volatile private var offlineSince = 0L
    @Volatile private var lastLanIp: String? = null
    @Volatile private var lastJellyfinRestart = 0L

    private enum class Health { OK, WARN, BAD, DOWN }

    init {
        val tf = ThreadFactory { r -> Thread(r, "Aurel Server-NetworkRecovery").also { it.isDaemon = true } }
        executor = Executors.newSingleThreadScheduledExecutor(tf)
        worker = Executors.newCachedThreadPool(tf)
    }

    private fun register() {
        val cm = cm ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { scheduleEvaluate(DEBOUNCE_MS) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { scheduleEvaluate(DEBOUNCE_MS) }
                override fun onLost(network: Network) { scheduleEvaluate(DEBOUNCE_MS) }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register network callback: ${t.message}")
        }
    }

    @Synchronized
    private fun scheduleEvaluate(delayMs: Long) {
        pending?.cancel(false)
        pending = executor.schedule({
            try {
                evaluate()
            } catch (t: Throwable) {
                Log.w(TAG, "Evaluation failed: ${t.message}")
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    // ------------------------------------------------------------------ network changes

    private fun evaluate() {
        val now = hasInternet(ctx)
        if (!now && online) {
            online = false
            offlineSince = System.currentTimeMillis()
            activeAtOutage.clear()
            for (id in RESTARTABLE) if (isActiveAndWanted(id)) activeAtOutage.add(id)
            Log.i(TAG, "Internet lost. Running: $activeAtOutage")
        } else if (now && !online) {
            online = true
            val outage = System.currentTimeMillis() - offlineSince
            val ids = HashSet(activeAtOutage)
            activeAtOutage.clear()
            Log.i(TAG, "Internet is back after ${outage / 1000}s")
            if (outage >= MIN_OUTAGE_MS && ids.isNotEmpty()) worker.execute { recoverSafe(ids) }
        }
        checkJellyfinLan()
    }

    private fun isActiveAndWanted(id: String): Boolean {
        val ms = manager.getService(id)
        if (ms == null || ms.isUserStopped || !ms.isInstalled) return false
        val s = ms.state
        return s == ServiceState.STARTING || s == ServiceState.PROCESS_READY || s == ServiceState.SOCKET_READY ||
            s == ServiceState.API_READY || s == ServiceState.RUNNING || s == ServiceState.UNHEALTHY || s == ServiceState.RECOVERING
    }

    // ------------------------------------------------------------------ recovery after an outage

    private fun recoverSafe(ids: Set<String>) {
        if (!recovering.compareAndSet(false, true)) return
        try {
            recover(ids)
        } catch (t: Throwable) {
            Log.w(TAG, "Recovery failed: ${t.message}")
        } finally {
            recovering.set(false)
        }
    }

    @Throws(InterruptedException::class)
    private fun recover(ids: Set<String>) {
        Thread.sleep(3000)
        // 1) restart first
        for (id in RESTARTABLE) {
            if (id !in ids || !online) continue
            restartAndWait(id, "Internet is back - restarting to reconnect.")
        }
        // 2) then test and refresh until healthy; restart again what stays broken
        badRounds.clear()
        var okStreak = 0
        for (round in 0 until HEAL_ROUNDS) {
            Thread.sleep(if (round == 0) 5000 else HEAL_ROUND_MS)
            if (!hasInternet(ctx)) return // dropped again: the next return starts over
            var allOk = true
            for (id in HEALABLE) {
                if (id !in ids || !isActiveAndWanted(id)) continue
                if (healRound(id, 3, false) != Health.OK) allOk = false
            }
            okStreak = if (allOk) okStreak + 1 else 0
            if (okStreak >= 2) break
        }
        Log.i(TAG, "Recovery finished")
        NotificationCenter.post(ctx, NotificationCenter.NETWORK, "Internet is back", "Services were checked")
    }

    // ------------------------------------------------------------------ periodic check

    private fun maintenanceSafe() {
        try {
            if (!online || recovering.get() || !hasInternet(ctx)) return
            for (id in HEALABLE) {
                if (!isActiveAndWanted(id) || manager.getService(id)?.state?.isReady != true) continue
                healRound(id, 2, true)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Maintenance failed: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ one service

    /**
     * Checks one service (testing its indexers / clients when something is flagged) and restarts it when it stays BAD
     * or unreachable for [limit] checks in a row, at most once per cooldown.
     */
    private fun healRound(id: String, limit: Int, cooldown: Boolean): Health {
        val h = check(id)
        if (h == Health.OK || h == Health.WARN) {
            badRounds.remove(id)
            return h
        }
        val n = (badRounds[id] ?: 0) + 1
        badRounds[id] = n
        val last = lastRestart[id]
        val cooled = last == null || System.currentTimeMillis() - last > RESTART_COOLDOWN_MS
        if (n >= limit && (!cooldown || cooled)) {
            badRounds.remove(id)
            restartAndWait(id, if (h == Health.DOWN) "Not answering - restarting." else "Still failing after tests - restarting.")
        }
        return h
    }

    private fun check(id: String): Health = try {
        if (!flagged(health(id))) Health.OK
        else {
            // something is flagged (indexers in back-off, a download client down): test them, which clears what works
            test(id)
            classify(health(id))
        }
    } catch (t: Throwable) {
        Log.w(TAG, "$id check: ${t.message}")
        Health.DOWN
    }

    private fun health(id: String): JSONArray = when (id) {
        "prowlarr" -> ProwlarrApi.get(ctx).health()
        "radarr" -> RadarrApi.get(ctx).health()
        else -> SonarrApi.get(ctx).health()
    }

    private fun test(id: String) {
        try {
            when (id) {
                "prowlarr" -> ProwlarrApi.get(ctx).testAllIndexers()
                "radarr" -> {
                    val api = RadarrApi.get(ctx)
                    try { api.testAll("indexer") } catch (_: Throwable) {}
                    try { api.testAll("downloadclient") } catch (_: Throwable) {}
                }
                else -> {
                    val api = SonarrApi.get(ctx)
                    try { api.testAll("indexer") } catch (_: Throwable) {}
                    try { api.testAll("downloadclient") } catch (_: Throwable) {}
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "$id test: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ restart

    private fun restartAndWait(id: String, why: String) {
        val ms = manager.getService(id)
        if (ms == null || ms.isUserStopped) return
        Log.i(TAG, "$id: $why")
        ms.appendLog("[Network] $why")
        lastRestart[id] = System.currentTimeMillis()
        try {
            manager.restartService(id, ctx, null)
            Thread.sleep(8000) // let the stop begin
            val deadline = System.currentTimeMillis() + 180_000L
            while (System.currentTimeMillis() < deadline) {
                if (ms.state.isReady && portOpen("127.0.0.1", ms.manifest.defaultPort)) break
                Thread.sleep(3000)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            Log.w(TAG, "$id restart: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ Jellyfin

    /**
     * Jellyfin must work without any internet, and for every phone on the network once Wi-Fi is up. If it answers on
     * 127.0.0.1 but not on the phone's own network address, it never listened there: restart it once.
     */
    private fun checkJellyfinLan() {
        val ip = NetworkUtils.getRawLanIp()
        val changed = ip != null && ip != lastLanIp
        lastLanIp = ip
        if (ip == null || !changed) return
        if (!manager.isServiceRunning("jellyfin")) return
        if (System.currentTimeMillis() - lastJellyfinRestart < JELLYFIN_COOLDOWN_MS) return
        worker.execute {
            try {
                // the address can take a moment to be usable: three tries
                var lanOk = false
                var i = 0
                while (i < 3 && !lanOk) {
                    if (i > 0) Thread.sleep(4000)
                    lanOk = portOpen(ip, Ports.jellyfin)
                    i++
                }
                if (lanOk || !portOpen("127.0.0.1", Ports.jellyfin)) return@execute
                val ms = manager.getService("jellyfin")
                if (ms == null || ms.isUserStopped) return@execute
                lastJellyfinRestart = System.currentTimeMillis()
                Log.i(TAG, "Jellyfin does not answer on $ip - restarting it so it listens on the network")
                ms.appendLog("[Network] Jellyfin was not listening on the new network address - restarting it.")
                manager.restartService("jellyfin", ctx, null)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                Log.w(TAG, "Jellyfin LAN check: ${t.message}")
            }
        }
    }

    companion object {
        private const val TAG = "NetworkRecovery"
        private const val DEBOUNCE_MS = 4000L
        /** Shorter drops are ordinary radio hiccups: nothing is restarted for them. */
        private const val MIN_OUTAGE_MS = 15_000L
        private const val MAINTENANCE_MS = 10 * 60_000L
        private const val HEAL_ROUND_MS = 30_000L
        private const val HEAL_ROUNDS = 40 // ~20 minutes
        private const val RESTART_COOLDOWN_MS = 20 * 60_000L
        private const val JELLYFIN_COOLDOWN_MS = 10 * 60_000L

        private val RESTARTABLE = listOf("prowlarr", "radarr", "sonarr", "transmission")
        private val HEALABLE = listOf("prowlarr", "radarr", "sonarr")

        @Volatile private var instance: NetworkRecovery? = null

        @JvmStatic
        @Synchronized
        fun start(c: Context?, m: MediaServiceManager?) {
            if (instance != null || c == null || m == null) return
            val r = NetworkRecovery(c, m)
            instance = r
            r.online = hasInternet(r.ctx)
            r.register()
            r.executor.scheduleWithFixedDelay({ r.worker.execute { r.maintenanceSafe() } }, 5 * 60_000L, MAINTENANCE_MS, TimeUnit.MILLISECONDS)
            r.scheduleEvaluate(60_000L)
        }

        /** True when the default network has a validated internet connection. */
        @JvmStatic
        fun hasInternet(c: Context): Boolean = try {
            val x = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val n = x?.activeNetwork
            val caps = if (n != null) x.getNetworkCapabilities(n) else null
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Throwable) {
            false
        }

        private fun relevant(o: JSONObject): Boolean {
            val src = (o.optString("source", "") + " " + o.optString("message", "")).lowercase(Locale.ROOT)
            return src.contains("indexer") || src.contains("downloadclient") || src.contains("download client") || src.contains("application")
        }

        private fun flagged(health: JSONArray?): Boolean {
            for (i in 0 until (health?.length() ?: 0)) {
                val o = health!!.optJSONObject(i)
                if (o == null || !relevant(o)) continue
                val type = o.optString("type", "").lowercase(Locale.ROOT)
                if (type == "error" || type == "warning") return true
            }
            return false
        }

        private fun classify(health: JSONArray?): Health {
            var h = Health.OK
            for (i in 0 until (health?.length() ?: 0)) {
                val o = health!!.optJSONObject(i)
                if (o == null || !relevant(o)) continue
                val type = o.optString("type", "").lowercase(Locale.ROOT)
                if (type == "error") return Health.BAD
                if (type == "warning") h = Health.WARN
            }
            return h
        }

        private fun portOpen(host: String, port: Int): Boolean = try {
            Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
