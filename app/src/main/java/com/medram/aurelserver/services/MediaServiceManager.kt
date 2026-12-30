package com.medram.aurelserver.services

import com.medram.aurelserver.notifications.NotificationCenter
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.model.ServiceManifest
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.widget.AurelServicesWidgetProvider
import com.medram.aurelserver.widget.AurelWidgetProvider
import com.medram.aurelserver.install.ServiceInstaller
import com.medram.aurelserver.install.TermuxPackages
import com.termux.shared.termux.TermuxConstants
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Centralized service management engine coordinating lifecycle, health checks, port binding verification and
 * process supervision across all media services.
 */
class MediaServiceManager private constructor(private val appContext: Context) : ServiceLifecycleContract, ServiceRegistryContract {

    fun interface ServiceListener {
        fun onServiceStateChanged(serviceId: String, state: ServiceState)
    }

    interface ServiceReadyCallback {
        fun onReady(url: String?)
        fun onError(errorReason: String?)
    }

    fun interface AutoWireProgress { fun onStep(line: String) }

    fun interface AutoWireCallback { fun onResult(success: Boolean, statusMessage: String) }

    private val services = LinkedHashMap<String, ManagedService>()
    private val isRevivingActive = AtomicBoolean(false)
    private val batchHandler = Handler(Looper.getMainLooper())
    private val queuedStarts = ConcurrentHashMap<String, Runnable>()
    // The desugared Android library lacks ConcurrentHashMap.newKeySet().
    private val pendingStops: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val restartRequests = ConcurrentHashMap<String, Any>()
    internal val companionsStopped: Boolean get() = pendingStops.isEmpty() && services.values.none {
        !it.manifest.isCore && (it.isRunning || it.isStarting || it.state == ServiceState.STOPPING)
    }
    internal val restoringCompanions get() = isRevivingActive.get()
    private val activeProcesses = ConcurrentHashMap<String, Process>()
    private val listeners = CopyOnWriteArrayList<ServiceListener>()

    private fun threadFactory(prefix: String) = object : ThreadFactory {
        private val count = AtomicInteger(1)
        override fun newThread(r: Runnable): Thread = Thread(r, prefix + count.getAndIncrement()).also { it.isDaemon = true }
    }

    private val serviceExecutor: ExecutorService = ThreadPoolExecutor(
        2, 4, 60L, TimeUnit.SECONDS, LinkedBlockingQueue(64), threadFactory("Aurel Server-LifecycleWorker-"), ThreadPoolExecutor.AbortPolicy(),
    )
    private val processLogExecutor: ExecutorService = ThreadPoolExecutor(
        4, 16, 60L, TimeUnit.SECONDS, SynchronousQueue(), threadFactory("Aurel Server-LogReader-"), ThreadPoolExecutor.AbortPolicy(),
    )
    private val processExitSupervisor = ProcessExitSupervisor()
    private val dedupScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val automationScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Aurel Server-Automation").also { it.isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    val healthMonitor = ServiceHealthMonitor()

    @Volatile
    private var isBridgeInitialized = false
    private val autoWireRunning = AtomicBoolean(false)

    @Volatile
    private var autoWireRerun = false
    private var pendingAutoWireRunnable: Runnable? = null

    init {
        registerDefaultManifests()
        blockOnUnsupportedCpu()
        bridgeJellyfinController()
        reconcileRunningServices()
        startAutomationWatchers()
    }

    // ── Persisted set of user-intended active services (survives Low Memory Killer kills) ─────────────

    @Synchronized
    fun recordServiceActive(id: String?, active: Boolean) {
        if (id == null) return
        try {
            val prefs = appContext.getSharedPreferences(PREF_ACTIVE_STACK, Context.MODE_PRIVATE)
            val set = HashSet(prefs.getStringSet(KEY_ACTIVE_SERVICE_IDS, null) ?: emptySet())
            val normId = id.trim().lowercase(Locale.ROOT)
            if (active) set.add(normId) else set.remove(normId)
            prefs.edit().putStringSet(KEY_ACTIVE_SERVICE_IDS, set).apply()
            // legacy stack_active flag in fishbowl_service, for backwards compatibility
            appContext.getSharedPreferences("fishbowl_service", Context.MODE_PRIVATE).edit().putBoolean("stack_active", set.isNotEmpty()).apply()
            Log.i(TAG, "[StackPersistence] Active services set updated (id=$normId, active=$active): $set")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to persist active service state: ${t.message}")
        }
    }

    val persistedActiveServices: Set<String>
        @Synchronized get() {
            try {
                val set = appContext.getSharedPreferences(PREF_ACTIVE_STACK, Context.MODE_PRIVATE).getStringSet(KEY_ACTIVE_SERVICE_IDS, null)
                if (!set.isNullOrEmpty()) return HashSet(set)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load active services set: ${t.message}")
            }
            return HashSet()
        }

    @Synchronized
    fun clearPersistedActiveServices() {
        try {
            appContext.getSharedPreferences(PREF_ACTIVE_STACK, Context.MODE_PRIVATE).edit().clear().apply()
            appContext.getSharedPreferences("fishbowl_service", Context.MODE_PRIVATE).edit().putBoolean("stack_active", false).apply()
            Log.i(TAG, "[StackPersistence] Cleared all persisted active services")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to clear persisted active services: ${t.message}")
        }
    }

    @Synchronized
    fun resetPersistedActiveServicesToCoreOnly() {
        try {
            appContext.getSharedPreferences(PREF_ACTIVE_STACK, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_ACTIVE_SERVICE_IDS, hashSetOf("jellyfin")).apply()
            appContext.getSharedPreferences("fishbowl_service", Context.MODE_PRIVATE).edit().putBoolean("stack_active", true).apply()
            Log.i(TAG, "[StackPersistence] Reset active services to Jellyfin core only after LMK resurrection")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to reset active services: ${t.message}")
        }
    }

    fun isMediaStackEnabled(): Boolean = try {
        appContext.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).getBoolean("media_stack_enabled", true)
    } catch (_: Throwable) {
        true
    }

    var isCompanionAutoStartEnabled: Boolean
        get() = try {
            appContext.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).getBoolean("auto_start_companions", false)
        } catch (_: Throwable) {
            false
        }
        set(enabled) {
            try {
                appContext.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).edit().putBoolean("auto_start_companions", enabled).apply()
            } catch (_: Throwable) {
            }
        }

    fun isServiceHealthy(s: ManagedService?): Boolean {
        if (s == null) return false
        val port = s.manifest.defaultPort
        var endpoint = s.manifest.healthCheckPath
        if (endpoint.isNullOrBlank()) endpoint = "/"
        val apiKey = getServiceApiKey(s.id)
        val urlStr = "http://127.0.0.1:$port$endpoint"
        val processAlive = activeProcesses.containsKey(s.id)
        // The other services answer only to their own key; a download client of another app looks just like ours.
        if (s.id == "transmission" && !processAlive && !PortReclaimer.ownRuns(s.id)) return false
        return healthMonitor.assessHealth(s.id, port, urlStr, apiKey, processAlive).state == ServiceHealthState.READY
    }

    internal fun recoveryCompanions(): Set<String> {
        if (!isMediaStackEnabled() || !isCompanionAutoStartEnabled) return emptySet()
        return companionIds().filterTo(mutableSetOf()) { id ->
            services[id]?.let { it.isEnabled && !it.isBlocked && it.isInstalled } == true
        }
    }

    /** Cold-starts the previously running services after an OS Low Memory Killer revival, staggered in the background. */
    fun autoRevivePersistedServices(ctx: Context?) {
        if (!isMediaStackEnabled()) {
            Log.i(TAG, "[LMKRecovery] Media Stack is disabled by user. Skipping companion revival.")
            return
        }
        if (!isCompanionAutoStartEnabled) {
            Log.i(TAG, "[LMKRecovery] Companion auto-start is disabled by user preference. Skipping companion revival.")
            return
        }
        if (!isRevivingActive.compareAndSet(false, true)) {
            Log.i(TAG, "[LMKRecovery] Revival sequence already in progress. Skipping duplicate invocation.")
            return
        }
        val active = persistedActiveServices.intersect(recoveryCompanions())
        Log.i(TAG, "[LMKRecovery] Scheduling staggered background cold-start for persisted services: $active")
        serviceExecutor.execute {
            try {
                for (sid in companionIds()) {
                    if (!active.contains(sid)) continue
                    try {
                        val s = getService(sid)
                        if (s == null || !s.isInstalled) continue
                        val attempts = lmkRevivalAttempts[sid] ?: 0
                        if (attempts >= 3) {
                            Log.w(TAG, "[LMKRecovery] Service $sid reached maximum revival attempts ($attempts). Skipping to avoid crash loop.")
                            continue
                        }
                        val port = s.manifest.defaultPort
                        if (s.isRunning && isServiceHealthy(s)) {
                            Log.i(TAG, "[LMKRecovery] Service $sid is already healthy on port $port. Skipping restart.")
                            lmkRevivalAttempts.remove(sid)
                            continue
                        }
                        val backoff = 1200L * (attempts + 1)
                        Log.i(TAG, "[LMKRecovery] Reviving $sid (Attempt ${attempts + 1}/3, backoff ${backoff}ms)...")
                        lmkRevivalAttempts[sid] = attempts + 1
                        // A stop during another service's backoff invalidates the original snapshot.
                        if (!isCompanionAutoStartEnabled || !isMediaStackEnabled()) break
                        if (sid !in persistedActiveServices) continue
                        startService(sid, ctx ?: appContext)
                        // Stagger with backoff to avoid memory/CPU spikes that trigger Android LMK
                        Thread.sleep(backoff)
                        if (isServiceHealthy(s)) {
                            Log.i(TAG, "[LMKRecovery] Service $sid confirmed healthy after revival. Resetting attempt counter.")
                            lmkRevivalAttempts.remove(sid)
                        } else {
                            Log.w(TAG, "[LMKRecovery] Service $sid started but health confirmation is pending.")
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "[LMKRecovery] Error reviving $sid: ${t.message}")
                    }
                }
            } finally {
                isRevivingActive.set(false)
                // Also refresh the foreground service when every candidate was skipped.
                services["jellyfin"]?.let { notifyListeners(it.id, it.state) }
            }
        }
    }

    /**
     * Copies qBittorrent's own log (listen ports, trackers, file errors) into the service log every 10 s while this
     * process runs, so Console shows why a torrent does not move.
     */
    private fun watchQbitLog(ms: ManagedService, alive: () -> Boolean) {
        Thread({
            var last = -1
            while (alive()) {
                runCatching {
                    val log = QBit(appContext).rpc("qbit-log", org.json.JSONObject().put("after", last)).getJSONArray("log")
                    for (i in 0 until log.length()) {
                        val e = log.getJSONObject(i)
                        last = maxOf(last, e.optInt("id"))
                        val message = e.optString("message")
                        if (QBit.falseAlarm(message)) continue
                        val level = when (e.optInt("type")) { 8 -> "[ERROR] "; 4 -> "[WARN] "; else -> "" }
                        ms.appendLog("qBittorrent: $level$message")
                    }
                }
                try { Thread.sleep(10_000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "qbit-log").apply { isDaemon = true }.start()
    }

    /**
     * Fetches the current qBittorrent build while the installed one runs, instead of holding its start back for a
     * download. Its search plugins find the new Python at once, everything else is used from the next start.
     */
    private fun updateQbit(ms: ManagedService, alive: () -> Boolean) {
        Thread({
            var wait = 10L
            while (alive() && QBit.outdated()) {
                ms.appendLog("Downloading the current qBittorrent build...")
                try {
                    ServiceInstaller.installQbitBinary(null) { !alive() }
                    ms.appendLog("The current qBittorrent build is installed.")
                } catch (t: Throwable) {
                    if (!alive()) return@Thread
                    ms.appendLog("[WARN] qBittorrent update failed, trying again in $wait minutes: ${t.message}")
                    try { TimeUnit.MINUTES.sleep(wait) } catch (_: InterruptedException) { return@Thread }
                    wait = minOf(wait * 2, 360)
                }
            }
        }, "qbit-update").apply { isDaemon = true }.start()
    }

    /**
     * Stops every companion service and removes their programs to reclaim space. Settings, databases and API keys
     * stay, so installing the services again (Media Stack turned back on) brings everything back as it was.
     */
    @Synchronized
    fun uninstallAllCompanionServices() {
        stopAllServices()
        try {
            val home = TermuxConstants.TERMUX_HOME_DIR
            val servicesDir = File(home, "services")
            val allowed = setOf("radarr", "sonarr", "prowlarr", "transmission", "transmission-daemon")
            if (servicesDir.exists()) {
                val canonicalServices = servicesDir.canonicalPath
                servicesDir.listFiles()?.forEach { f ->
                    val name = f.name.lowercase(Locale.ROOT)
                    if (name in allowed && !"jellyfin".equals(name, ignoreCase = true)) {
                        if (f.canonicalPath.startsWith(canonicalServices + File.separator)) deleteRecursive(f)
                    }
                }
            }
            // The download clients are single files in prefix/bin, and qBittorrent's own folder; their data stays.
            val bin = File(TermuxConstants.TERMUX_PREFIX_DIR, "bin")
            for (name in arrayOf("transmission-daemon", "qbittorrent-nox")) File(bin, name).delete()
            deleteRecursive(QBit.lib())
            for (s in allServices) {
                if (!"jellyfin".equals(s.id, ignoreCase = true)) s.reconcileInstalledState()
            }
            clearPersistedActiveServices()
            Log.i(TAG, "[StorageReclaim] All companion services safely uninstalled with strict allowlist.")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to uninstall companion services: ${t.message}")
        }
    }

    // ── Automations ──────────────────────────────────────────────────────────────────────────────────

    /** Never lets a failure in the Wi-Fi only feature block a service from starting. */
    private fun wifiStartAllowedSafe(id: String): Boolean = try {
        NetworkPolicyEnforcer.isStartAllowed(appContext, id)
    } catch (t: Throwable) {
        Log.w(TAG, "Wi-Fi only check failed, allowing start: $t")
        true
    }

    private fun every(initial: Long, period: Long, unit: TimeUnit, tag: String, body: () -> Unit) {
        automationScheduler.scheduleWithFixedDelay({
            try {
                body()
            } catch (t: Throwable) {
                Log.w(TAG, "[$tag] pass failed: ${t.message}")
            }
        }, initial, period, unit)
    }

    /** Built-in automations: Transmission cleanup/recheck, library auto-delete, Sonarr search, imports, Trakt, network policy. */
    private fun startAutomationWatchers() {
        try {
            every(90, 60, TimeUnit.SECONDS, "AutoRecheck") {
                if (AutomationPrefs.isAutoRecheckEnabled(appContext) && isServiceRunning("transmission")) TransmissionAutoRecheck.run(appContext)
            }
            // Many working trackers on the torrents that are still downloading (fresh list once a day).
            every(3, 10, TimeUnit.MINUTES, "Trackers") {
                TrackerList.refresh(appContext)
                if (isServiceRunning("transmission")) TrackerList.applyToTransmission(appContext)
            }
            every(45, 30, TimeUnit.SECONDS, "DownloadHistory") {
                if (isServiceRunning("transmission")) TransmissionHistoryTracker.run(appContext)
            }
            every(3, 30, TimeUnit.MINUTES, "LibraryAutoDelete") {
                if ((LibraryPrefs.isMoviesEnabled(appContext) || LibraryPrefs.isSeriesEnabled(appContext)) && isServiceRunning("jellyfin")) {
                    LibraryAutoDelete.run(appContext, false)
                }
            }
            // Sonarr missing-episode auto-search: polls every 5 min, runs when the chosen interval has elapsed.
            every(4, 5, TimeUnit.MINUTES, "SonarrMissing") {
                if (AutomationPrefs.isSonarrMissingEnabled(appContext) && isServiceRunning("sonarr")) {
                    val last = AutomationPrefs.getSonarrMissingLastRun(appContext)
                    val intervalMs = AutomationPrefs.getSonarrMissingMinutes(appContext) * 60_000L
                    if (!(last > 0 && System.currentTimeMillis() - last < intervalMs)) SonarrMissingSearch.run(appContext, false)
                }
            }
            // Trakt: watched history every minute, lists when each one is due
            every(1, 1, TimeUnit.MINUTES, "Trakt sync") { TraktSync.tick(appContext) }
            every(4, 5, TimeUnit.MINUTES, "Trakt lists") { TraktLists.tick(appContext) }
            try { TraktScrobble.start(appContext) } catch (t: Throwable) { Log.w(TAG, "[Trakt] scrobble: ${t.message}") }
            // Jellyfin languages, automatic subtitles and intro skipping (Settings > Addons & Subtitles)
            try { JellyfinMediaSetup.start(appContext) } catch (t: Throwable) { Log.w(TAG, "[Media setup] ${t.message}") }
            ArrCare.start(appContext, ::isServiceRunning)
            NetworkPolicyEnforcer.start(appContext, this)
            NetworkRecovery.start(appContext, this)
            ExitDiagnostics.install(appContext, this)
            serviceExecutor.execute { LegacyCleanup(appContext, this).removeTunnel() }
            serviceExecutor.execute { LegacyCleanup(appContext, this).removeTorrServer() }
            serviceExecutor.execute { LegacyCleanup(appContext, this).removeAria2() }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to start automation watchers: ${t.message}")
        }
    }

    /** The service builds are ARM64 only: on any other CPU they are marked blocked, so the app says so instead of failing. */
    private fun blockOnUnsupportedCpu() {
        if (Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) }) return
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        services.values.forEach { it.setBlocked(true, "This phone's CPU ($abi) is not supported: the media services need a 64-bit ARM (arm64-v8a) phone.") }
    }

    private fun registerDefaultManifests() {
        val home = TermuxConstants.TERMUX_HOME_DIR
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        fun add(m: ServiceManifest) { services[m.id] = ManagedService(m) }

        // 1. Core: Jellyfin Media Server
        add(ServiceManifest(
            "jellyfin", "Jellyfin Media Server", "Media Server", "12.4.0",
            "High-performance media streaming, transcoding, and library engine.",
            8096, "/health", "/web/index.html",
            File(prefix, "lib/jellyfin").absolutePath, File(prefix, "lib/jellyfin/jellyfin.dll").absolutePath,
            File(home, ".config/jellyfin").absolutePath, File(home, ".local/share/jellyfin").absolutePath,
            File(home, ".local/share/jellyfin/log").absolutePath, ".NET 10.0 ARM64", true, 500, 24,
        ))
        // 2. Automation: Radarr (movies)
        add(ServiceManifest(
            "radarr", "Radarr", "Automation", "6.4.4",
            "Automated movie library manager coordinating grabbers and organizers.",
            7878, "/api/v3/system/status", "/",
            File(home, "services/radarr").absolutePath, File(home, "services/radarr/Radarr.dll").absolutePath,
            File(home, ".config/Radarr").absolutePath, File(home, ".config/Radarr").absolutePath,
            File(home, ".config/Radarr/logs").absolutePath, ".NET 10.0 ARM64", false, 180, 24,
        ))
        // 3. Automation: Sonarr (TV shows)
        add(ServiceManifest(
            "sonarr", "Sonarr", "Automation", "4.0.9",
            "Smart PVR for TV shows, automatically coordinating indexers and clients.",
            8989, "/api/v3/system/status", "/",
            File(home, "services/sonarr").absolutePath, File(home, "services/sonarr/Sonarr.dll").absolutePath,
            File(home, ".config/Sonarr").absolutePath, File(home, ".config/Sonarr").absolutePath,
            File(home, ".config/Sonarr/logs").absolutePath, ".NET 10.0 ARM64", false, 180, 24,
        ))
        // 4. Indexers: Prowlarr
        add(ServiceManifest(
            "prowlarr", "Prowlarr", "Indexers", "1.21.2",
            "Unified indexer proxy manager integrating seamlessly with Sonarr and Radarr.",
            9696, "/api/v1/system/status", "/",
            File(home, "services/prowlarr").absolutePath, File(home, "services/prowlarr/Prowlarr.dll").absolutePath,
            File(home, ".config/Prowlarr").absolutePath, File(home, ".config/Prowlarr").absolutePath,
            File(home, ".config/Prowlarr/logs").absolutePath, ".NET 10.0 ARM64", false, 150, 24,
        ))
        add(downloadManifest(QBit.enabled(appContext)))
    }

    private val switchingDownloader = AtomicBoolean(false)

    /**
     * Switches the download slot. It refuses while the current client still holds any torrent: a running one would
     * lose its task, a finished one may not be imported by Radarr / Sonarr yet. [done] gets the result and, for
     * HAS_DOWNLOADS, (unfinished, total) torrents of the current client.
     */
    internal fun chooseDownloader(qbit: Boolean, done: (DownloadSwitchGuard.Result, Pair<Int, Int>?) -> Unit) {
        if (!switchingDownloader.compareAndSet(false, true)) {
            done(DownloadSwitchGuard.Result.UNAVAILABLE, null)
            return
        }
        fun finish(result: DownloadSwitchGuard.Result, counts: Pair<Int, Int>? = null) {
            switchingDownloader.set(false)
            mainHandler.post { done(result, counts) }
        }
        val service = services.getValue("transmission")
        fun commit(restart: Boolean) {
            val changed = !isPortOccupied(service.manifest.defaultPort) && applyDownloader(qbit)
            if (changed && restart && service.isInstalled) startService(service.id)
            finish(if (changed) DownloadSwitchGuard.Result.READY else DownloadSwitchGuard.Result.UNAVAILABLE)
        }
        try {
            serviceExecutor.execute {
                try {
                    if (service.state.isTransitioning || service.id in pendingStops) {
                        finish(DownloadSwitchGuard.Result.UNAVAILABLE)
                    } else if (service.isRunning || service.isInstalled || isPortOccupied(service.manifest.defaultPort)) {
                        // The current client must answer so its torrents can be counted: start it for a moment if it
                        // is stopped, unless the slot's Wi-Fi only rule forbids that on mobile data (it covers both clients).
                        val wasRunning = service.isRunning
                        if (!wasRunning && !wifiStartAllowedSafe(service.id)) {
                            finish(DownloadSwitchGuard.Result.WIFI_ONLY)
                            return@execute
                        }
                        if (!wasRunning && !waitUntilServiceReady(service.id, 90_000)) {
                            finish(DownloadSwitchGuard.Result.UNAVAILABLE)
                            return@execute
                        }
                        val counts = DownloadMigration.count(appContext)
                        if (counts == null || counts.second > 0) {
                            // Refused: leave the client as it was (stopped again if only the check started it).
                            val result = if (counts == null) DownloadSwitchGuard.Result.UNAVAILABLE else DownloadSwitchGuard.Result.HAS_DOWNLOADS
                            if (wasRunning) finish(result, counts)
                            else stopService(service.id) { finish(result, counts) }
                            return@execute
                        }
                        stopService(service.id) { stopped ->
                            if (stopped is ServiceLifecycleResult.Success) commit(true)
                            else finish(DownloadSwitchGuard.Result.UNAVAILABLE)
                        }
                    } else commit(false)
                } catch (_: Exception) {
                    finish(DownloadSwitchGuard.Result.UNAVAILABLE)
                }
            }
        } catch (_: RejectedExecutionException) {
            finish(DownloadSwitchGuard.Result.UNAVAILABLE)
        }
    }

    /**
     * Keeps the download slot on an installed client: when the selected one is missing and the other one is
     * installed, the slot switches to it. Returns true when it switched.
     */
    fun reconcileDownloader(): Boolean {
        val qbit = QBit.enabled(appContext)
        val selected = if (qbit) QBit.installed() else QBit.transmissionInstalled()
        val other = if (qbit) QBit.transmissionInstalled() else QBit.installed()
        return !selected && other && applyDownloader(!qbit)
    }

    /** Sets the selected client while the slot is stopped (first-run setup). False when it is running. */
    fun selectDownloaderWhileStopped(qbit: Boolean): Boolean = QBit.enabled(appContext) == qbit || applyDownloader(qbit)

    private fun applyDownloader(qbit: Boolean): Boolean {
        val service = services.getValue("transmission")
        synchronized(service) {
            if (qbit && Build.VERSION.SDK_INT < 26) return false
            if (service.state.isTransitioning || service.isRunning || service.id in pendingStops ||
                activeProcesses[service.id]?.isAlive == true) return false
            appContext.getSharedPreferences("fishbowl", 0).edit().putBoolean("qbit", qbit)
                .putBoolean("switch_radarr", true).putBoolean("switch_sonarr", true).apply()
            service.manifest = downloadManifest(qbit)
            serviceExecutor.execute {
                for ((port, id) in Ports.arrs()) {
                    if (isPortOccupied(port)) getServiceApiKey(id)?.let {
                        ArrApi.ensureTransmissionClient(appContext, port, it, id, null)
                        ArrApi.repairIndexerDownloadClients(port, it, null)
                    }
                }
            }
            service.reconcileInstalledState()
            notifyListeners(service.id, service.state)
            return true
        }
    }

    private fun downloadManifest(qbit: Boolean): ServiceManifest {
        val home = TermuxConstants.TERMUX_HOME_DIR
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        // Keep the existing download slot so saved stacks, widgets and automations follow the selection.
        if (qbit) return ServiceManifest(
            "transmission", "qBittorrent", "Downloads", QBit.VERSION,
            "qBittorrent-nox with local Web UI", 9092, "/", "/",
            File(prefix, "bin").absolutePath, File(prefix, "bin/qbittorrent-nox").absolutePath,
            File(home, ".config/qBittorrent").absolutePath, File(home, ".local/share/qBittorrent").absolutePath,
            File(home, ".local/share/qBittorrent/logs").absolutePath, "Static ARM64", false, 80, 26,
        )
        return ServiceManifest(
            "transmission", "Transmission", "Downloads", "4.1.4",
            "Lightweight, headless native BitTorrent download daemon.",
            9091, "/transmission/web/", "/transmission/web/",
            File(prefix, "bin").absolutePath, File(prefix, "bin/transmission-daemon").absolutePath,
            File(home, ".config/transmission-daemon").absolutePath, File(home, "downloads").absolutePath,
            File(home, ".config/transmission-daemon").absolutePath, "Native ARM64 Bionic", false, 50, 24,
        )
    }

    // ── Jellyfin bridge ────────────────────────────────────────────────────────────────────────────────

    private fun bridgeJellyfinController() {
        val jc = JellyfinController.getInstance()
        if (services["jellyfin"] != null) {
            updateJellyfinState(jc.state)
            jc.addListener(object : JellyfinController.Listener {
                override fun onServerChanged(state: JellyfinController.State) = updateJellyfinState(state)
            })
        }
        isBridgeInitialized = true
    }

    private fun updateJellyfinState(state: JellyfinController.State) {
        val jf = services["jellyfin"] ?: return
        val ss: ServiceState
        when (state) {
            JellyfinController.State.RUNNING -> {
                ss = ServiceState.RUNNING
                jf.isHealthy = true
                recordServiceActive("jellyfin", true)
                if (Ports.relink) scheduleAutoWireDebounced(2500)
            }
            JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> {
                ss = ServiceState.STARTING
                recordServiceActive("jellyfin", true)
            }
            JellyfinController.State.STOPPING -> ss = ServiceState.STOPPING
            JellyfinController.State.STOPPED -> {
                ss = ServiceState.STOPPED
                if (isBridgeInitialized) recordServiceActive("jellyfin", false)
            }
            JellyfinController.State.FAILED, JellyfinController.State.CRASHED, JellyfinController.State.CRASH_LOOP -> ss = ServiceState.FAILED
            JellyfinController.State.UNINITIALIZED -> ss = ServiceState.NOT_INSTALLED
        }
        jf.state = ss
        jf.lastError = JellyfinController.getInstance().lastError
        notifyListeners("jellyfin", ss)
    }

    /** Checks whether any background service processes are already running (e.g. from previous runs). */
    fun reconcileRunningServices() {
        serviceExecutor.execute {
            // Clean up zombie background processes holding service ports
            try { reclaimAllZombiePorts() } catch (_: Throwable) {}

            for (ms in services.values) {
                if (ms.manifest.isCore || ms.state.isTransitioning) continue
                ms.reconcileInstalledState()
                if (!ms.isInstalled) continue

                val port = ms.manifest.defaultPort
                if (isPortOccupied(port)) {
                    // Confirm actual HTTP readiness rather than treating port socket binding alone as running
                    if (checkApiReadiness(ms)) {
                        if (ms.isUserStopped || ms.state.isTransitioning) continue
                        ms.state = ServiceState.RUNNING
                        ms.isHealthy = true
                        if (ms.processPid == 0L) {
                            val exePath = ms.manifest.executableOrDllPath
                            if (!exePath.isNullOrEmpty()) {
                                val discoveredPid = findPidByPattern(File(exePath).name)
                                if (discoveredPid > 0) ms.processPid = discoveredPid
                            }
                        }
                        notifyListeners(ms.manifest.id, ServiceState.RUNNING)
                    } else if (ms.state == ServiceState.RUNNING) {
                        // Port is bound but the HTTP API is not responding
                        ms.state = ServiceState.UNHEALTHY
                        ms.isHealthy = false
                        notifyListeners(ms.manifest.id, ServiceState.UNHEALTHY)
                    }
                } else if (ms.state == ServiceState.RUNNING || ms.state == ServiceState.API_READY) {
                    ms.state = ServiceState.STOPPED
                    ms.isHealthy = false
                    notifyListeners(ms.manifest.id, ServiceState.STOPPED)
                }
            }
        }
    }

    override val allServices: List<ManagedService>
        get() = Collections.unmodifiableList(ArrayList(services.values))

    override fun getService(id: String?): ManagedService? = if (id == null) null else services[id]

    override val runningServicesCount: Int get() = services.values.count { it.state == ServiceState.RUNNING }

    fun ensureForegroundServiceActive() {
        try {
            val intent = Intent(appContext, JellyfinServerService::class.java)
            intent.action = "com.medram.aurelserver.KEEP_ALIVE"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appContext.startForegroundService(intent) else appContext.startService(intent)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to start foreground keep-alive service: ${t.message}")
        }
    }

    // ── Start ──────────────────────────────────────────────────────────────────────────────────────────

    override fun startService(id: String) = startService(id, appContext, null)

    fun startService(id: String, ctx: Context?) = startService(id, ctx, null)

    override fun startService(id: String, callback: ServiceLifecycleCallback?) = startService(id, appContext, callback)

    fun startService(id: String, ctx: Context?, callback: ServiceLifecycleCallback?) {
        val ms = services[id]
        if (ms == null) {
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Service not found in registry", null))
            return
        }

        // Per-service "Wi-Fi only": defer the start while the device is on mobile data
        if (!wifiStartAllowedSafe(id)) {
            recordServiceActive(id, true)
            AutomationPrefs.addWifiPaused(appContext, id)
            ms.appendLog("[Wi-Fi only] Mobile data active - start deferred until Wi-Fi is available.")
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Wi-Fi only: waiting for Wi-Fi", null))
            return
        }

        // A foreground service protects the process from Android background kills
        ensureForegroundServiceActive()

        if ("jellyfin".equals(id, ignoreCase = true)) {
            recordServiceActive("jellyfin", true)
            JellyfinController.getInstance().start(ctx ?: appContext)
            callback?.onResult(ServiceLifecycleResult.Success("jellyfin", "Jellyfin start initiated"))
            return
        }

        if (ms.isBlocked) {
            ms.state = ServiceState.BLOCKED
            ms.lastError = ms.blockedReason
            notifyListeners(id, ServiceState.BLOCKED)
            Log.w(TAG, "[ServiceManager] Cannot start ${ms.displayName}: ${ms.blockedReason}")
            callback?.onResult(ServiceLifecycleResult.Failure(id, ms.blockedReason ?: "Blocked", null))
            return
        }

        if (!ms.isEnabled) {
            ms.state = ServiceState.DISABLED
            ms.lastError = "Service is disabled by configuration"
            notifyListeners(id, ServiceState.DISABLED)
            Log.w(TAG, "[ServiceManager] Cannot start ${ms.displayName}: service is disabled")
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Service is disabled by configuration", null))
            return
        }

        synchronized(ms) {
            if (ms.state == ServiceState.STOPPING || id in pendingStops) {
                callback?.onResult(ServiceLifecycleResult.Skipped(id, "Service is stopping"))
                return
            }
            if (ms.isRunning || ms.isStarting) {
                Log.d(TAG, "Service $id is already running or starting. Ignoring redundant start.")
                callback?.onResult(ServiceLifecycleResult.Skipped(id, "Service is already running or starting"))
                return
            }
            // It had stopped for good after repeated crashes, and only a person starts it from there: its tries start over.
            if (ms.state == ServiceState.CRASH_LOOP_PROTECTION) ms.resetCrashCount()
            ms.isUserStopped = false
            ms.state = ServiceState.STARTING
        }

        recordServiceActive(id, true)
        notifyListeners(id, ServiceState.STARTING)
        Log.i(TAG, "[ServiceManager] ${ms.displayName} STARTING")
        ms.appendLog("Starting ${ms.manifest.displayName}...")

        try {
            serviceExecutor.execute launch@{
                fun fail(state: ServiceState, error: String, cause: Throwable? = null) {
                    ms.lastError = error
                    ms.state = state
                    notifyListeners(id, state)
                    callback?.onResult(ServiceLifecycleResult.Failure(id, error, cause))
                }

                if (ms.isUserStopped || ms.state != ServiceState.STARTING) return@launch
                // Storage pre-flight
                var freeStorageMb = 0L
                try {
                    freeStorageMb = android.os.StatFs(TermuxConstants.TERMUX_FILES_DIR.absolutePath).availableBytes / (1024 * 1024)
                } catch (_: Throwable) {}
                if (freeStorageMb < 50) {
                    Log.e(TAG, "[ServiceManager] Cannot start ${ms.displayName}: storage full ($freeStorageMb MB free)")
                    fail(ServiceState.ERROR, "STORAGE_IS_FULL: Free internal storage is $freeStorageMb MB (<50 MB required).")
                    return@launch
                }

                // 1. Verify installation
                if (!ms.isInstalled) {
                    fail(ServiceState.NOT_INSTALLED, "NOT_INSTALLED: Service files not found. Please install the service first.")
                    return@launch
                }

                // Transmission from Termux may need a newer OpenSSL than the bundled runtime has (4.1.5-1 links
                // libssl.so.4): without it the daemon cannot even load and exits at once, again and again.
                if ("transmission".equals(id, ignoreCase = true) && !QBit.enabled(appContext)) {
                    val daemon = File(ms.manifest.executableOrDllPath)
                    val prefix = TermuxConstants.TERMUX_PREFIX_DIR
                    val missing = TermuxPackages.missingOpenSslLibs(daemon, File(prefix, "lib"))
                    if (missing.isNotEmpty()) {
                        ms.appendLog("Installing missing libraries: ${missing.joinToString()}")
                        try {
                            TermuxPackages.ensureOpenSslFor(appContext, daemon, prefix, null)
                        } catch (t: Throwable) {
                            Log.e(TAG, "[ServiceManager] Transmission libraries could not be installed", t)
                            fail(ServiceState.ERROR, "MISSING_LIBRARY: ${missing.joinToString()} could not be downloaded (${t.message}). Check the internet and start again.")
                            return@launch
                        }
                    }
                }

                // 2. Pre-flight: port conflict
                var port = ms.manifest.defaultPort
                if (isPortOccupied(port)) {
                    ms.appendLog("Port $port is already active. Checking health...")
                    if (checkApiReadiness(ms)) {
                        ms.state = ServiceState.RUNNING
                        ms.isHealthy = true
                        ms.resetCrashCount()
                        notifyListeners(id, ServiceState.RUNNING)
                        Log.i(TAG, "[ServiceManager] ${ms.displayName} RUNNING (port already active & healthy)")
                        callback?.onResult(ServiceLifecycleResult.Success(id, ms.displayName + " port already active & healthy"))
                        return@launch
                    }
                }
                if (!PortReclaimer(this).freeForStart(port, id)) {
                    // Another app holds it and cannot be stopped from here: go on with a free port, and say so.
                    val moved = Ports.move(Ports.keyOf(appContext, id))
                    if (moved == null) {
                        fail(ServiceState.ERROR, "PORT_CONFLICT: Port $port is occupied by an external process.")
                        return@launch
                    }
                    port = moved.to
                    Log.w(TAG, "[ServiceManager] ${ms.displayName}: port ${moved.from} is taken by another app, using ${moved.to}")
                    ms.appendLog("Another app uses port ${moved.from}. Going on with port ${moved.to}.")
                }
                val usedPort = port
                // Configuration exists, has the port and is sanitized before the process launches
                ensureServiceConfigSanitized(id)

                try {
                    val home = TermuxConstants.TERMUX_HOME_DIR
                    val prefix = TermuxConstants.TERMUX_PREFIX_DIR
                    val dataDir = File(ms.manifest.dataDir)
                    val configDir = File(ms.manifest.configDir)
                    val logDir = File(ms.manifest.logDir)
                    val tmpDir = File(appContext.cacheDir, "tmp")
                    for (d in arrayOf(dataDir, configDir, logDir, tmpDir)) if (!d.exists()) d.mkdirs()

                    var dotnet = File(prefix, "lib/dotnet/dotnet")
                    if (!dotnet.exists()) dotnet = File(prefix, "bin/dotnet")

                    var target = File(ms.manifest.executableOrDllPath)
                    if (!target.exists() && ms.manifest.installDir != null) {
                        val installDir = File(ms.manifest.installDir)
                        val cap = id.substring(0, 1).uppercase(Locale.ROOT) + id.substring(1)
                        val altCap = File(installDir, "$cap.dll")
                        val altLow = File(installDir, id.lowercase(Locale.ROOT) + ".dll")
                        if (altCap.exists()) {
                            target = altCap
                        } else if (altLow.exists()) {
                            target = altLow
                        } else {
                            findExecutableOrDll(installDir, id)?.let { target = it }
                        }
                    }

                    fun makeExecutable(f: File) {
                        f.setExecutable(true, false)
                        try { android.system.Os.chmod(f.absolutePath, 493) } catch (_: Throwable) {} // 0755
                    }

                    val pb: ProcessBuilder
                    if (target.name.endsWith(".dll")) {
                        // Servarr .NET application (Radarr, Sonarr, Prowlarr)
                        prepareServarrRuntimeConfig(target)
                        if (dotnet.exists()) makeExecutable(dotnet)
                        pb = ProcessBuilder(dotnet.absolutePath, target.absolutePath, "--nobrowser", "--data=" + dataDir.absolutePath)
                    } else if (target.name.endsWith(".js")) {
                        val nodeBin = File(prefix, "bin/node")
                        if (!nodeBin.exists()) {
                            ms.lastError = "NOT_INSTALLED: Node.js runtime not found in ${prefix.absolutePath}/bin"
                            ms.state = ServiceState.NOT_INSTALLED
                            notifyListeners(id, ServiceState.NOT_INSTALLED)
                            return@launch
                        }
                        makeExecutable(nodeBin)
                        pb = ProcessBuilder(nodeBin.absolutePath, target.absolutePath)
                    } else if (target.name.endsWith(".py")) {
                        var pythonBin = File(prefix, "bin/python3")
                        if (!pythonBin.exists()) pythonBin = File(prefix, "bin/python")
                        if (!pythonBin.exists()) {
                            ms.lastError = "NOT_INSTALLED: Python runtime not found in ${prefix.absolutePath}/bin"
                            ms.state = ServiceState.NOT_INSTALLED
                            notifyListeners(id, ServiceState.NOT_INSTALLED)
                            return@launch
                        }
                        makeExecutable(pythonBin)
                        makeExecutable(target)
                        pb = ProcessBuilder(pythonBin.absolutePath, "-u", target.absolutePath, "--port=$usedPort", "--host=127.0.0.1")
                    } else if (id == "transmission" && QBit.enabled(appContext)) {
                        ProcessControl.awaitOldQbit()
                        if (QBit.broken()) {
                            ms.appendLog("Updating qBittorrent to the current build...")
                            try {
                                ServiceInstaller.installQbitBinary(null)
                            } catch (e: Exception) {
                                ms.appendLog("qBittorrent update failed: ${e.message}")
                            }
                        }
                        QBit.configure(appContext, configDir)
                        makeExecutable(target)
                        pb = ProcessBuilder(target.absolutePath, "--confirm-legal-notice", "--webui-port=$usedPort")
                    } else if ("transmission".equals(id, ignoreCase = true)) {
                        // Native BitTorrent daemon
                        sanitizeTransmissionConfig(configDir)
                        if (target.exists()) makeExecutable(target)
                        pb = ProcessBuilder(target.absolutePath, "-f", "-g", configDir.absolutePath)
                    } else {
                        if (target.exists()) makeExecutable(target)
                        pb = ProcessBuilder(target.absolutePath)
                    }

                    val env = pb.environment()
                    env["HOME"] = home.absolutePath
                    env["DOTNET_ROOT"] = File(prefix, "lib/dotnet").absolutePath
                    env["DOTNET_ROLL_FORWARD"] = "Major"
                    env["TMPDIR"] = tmpDir.absolutePath
                    if ("transmission".equals(id, ignoreCase = true)) {
                        env["TRANSMISSION_WEB_HOME"] = File(prefix, "share/transmission/public_html").absolutePath
                    }
                    val trusted = "127.0.0.1/32,::1/128,192.168.0.0/16,10.0.0.0/8,172.16.0.0/12"
                    val arr = id.uppercase(Locale.ROOT)
                    if (id.equals("radarr", true) || id.equals("sonarr", true) || id.equals("prowlarr", true)) {
                        env[arr + "__SERVER__ALLOWEDHOSTS"] = "*"
                        env[arr + "__SERVER__TRUSTEDNETWORKS"] = trusted
                    }
                    env["ASPNETCORE_ALLOWEDHOSTS"] = "*"
                    env["AllowedHosts"] = "*"

                    // Multi-service Android optimization: workstation GC and thread caps against UI lag and OOM kills
                    env["DOTNET_gcServer"] = "0"
                    env["DOTNET_gcConcurrent"] = "1"
                    env["DOTNET_GCHighMemPercent"] = "75"
                    env["DOTNET_ThreadPool_MinThreads"] = "4"
                    env["DOTNET_ThreadPool_MaxThreads"] = "64"
                    env["DOTNET_DefaultStackSize"] = "2097152"
                    env["COMPlus_DefaultStackSize"] = "2097152"
                    env["DOTNET_EnableWriteXorExecute"] = "0"

                    val nativeLibDir = appContext.applicationInfo.nativeLibraryDir
                    val prefixLib = File(prefix, "lib").absolutePath
                    val jfLib = File(prefix, "opt/jellyfin/lib").absolutePath
                    val jfBin = File(prefix, "opt/jellyfin/bin").absolutePath
                    env["LD_LIBRARY_PATH"] = "$jfLib:$prefixLib:$nativeLibDir:${ms.manifest.installDir}"

                    val existingPath = env.getOrDefault("PATH", "")
                    env["PATH"] = File(prefix, "lib/dotnet").absolutePath + ":" + jfBin + ":" + File(prefix, "bin").absolutePath +
                        (if (existingPath.isEmpty()) "" else ":$existingPath")

                    // SSL certificates; an empty OPENSSL_CONF bypasses invalid Termux TLS provider probes that crash Bionic
                    val certFile = File(prefix, "etc/tls/cert.pem")
                    if (certFile.exists()) {
                        env["SSL_CERT_FILE"] = certFile.absolutePath
                        env["SSL_CERT_DIR"] = certFile.parentFile!!.absolutePath
                    }
                    env["OPENSSL_CONF"] = "/dev/null"
                    // Termux's OpenSSL looks for its modules under com.termux
                    env["OPENSSL_MODULES"] = File(prefix, "lib/ossl-modules").absolutePath
                    env["DOTNET_SYSTEM_NET_HTTP_USESOCKETSHTTPHANDLER"] = "1"
                    env["DOTNET_SYSTEM_GLOBALIZATION_PREFER_USER_OVERRIDE"] = "0"
                    if (id == "transmission" && QBit.enabled(appContext)) QBit.environment(env, home, prefix)

                    pb.directory(File(ms.manifest.installDir))
                    pb.redirectErrorStream(true)

                    if (ms.isUserStopped || ms.state != ServiceState.STARTING) return@launch
                    val process = pb.start()
                    val pid = extractPid(process)
                    synchronized(ms) {
                        if (ms.isUserStopped || ms.state != ServiceState.STARTING) {
                            process.destroy()
                            return@launch
                        }
                        ms.processPid = pid
                        activeProcesses[id] = process
                        ms.state = ServiceState.PROCESS_READY
                    }
                    if (pid > 0) {
                        try {
                            android.os.Process.setThreadPriority(pid.toInt(), android.os.Process.THREAD_PRIORITY_BACKGROUND)
                            Log.i(TAG, "[Optimization] Set background thread priority (BACKGROUND) for ${ms.displayName} (PID $pid)")
                        } catch (t: Throwable) {
                            Log.w(TAG, "[Optimization] Could not set thread priority: ${t.message}")
                        }
                    }
                    notifyListeners(id, ServiceState.PROCESS_READY)
                    Log.i(TAG, "[ServiceManager] ${ms.displayName} PROCESS_READY (PID $pid)")
                    ms.appendLog("Process spawned (PID $pid monitoring active)")

                    // Background stream reader (ProcessLog pool with zero silent task loss)
                    try {
                        processLogExecutor.execute {
                            try {
                                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                                    while (true) {
                                        val line = reader.readLine() ?: break
                                        ms.appendLog(line)
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                    } catch (rex: RejectedExecutionException) {
                        Log.e(TAG, "[ProcessLog] Stream reader registration rejected for ${ms.displayName}. Aborting process to avoid pipe deadlock.", rex)
                        try { process.destroyForcibly() } catch (_: Throwable) {}
                        activeProcesses.remove(id)
                        ms.processPid = 0
                        fail(ServiceState.ERROR, "STREAM_REGISTRATION_FAILED: Process log executor saturated. Process aborted to prevent pipe buffer deadlock.", rex)
                        return@launch
                    }

                    // Background exit monitor (guaranteed observation via the primary pool or the fallback supervisor)
                    superviseProcessExit(id, process, ctx)

                    // Socket and API readiness verification
                    serviceExecutor.execute ready@{
                        fun current() = activeProcesses[id] === process && !ms.isUserStopped
                        // Phase 1: TCP socket binding
                        val socketTimeoutMs = 45000L
                        val socketDeadline = System.currentTimeMillis() + socketTimeoutMs
                        var socketOk = false
                        while (System.currentTimeMillis() < socketDeadline && current()) {
                            if (isPortOccupied(usedPort)) { socketOk = true; break }
                            try { Thread.sleep(300) } catch (_: InterruptedException) { break }
                        }
                        if (!current()) return@ready // process died before the socket opened

                        if (!socketOk) {
                            // Still alive: give it a grace period before destroying
                            val liveProc = activeProcesses[id]
                            if (liveProc != null && liveProc.isAlive) {
                                Log.w(TAG, "[ServiceManager] ${ms.displayName} socket still not bound after ${socketTimeoutMs / 1000}s, but process is alive. Granting 45s grace period...")
                                val graceDeadline = System.currentTimeMillis() + 45000L
                                while (System.currentTimeMillis() < graceDeadline && current()) {
                                    if (isPortOccupied(usedPort)) { socketOk = true; break }
                                    try { Thread.sleep(500) } catch (_: InterruptedException) { break }
                                }
                            }
                        }
                        if (!current()) return@ready
                        if (!socketOk) {
                            ms.lastError = "SOCKET_TIMEOUT: Port $usedPort did not bind within timeout window"
                            ms.state = ServiceState.ERROR
                            destroyProcess(id)
                            notifyListeners(id, ServiceState.ERROR)
                            Log.e(TAG, "[ServiceManager] ${ms.displayName} SOCKET_TIMEOUT")
                            return@ready
                        }

                        ms.state = ServiceState.SOCKET_READY
                        notifyListeners(id, ServiceState.SOCKET_READY)
                        Log.i(TAG, "[ServiceManager] ${ms.displayName} SOCKET_READY")
                        ms.appendLog("TCP port $usedPort is open.")

                        // Phase 2: HTTP API readiness
                        val apiTimeoutMs = 45000L
                        val apiDeadline = System.currentTimeMillis() + apiTimeoutMs
                        var apiOk = false
                        while (System.currentTimeMillis() < apiDeadline && current()) {
                            if (checkApiReadiness(ms)) { apiOk = true; break }
                            try { Thread.sleep(400) } catch (_: InterruptedException) { break }
                        }
                        if (!current()) return@ready // process died during the API check

                        if (!apiOk) {
                            ms.lastError = "HTTP_TIMEOUT: Service API did not respond within ${apiTimeoutMs / 1000}s"
                            ms.state = ServiceState.UNHEALTHY
                            notifyListeners(id, ServiceState.UNHEALTHY)
                            Log.w(TAG, "[ServiceManager] ${ms.displayName} HTTP_TIMEOUT (UNHEALTHY)")
                            return@ready
                        }

                        ms.state = ServiceState.API_READY
                        notifyListeners(id, ServiceState.API_READY)
                        Log.i(TAG, "[ServiceManager] ${ms.displayName} API_READY")
                        ms.appendLog("HTTP API verified and ready.")
                        if ("transmission".equals(id, ignoreCase = true)) {
                            if (QBit.enabled(appContext)) runCatching { QBit(appContext).syncFolders() }
                                .onFailure { ms.appendLog("qBittorrent folder sync failed: ${it.message}") }
                            MediaStorageManager.getInstance(appContext)?.setTransmissionSessionLimits(true, 0.0)
                        }

                        // Fully running
                        if (!current()) return@ready
                        ms.state = ServiceState.RUNNING
                        ms.isHealthy = true
                        ms.resetCrashCount()
                        notifyListeners(id, ServiceState.RUNNING)
                        Log.i(TAG, "[ServiceManager] ${ms.displayName} RUNNING")
                        ms.appendLog("Service is running and fully operational.")
                        if ("transmission".equals(id, ignoreCase = true) && QBit.enabled(appContext)) {
                            watchQbitLog(ms) { current() }
                            updateQbit(ms) { current() }
                        }
                        if ("transmission".equals(id, ignoreCase = true) && DownloadMigration.hasPending(appContext)) {
                            Thread({
                                val n = runCatching { DownloadMigration.importPending(appContext) }.getOrDefault(0)
                                if (n > 0) ms.appendLog("Moved $n downloads here. Their files stay in place and are checked first.")
                                if (DownloadMigration.hasPending(appContext)) ms.appendLog("[WARN] Some downloads could not be moved yet; retrying at the next start.")
                            }, "download-move").start()
                        }
                        callback?.onResult(ServiceLifecycleResult.Success(id, ms.displayName + " running and operational"))

                        // The Arr APIs validate the selected client on enable. Retry a pending
                        // switch when either endpoint comes online, even without periodic sync.
                        if (id in listOf("transmission", "radarr", "sonarr")) {
                            val prefs = appContext.getSharedPreferences("fishbowl", 0)
                            for ((arrPort, arr) in Ports.arrs()) {
                                if ((id == "transmission" || id == arr) && prefs.getBoolean("switch_$arr", false)
                                    && isPortOccupied(arrPort) && isPortOccupied(QBit.port(appContext))) {
                                    getServiceApiKey(arr)?.let { key ->
                                        ArrApi.ensureTransmissionClient(appContext, arrPort, key, arr, null)
                                        ArrApi.repairIndexerDownloadClients(arrPort, key, null)
                                    }
                                }
                            }
                        }
                        // Wire the service into the stack in the background
                        try {
                            scheduleAutoWireDebounced(2500)
                        } catch (rex: RejectedExecutionException) {
                            Log.w(TAG, "[ServiceManager] Service wiring deferred under load: ${rex.message}")
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start service $id", e)
                    ms.lastError = "PROCESS_START_FAILED: ${e.message}"
                    ms.state = ServiceState.ERROR
                    notifyListeners(id, ServiceState.ERROR)
                    callback?.onResult(ServiceLifecycleResult.Failure(id, "Failed to start service: ${e.message}", e))
                }
            }
        } catch (rex: RejectedExecutionException) {
            Log.e(TAG, "[ServiceManager] Lifecycle executor rejected start for $id: queue saturated", rex)
            synchronized(ms) {
                ms.state = ServiceState.ERROR
                ms.lastError = "RESOURCE_EXHAUSTED: Lifecycle executor rejected start task under high load."
            }
            notifyListeners(id, ServiceState.ERROR)
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Lifecycle executor rejected start task under high load", rex))
        }
    }

    // ── Stop ───────────────────────────────────────────────────────────────────────────────────────────

    override fun stopService(id: String) = stopService(id, null)

    override fun stopService(id: String, callback: ServiceLifecycleCallback?) {
        restartRequests.remove(id)
        stopInternal(id, callback)
    }

    private fun stopInternal(id: String, callback: ServiceLifecycleCallback?) {
        queuedStarts.remove(id)?.let { batchHandler.removeCallbacks(it) }
        try { NetworkPolicyEnforcer.onStopRequested(appContext, id) } catch (_: Throwable) {}
        recordServiceActive(id, false)
        val ms = services[id]
        if (ms == null) {
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Service not found in registry", null))
            return
        }

        if ("jellyfin".equals(id, ignoreCase = true)) {
            JellyfinController.getInstance().stop()
            callback?.onResult(ServiceLifecycleResult.Success("jellyfin", "Jellyfin stop initiated"))
            return
        }

        val previousState: ServiceState
        synchronized(ms) {
            if (ms.state == ServiceState.STOPPED || ms.state == ServiceState.NOT_INSTALLED) {
                ms.isUserStopped = true
                Log.d(TAG, "Service $id is already stopped. Ignoring redundant stop.")
                callback?.onResult(ServiceLifecycleResult.Skipped(id, "Service is already stopped"))
                return
            }
            if (ms.state == ServiceState.STOPPING || id in pendingStops) {
                Log.d(TAG, "Service $id is already stopping. Ignoring redundant stop.")
                callback?.onResult(ServiceLifecycleResult.Skipped(id, "Service is already stopping"))
                return
            }
            previousState = ms.state
            pendingStops.add(id)
            ms.isUserStopped = true
            ms.resetCrashCount()
            ms.state = ServiceState.STOPPING
        }

        notifyListeners(id, ServiceState.STOPPING)
        Log.i(TAG, "[ServiceManager] ${ms.displayName} STOPPING")
        ms.appendLog("Stopping service...")

        try {
            serviceExecutor.execute {
                try {
                    stopCompanionProcess(id, ms)
                } catch (e: Exception) {
                    ms.lastError = e.message
                    ms.state = ServiceState.ERROR
                    callback?.onResult(ServiceLifecycleResult.Failure(id, "Could not stop service", e))
                    return@execute
                } finally {
                    pendingStops.remove(id)
                    notifyListeners(id, ms.state)
                }
                callback?.onResult(ServiceLifecycleResult.Success(id, ms.displayName + " stopped successfully"))
            }
        } catch (rex: RejectedExecutionException) {
            pendingStops.remove(id)
            synchronized(ms) {
                ms.state = previousState
                ms.isUserStopped = false
                ms.lastError = "RESOURCE_EXHAUSTED: Lifecycle executor rejected stop task under high load."
            }
            notifyListeners(id, ms.state)
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Lifecycle executor rejected stop task under high load", rex))
        }
    }

    private fun stopCompanionProcess(id: String, ms: ManagedService) {
        val p = activeProcesses.remove(id)
        if (p != null) {
            if ("transmission".equals(id, ignoreCase = true)) {
                stopTransmissionGracefully(p, ms)
            } else {
                p.destroy()
                try {
                    var exited = false
                    for (i in 0 until 30) {
                        if (!p.isAlive) { exited = true; break }
                        Thread.sleep(100)
                    }
                    if (!exited) p.destroyForcibly()
                } catch (_: Throwable) {}
            }
        }

        killRecordedPid(ms, withTerm = true)
        check(reclaimPort(ms.manifest.defaultPort, id) || !PortReclaimer.ownRuns(id)) { "Port still occupied after stopping $id" }

        if (ms.state != ServiceState.NOT_INSTALLED) {
            ms.state = ServiceState.STOPPED
        }
        ms.isHealthy = false
        ms.processPid = 0
        ms.appendLog("Service stopped.")
        Log.i(TAG, "[ServiceManager] ${ms.displayName} STOPPED")
        scheduleAutoWireDebounced(1500)
    }

    private fun killRecordedPid(ms: ManagedService, withTerm: Boolean) {
        val recordedPid = ms.processPid
        if (recordedPid > 0 && recordedPid != android.os.Process.myPid().toLong()) {
            try {
                if (withTerm) android.os.Process.sendSignal(recordedPid.toInt(), 15)
                android.os.Process.killProcess(recordedPid.toInt())
                android.os.Process.sendSignal(recordedPid.toInt(), 9)
            } catch (_: Throwable) {}
        }
    }

    fun uninstallService(id: String, onComplete: Runnable?) = uninstallService(id, false, onComplete)

    fun uninstallService(id: String, purgeConfig: Boolean, onComplete: Runnable?) {
        recordServiceActive(id, false)
        serviceExecutor.execute {
            val ms = services[id]
            if (ms == null || ms.manifest.isCore) {
                onComplete?.let { mainHandler.post(it) }
                return@execute
            }

            Log.i(TAG, "[ServiceManager] Uninstalling service: ${ms.displayName} (purgeConfig=$purgeConfig)")
            ms.isUserStopped = true
            ms.resetCrashCount()
            ms.state = ServiceState.STOPPING
            notifyListeners(id, ServiceState.STOPPING)

            // 1. Terminate the running process
            val p = activeProcesses.remove(id)
            if (p != null) {
                try {
                    // The torrents of a download client stay for a later install, so it saves them first.
                    if (id == "transmission" && !purgeConfig) stopTransmissionGracefully(p, ms)
                    p.destroy()
                    for (i in 0 until 15) {
                        if (!p.isAlive) break
                        Thread.sleep(100)
                    }
                    p.destroyForcibly()
                } catch (_: Throwable) {}
            }
            killRecordedPid(ms, withTerm = true)
            try {
                val execPath = ms.manifest.executableOrDllPath
                if (!execPath.isNullOrBlank()) killProcessByPattern(File(execPath).name)
            } catch (_: Throwable) {}

            // Wait for file handles to close
            try { Thread.sleep(300) } catch (_: InterruptedException) {}

            // 2. Eradicate installation and configuration directories
            ServiceFiles.uninstall(ms.manifest, purgeConfig)

            // 3. NOT_INSTALLED definitively
            ms.state = ServiceState.NOT_INSTALLED
            ms.isHealthy = false
            ms.processPid = 0
            ms.isUserStopped = false
            ms.appendLog("Service uninstalled and storage reclaimed.")
            notifyListeners(id, ServiceState.NOT_INSTALLED)
            Log.i(TAG, "[ServiceManager] ${ms.displayName} uninstalled successfully.")

            // The other download client takes over the slot when it is still installed.
            if (id == "transmission") reconcileDownloader()

            // Resynchronize the stack wiring after the removal
            autoWireStack(null)

            onComplete?.let { mainHandler.post(it) }
        }
    }

    // ── Restart ────────────────────────────────────────────────────────────────────────────────────────

    override fun restartService(id: String) = restartService(id, appContext, null)

    fun restartService(id: String, ctx: Context?) = restartService(id, ctx, null)

    override fun restartService(id: String, callback: ServiceLifecycleCallback?) = restartService(id, appContext, callback)

    fun restartService(id: String, ctx: Context?, callback: ServiceLifecycleCallback?) {
        val ms = services[id]
        if (ms == null) {
            callback?.onResult(ServiceLifecycleResult.Failure(id, "Service not found in registry", null))
            return
        }
        Log.i(TAG, "[ServiceManager] Restart requested for ${ms.displayName}")
        val request = Any()
        restartRequests[id] = request
        stopInternal(id, ServiceLifecycleCallback { result ->
            if (result is ServiceLifecycleResult.Failure) {
                restartRequests.remove(id, request)
                callback?.onResult(result)
                return@ServiceLifecycleCallback
            }
            try {
                serviceExecutor.execute {
                    // Longer than a stop may take that began before this restart (ProcessControl.stopTransmissionGracefully).
                    val deadline = android.os.SystemClock.elapsedRealtime() + 45_000L
                    var stopped = false
                    while (android.os.SystemClock.elapsedRealtime() < deadline && restartRequests[id] === request) {
                        val idle = if (ms.manifest.isCore) {
                            JellyfinController.getInstance().state == JellyfinController.State.STOPPED
                        } else {
                            id !in pendingStops && activeProcesses[id]?.isAlive != true
                        }
                        if (idle && (!isPortOccupied(ms.manifest.defaultPort) || !PortReclaimer.ownRuns(id))) {
                            stopped = true
                            break
                        }
                        try {
                            Thread.sleep(150)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                    }
                    mainHandler.post {
                        when {
                            !restartRequests.remove(id, request) ->
                                callback?.onResult(ServiceLifecycleResult.Skipped(id, "Restart superseded"))
                            !stopped ->
                                callback?.onResult(ServiceLifecycleResult.Failure(id, "Shutdown timed out", null))
                            else -> startService(id, ctx, callback)
                        }
                    }
                }
            } catch (rex: RejectedExecutionException) {
                restartRequests.remove(id, request)
                Log.e(TAG, "[ServiceManager] Lifecycle executor rejected restart wait for $id", rex)
                callback?.onResult(ServiceLifecycleResult.Failure(id, "Lifecycle executor rejected restart wait task", rex))
            }
        })
    }

    /** The user gave [id] the free port [port]: it takes it at once, running or stopped by the old one, and is linked again. */
    fun changePort(id: String, port: Int) {
        val ms = services[id] ?: return
        val key = Ports.keyOf(appContext, id)
        if (id == "jellyfin") {
            JellyfinController.getInstance().changePort(appContext, port)
            return
        }
        val wanted = ms.isRunning || ms.isStarting || ms.state in setOf(ServiceState.ERROR, ServiceState.FAILED,
            ServiceState.UNHEALTHY, ServiceState.RECOVERING, ServiceState.CRASH_LOOP_PROTECTION)
        if (!wanted) {
            Ports.set(key, port)
            return
        }
        stopService(id) { result ->
            if (result is ServiceLifecycleResult.Failure) ms.appendLog("The port was not changed: it did not stop.")
            else {
                Ports.set(key, port)
                startService(id)
            }
        }
    }

    override fun isServiceRunning(id: String): Boolean = getService(id)?.isRunning == true

    // ── Exit supervision and crash recovery ──────────────────────────────────────────────────────────────

    fun superviseProcessExit(id: String, process: Process, ctx: Context?) {
        processExitSupervisor.supervise(id, process) { exitCode ->
            // A stop worker may already own this exit, or a replacement may be running.
            if (activeProcesses.remove(id, process)) onProcessExited(id, exitCode, ctx)
        }
    }

    private fun onProcessExited(id: String, exitCode: Int, ctx: Context?) {
        val ms = services[id] ?: return
        ms.appendLog("Process exited with code: $exitCode")
        Log.i(TAG, "[ServiceManager] ${ms.displayName} process exited with code $exitCode")

        if (ms.isUserStopped || ms.state == ServiceState.STOPPING) {
            ms.state = ServiceState.STOPPED
            ms.isHealthy = false
            ms.processPid = 0
            notifyListeners(id, ServiceState.STOPPED)
            Log.i(TAG, "[ServiceManager] ${ms.displayName} STOPPED (intentional)")
            return
        }

        // Keep the process's last words as the error shown in the service's details (why it stopped).
        runCatching {
            val tail = ms.getRecentLogs(6).lines().filter { it.isNotBlank() && !it.contains("Process exited") }.takeLast(4)
            if (tail.isNotEmpty()) ms.lastError = "EXIT $exitCode: " + tail.joinToString("\n")
        }

        // Check storage before auto-restart to prevent endless crash loops on low storage
        var exitStorageMb = 0L
        try {
            exitStorageMb = android.os.StatFs(TermuxConstants.TERMUX_FILES_DIR.absolutePath).availableBytes / (1024 * 1024)
        } catch (_: Throwable) {}
        if (exitStorageMb < 50) {
            ms.lastError = "STORAGE_IS_FULL: Device storage is full ($exitStorageMb MB free). Halting auto-restart."
            ms.state = ServiceState.ERROR
            ms.isHealthy = false
            ms.processPid = 0
            notifyListeners(id, ServiceState.ERROR)
            Log.e(TAG, "[ServiceManager] ${ms.displayName} STORAGE_IS_FULL. Auto-restart halted.")
            return
        }

        ms.recordCrash()
        val crashes = ms.crashCount
        val lastWords = ms.lastError?.takeIf { it.startsWith("EXIT") }?.let { "\nLast output: " + it.substringAfter(": ", it) } ?: ""
        NotificationCenter.post(appContext, NotificationCenter.SERVICE,
            if (crashes > 5) "Service stopped after repeated crashes" else "Service stopped unexpectedly", ms.displayName)
        if (crashes > 5) {
            recordServiceActive(id, false)
            ms.lastError = "CRASH_LOOP_PROTECTION: Repeated failures ($crashes crashes). Auto-restart halted.$lastWords"
            ms.state = ServiceState.CRASH_LOOP_PROTECTION
            ms.isHealthy = false
            ms.processPid = 0
            notifyListeners(id, ServiceState.CRASH_LOOP_PROTECTION)
            Log.e(TAG, "[ServiceManager] ${ms.displayName} CRASH_LOOP_PROTECTION: Halted after $crashes crashes")
        } else {
            // Exponential backoff: 5s, 15s, 30s, 60s, 300s
            val backoffMs = when (crashes) { 1 -> 5000L; 2 -> 15000L; 3 -> 30000L; 4 -> 60000L; else -> 300000L }
            ms.lastError = "RECOVERING: Exited unexpectedly with code $exitCode. Restarting in ${backoffMs / 1000}s (Attempt $crashes/5)"
            ms.state = ServiceState.RECOVERING
            ms.isHealthy = false
            ms.processPid = 0
            notifyListeners(id, ServiceState.RECOVERING)
            Log.w(TAG, "[ServiceManager] ${ms.displayName} crashed (code $exitCode). Auto-restarting in ${backoffMs / 1000}s (attempt $crashes/5)...")
            mainHandler.postDelayed({
                if (!ms.isUserStopped && !ms.isRunning && ms.isEnabled && !ms.isBlocked) {
                    Log.i(TAG, "[ServiceManager] Auto-restarting ${ms.displayName}")
                    startService(id, ctx)
                }
            }, backoffMs)
        }
    }

    fun shutdown() {
        batchHandler.removeCallbacksAndMessages(null)
        queuedStarts.clear()
        serviceExecutor.shutdown()
        processLogExecutor.shutdown()
        processExitSupervisor.shutdown()
        dedupScheduler.shutdown()
    }

    private fun destroyProcess(id: String) {
        val p = activeProcesses.remove(id)
        if (p != null) {
            try {
                p.destroy()
                for (i in 0 until 20) {
                    if (!p.isAlive) break
                    Thread.sleep(100)
                }
                p.destroyForcibly()
            } catch (_: Throwable) {}
        }
        services[id]?.let { killRecordedPid(it, withTerm = false) }
    }

    // ── Process and file helpers (the work itself lives in ProcessControl / ProcessTools / ServiceConfig) ──

    private fun extractPid(p: Process): Long = ProcessControl.pidOf(p)

    fun killProcessByPattern(pattern: String?) = ProcessTools.killByPattern(pattern)

    fun findPidByPattern(pattern: String?): Long = ProcessTools.findPidByPattern(pattern)

    fun reclaimPort(port: Int, serviceId: String?): Boolean = PortReclaimer(this).reclaim(port, serviceId)

    fun reclaimAllZombiePorts(): Int = PortReclaimer(this).reclaimAllZombies()

    private fun stopTransmissionGracefully(p: Process, ms: ManagedService) = ProcessControl.stopTransmissionGracefully(appContext, p, ms)

    fun ensureServiceConfigSanitized(serviceId: String) = ServiceConfig.ensureSanitized(appContext, serviceId)

    fun sanitizeConfigXml(configXml: File) = ServiceConfig.sanitizeConfigXml(configXml)

    private fun prepareServarrRuntimeConfig(dllFile: File) = ServiceConfig.prepareServarrRuntime(appContext, dllFile)

    private fun sanitizeTransmissionConfig(configDir: File) = ServiceConfig.sanitizeTransmission(appContext, configDir)

    private fun findExecutableOrDll(dir: File, id: String): File? = ServiceFiles.findExecutableOrDll(dir, id)

    fun isPortOccupied(port: Int): Boolean = healthMonitor.isPortListening(port, 350)

    fun checkApiReadiness(ms: ManagedService?): Boolean = if (ms == null) false else isServiceHealthy(ms)

    fun checkHealth(healthUrlStr: String): Boolean = healthMonitor.checkEndpoint(healthUrlStr, null, 2500)

    fun assessServiceHealth(id: String): ServiceHealthSnapshot? {
        val ms = services[id] ?: return null
        val port = ms.manifest.defaultPort
        var endpoint = ms.manifest.healthCheckPath
        if (endpoint.isNullOrBlank()) endpoint = "/"
        return healthMonitor.assessHealth(id, port, "http://127.0.0.1:$port$endpoint", getServiceApiKey(id), activeProcesses.containsKey(id))
    }

    fun waitUntilServiceReady(id: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        val ms = services[id] ?: return false
        if (!ms.isRunning && !ms.isStarting) startService(id)
        while (System.currentTimeMillis() < deadline) {
            if (ms.isReady) return true
            if (ms.state == ServiceState.ERROR || ms.state == ServiceState.FAILED) return false
            try {
                Thread.sleep(400)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return ms.isReady
    }

    fun ensureServiceReadyAndGetUrl(serviceId: String, timeoutMs: Long, callback: ServiceReadyCallback) {
        serviceExecutor.execute run@{
            val ms = services[serviceId]
            if (ms == null) {
                mainHandler.post { callback.onError("SERVICE_NOT_FOUND: Unknown service ID '$serviceId'") }
                return@run
            }
            val refused = AtomicReference<String?>() // not installed, waiting for Wi-Fi...: no point in waiting for it
            if (!ms.isRunning && !ms.isStarting) startService(serviceId) { r ->
                if (r is ServiceLifecycleResult.Failure) refused.set(r.reason)
            }

            fun urlFor(port: Int): String {
                val webPath = ms.manifest.webPath ?: "/"
                return "http://127.0.0.1:$port" + (if (webPath == "/") "" else webPath)
            }

            val effectiveTimeout = maxOf(timeoutMs, 60000L)
            val deadline = System.currentTimeMillis() + effectiveTimeout
            while (System.currentTimeMillis() < deadline) {
                val defaultPort = ms.manifest.defaultPort
                if (ms.isReady) {
                    val u = urlFor(defaultPort)
                    mainHandler.post { callback.onReady(u) }
                    return@run
                }
                if ((ms.state == ServiceState.SOCKET_READY || ms.state == ServiceState.UNHEALTHY) && isPortOccupied(defaultPort)) {
                    if (checkApiReadiness(ms)) {
                        ms.state = ServiceState.API_READY
                        val u = urlFor(defaultPort)
                        mainHandler.post { callback.onReady(u) }
                        return@run
                    }
                }
                refused.get()?.let { why ->
                    mainHandler.post { callback.onError(why) }
                    return@run
                }
                if (ms.state == ServiceState.ERROR || ms.state == ServiceState.FAILED || ms.state == ServiceState.CRASH_LOOP_PROTECTION) {
                    val err = ms.lastError ?: "PROCESS_START_FAILED"
                    mainHandler.post { callback.onError(err) }
                    return@run
                }
                if (ms.state == ServiceState.RECOVERING && ms.crashCount >= 2) {
                    val err = ms.lastError ?: "PROCESS_CRASHED (Retry ${ms.crashCount}/5)"
                    mainHandler.post { callback.onError(err) }
                    return@run
                }
                try { Thread.sleep(350) } catch (_: InterruptedException) { break }
            }
            mainHandler.post { callback.onError("STARTUP_TIMEOUT: ${ms.displayName} did not reach API_READY within ${effectiveTimeout / 1000}s") }
        }
    }

    fun addListener(l: ServiceListener) {
        listeners.add(l)
    }

    fun removeListener(l: ServiceListener) {
        listeners.remove(l)
    }

    private fun notifyListeners(serviceId: String, state: ServiceState) {
        mainHandler.post {
            for (l in listeners) {
                try {
                    l.onServiceStateChanged(serviceId, state)
                } catch (t: Throwable) {
                    Log.e(TAG, "Listener error for $serviceId", t)
                }
            }
            AurelWidgetProvider.updateAllWidgets(appContext)
            AurelServicesWidgetProvider.updateAllWidgets(appContext)
        }
    }

    // ── Start all / stop all ────────────────────────────────────────────────────────────────────────────

    fun startAllServices() {
        startService("jellyfin")
        if (isMediaStackEnabled()) startCompanionServices()
    }

    /** Enqueue the actual stops now, so an immediately following restart can observe them. */
    fun stopAllServices() {
        restartRequests.clear()
        clearPersistedActiveServices()
        stopCompanionServices()
    }

    /** Stagger launches without occupying a lifecycle worker that may be needed to stop a process. */
    fun startCompanionServices() {
        batchHandler.removeCallbacksAndMessages(null)
        queuedStarts.clear()
        var delay = 0L
        for (id in companionIds()) {
            val svc = services[id] ?: continue
            if (!svc.isEnabled || svc.isBlocked || !svc.isInstalled || svc.isRunning || svc.isStarting) continue
            val launch = object : Runnable {
                override fun run() {
                    if (!queuedStarts.remove(id, this) || !isMediaStackEnabled()) return
                    if (svc.isEnabled && !svc.isBlocked && svc.isInstalled && !svc.isRunning && !svc.isStarting) {
                        startService(id)
                    }
                }
            }
            queuedStarts[id] = launch
            batchHandler.postDelayed(launch, delay)
            delay += 1500L
        }
        batchHandler.postDelayed({ scheduleAutoWireDebounced(0) }, delay + 2500L)
    }

    fun stopCompanionServices() {
        batchHandler.removeCallbacksAndMessages(null)
        queuedStarts.clear()
        // Transmission first so its graceful shutdown can flush the .resume files.
        for (id in companionIds()) stopService(id)
    }

    /** Restores only the given services in dependency order after an OS kill; never starts one that was not active. */
    fun restoreSpecificServices(serviceIds: Collection<String?>?) {
        if (serviceIds.isNullOrEmpty()) return
        serviceExecutor.execute {
            ensureForegroundServiceActive()
            val targetIds = serviceIds.filterNotNull().map { it.trim().lowercase(Locale.ROOT) }.toSet()
            Log.i(TAG, "[StackPersistence] Selectively restoring services on OS revival: $targetIds")
            if (targetIds.contains("jellyfin")) {
                Log.i(TAG, "[StackPersistence] Restoring Jellyfin core server")
                JellyfinController.getInstance().start(appContext)
                try { Thread.sleep(2000) } catch (_: InterruptedException) {}
            }
            for (id in companionIds()) {
                if (!targetIds.contains(id)) continue
                val svc = services[id]
                if (svc != null && svc.isEnabled && !svc.isBlocked && svc.isInstalled && !svc.isRunning && !svc.isStarting) {
                    Log.i(TAG, "[StackPersistence] Restoring active companion service: ${svc.displayName}")
                    startService(id)
                    try { Thread.sleep(1500) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    /** Companion services to start: Transmission plus the Arr apps. */
    private fun companionIds(): List<String> = listOf("transmission", "prowlarr", "radarr", "sonarr")

    val runningCount: Int get() = services.values.count { it.isRunning }

    val installedCount: Int get() = services.values.count { it.isInstalled }

    // ── Auto-wire engine (sequential, idempotent) ────────────────────────────────────────────────────────

    /** Wires and links one running service: root paths, existing library media, download clients and indexers. */
    fun wireService(serviceId: String, callback: AutoWireCallback?) {
        serviceExecutor.execute {
            val log = StringBuilder()
            try {
                val ok = when {
                    "radarr".equals(serviceId, true) -> wireRadarr(log)
                    "sonarr".equals(serviceId, true) -> wireSonarr(log)
                    "prowlarr".equals(serviceId, true) -> wireProwlarr(log)
                    "transmission".equals(serviceId, true) -> wireTransmission(log)
                    else -> true
                }
                postCallback(callback, ok, log.toString().trim())
            } catch (t: Throwable) {
                Log.e(TAG, "[AutoWire] Error wiring $serviceId", t)
                postCallback(callback, false, "[FAIL] $serviceId auto-wire error: ${t.message}")
            }
        }
    }

    private fun wiring() = StackWiring(appContext, this)

    fun wireRadarr(log: StringBuilder): Boolean = wiring().radarr(log)

    fun wireSonarr(log: StringBuilder): Boolean = wiring().sonarr(log)

    fun wireProwlarr(log: StringBuilder): Boolean = wiring().prowlarr(log)

    fun wireTransmission(log: StringBuilder): Boolean = wiring().transmission(log)

    private fun wireStep(pr: AutoWireProgress?, line: String) {
        if (pr == null) return
        mainHandler.post { try { pr.onStep(line) } catch (_: Throwable) {} }
    }

    fun autoWireStack(callback: AutoWireCallback?) = autoWireStack(callback, null)

    fun autoWireStack(callback: AutoWireCallback?, progress: AutoWireProgress?) {
        // Single flight: starts, stops and the screen all ask for a sync. While one runs, further automatic requests
        // are folded into one follow-up pass instead of piling up and fighting over the same services.
        if (!autoWireRunning.compareAndSet(false, true)) {
            if (callback == null && progress == null) {
                autoWireRerun = true
                return
            }
            // An explicit SYNC STACK while a pass runs: wait for it, then run (on a worker, never the UI thread).
            try {
                serviceExecutor.execute {
                    val end = System.currentTimeMillis() + 180000L
                    while (autoWireRunning.get() && System.currentTimeMillis() < end) {
                        try { Thread.sleep(500) } catch (_: InterruptedException) { return@execute }
                    }
                    autoWireStack(callback, progress)
                }
            } catch (_: RejectedExecutionException) {
                postCallback(callback, false, "The services are being linked already. Try again in a moment.")
            }
            return
        }
        try {
            serviceExecutor.execute {
                try {
                    runAutoWire(callback, progress)
                } finally {
                    autoWireRunning.set(false)
                    if (autoWireRerun) {
                        autoWireRerun = false
                        scheduleAutoWireDebounced(1500)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            autoWireRunning.set(false)
            postCallback(callback, false, "The phone is busy. Try again in a moment.")
        }
    }

    private fun runAutoWire(callback: AutoWireCallback?, progress: AutoWireProgress?) {
        val log = StringBuilder()
        try {
            wireStep(progress, "… Preparing storage folders (movies / series / downloads)")
            MediaStorageManager.getInstance(appContext)?.initializeOnLaunch()

            val wired = ArrayList<String>()
            val failed = ArrayList<String>()
            fun sync(id: String, name: String, port: Int, wire: (StringBuilder) -> Boolean) {
                val s = getService(id)
                if (s != null && s.isInstalled && isPortOccupied(port)) {
                    ensureServiceConfigSanitized(id)
                    wireStep(progress, "… Syncing $name")
                    val from = log.length
                    val ok = try { wire(log) } catch (t: Throwable) {
                        log.append("[FAIL] $name: ${t.message}\n")
                        false
                    }
                    // Show what went wrong (the services' own reason), not only a tick.
                    val problems = log.substring(from).lineSequence().filter { it.startsWith("[FAIL]") }.toList()
                    problems.forEach { wireStep(progress, "✗ " + it.removePrefix("[FAIL]").trim()) }
                    if (ok && problems.isEmpty()) {
                        wired.add(name)
                        wireStep(progress, "✓ $name is linked")
                    } else {
                        failed.add(name)
                        wireStep(progress, "✗ $name is not fully linked")
                    }
                }
            }
            sync("transmission", QBit.name(appContext), QBit.port(appContext)) { wireTransmission(it) }
            sync("radarr", "Radarr", Ports.radarr) { wireRadarr(it) }
            sync("sonarr", "Sonarr", Ports.sonarr) { wireSonarr(it) }
            sync("prowlarr", "Prowlarr", Ports.prowlarr) { wireProwlarr(it) }

            // Shared folders: Transmission's download folders, the Radarr / Sonarr root folders and the Jellyfin
            // libraries are the same folders; Radarr and Sonarr get their own Jellyfin API key and connection.
            wireStep(progress, "… Linking folders and Jellyfin (${QBit.name(appContext)} → Radarr / Sonarr → Jellyfin)")
            StackFolderSync.syncFolders(appContext, log)
            wireStep(progress, "✓ Folders linked: Radarr / Sonarr import from ${QBit.name(appContext)} into Movies / TV, read by Jellyfin")

            // Unified account: only services that are not signed in with it yet are touched.
            if (UnifiedAccount.isConfigured(appContext)) {
                if (UnifiedAccount.hasDue(appContext) && (callback != null || AutomationPrefs.isAccountAutoSync(appContext))) {
                    wireStep(progress, "… Checking the unified account")
                    UnifiedAccount.applyAll(appContext, false, null)
                }
                val total = UnifiedAccount.SERVICES.size
                val ok = UnifiedAccount.SERVICES.count { "ok" == UnifiedAccount.getStatus(appContext, it) }
                wireStep(progress, (if (ok == total) "✓ " else "• ") + "Unified account signed in on $ok / $total services")
            }

            val summary = when {
                failed.isNotEmpty() -> "Not linked: ${failed.joinToString(" · ")}"
                wired.isNotEmpty() -> "Linked: ${wired.joinToString(" · ")}"
                else -> "No service is on, so there was nothing to link."
            }
            // Every service that is installed was there to hear of a changed port.
            if (failed.isEmpty() && services.values.all { it.manifest.isCore || !it.isInstalled || isPortOccupied(it.manifest.defaultPort) } &&
                JellyfinController.getInstance().state == JellyfinController.State.RUNNING) Ports.relink = false
            postCallback(callback, failed.isEmpty(), summary)
        } catch (t: Throwable) {
            Log.e(TAG, "[AutoWire] Error during autoWireStack", t)
            postCallback(callback, false, "The services could not be linked. Try again.")
        }
    }

    @Synchronized
    fun scheduleAutoWireDebounced(delayMs: Long) {
        pendingAutoWireRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingAutoWireRunnable = null
            if (AutomationPrefs.isStackAutoSync(appContext) || Ports.relink) autoWireStack(null, null)
        }
        pendingAutoWireRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    fun scheduleAutoWireDebounced() = scheduleAutoWireDebounced(2000)

    private fun postCallback(cb: AutoWireCallback?, success: Boolean, msg: String) {
        if (cb == null) return
        mainHandler.post { cb.onResult(success, msg) }
    }

    // ── Local API helpers (ArrApi.kt) ────────────────────────────────────────────────────────────────────

    fun readApiKey(configXml: File): String? = ArrApi.readApiKey(configXml)

    fun getServiceApiKey(serviceId: String?): String? = ArrApi.serviceApiKey(serviceId)

    companion object {
        private const val TAG = "MediaServiceManager"
        private const val PREF_ACTIVE_STACK = "fishbowl_active_stack"
        private const val KEY_ACTIVE_SERVICE_IDS = "active_service_ids"

        private var instance: MediaServiceManager? = null
        private val lmkRevivalAttempts: MutableMap<String, Int> = ConcurrentHashMap()

        @JvmStatic
        @Synchronized
        fun getInstance(context: Context?): MediaServiceManager {
            instance?.let { return it }
            val created = MediaServiceManager(context!!.applicationContext)
            instance = created
            return created
        }

        @JvmStatic
        @Synchronized
        fun getInstance(): MediaServiceManager? = instance

        @JvmStatic fun getLmkRevivalAttempts(sid: String): Int = lmkRevivalAttempts[sid] ?: 0

        @JvmStatic fun recordLmkRevivalAttempt(sid: String) { lmkRevivalAttempts[sid] = getLmkRevivalAttempts(sid) + 1 }

        @JvmStatic fun resetLmkRevivalAttempts(sid: String) { lmkRevivalAttempts.remove(sid) }

        @JvmStatic fun deleteRecursive(f: File?): Boolean = ServiceFiles.deleteRecursive(f)

        @JvmStatic fun findPidListeningOnPort(targetPort: Int): Int = ProcessTools.findPidListeningOnPort(targetPort)

        @JvmStatic fun sanitizeConfigXml(configXml: File, unused: Boolean) = ServiceConfig.sanitizeConfigXml(configXml)

        @JvmStatic fun copyFile(src: File, dst: File) {
            try { com.medram.aurelserver.util.Files.copy(src, dst) } catch (_: Throwable) {}
        }

        @JvmStatic fun readTextFile(file: File): String? = com.medram.aurelserver.util.Files.readText(file)

        @JvmStatic fun writeTextFile(file: File, content: String) {
            com.medram.aurelserver.util.Files.writeText(file, content)
        }
    }
}
