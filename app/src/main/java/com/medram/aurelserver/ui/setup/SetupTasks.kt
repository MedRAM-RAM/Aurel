package com.medram.aurelserver.ui.setup

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.install.InstallProgress
import com.medram.aurelserver.install.ServiceInstaller
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.model.ServiceState

/**
 * The long jobs of the first-run setup: installing the companion services, starting everything and signing it in
 * with the account, and the full sync. They live here, outside the screen, so a rebuilt activity (theme, rotation)
 * finds a running job and its progress instead of starting it twice. All state changes happen on the main thread.
 */
object SetupTasks {
    private const val TAG = "SetupTasks"
    private val main = Handler(Looper.getMainLooper())
    private fun ui(r: () -> Unit) { main.post(r) }

    /** The companion services in setup order, with the port each one answers on. */
    val COMPANIONS = listOf("transmission" to 9091, "radarr" to 7878, "sonarr" to 8989, "prowlarr" to 9696)
    const val JELLYFIN_PORT = 8096

    /** Result of a tick in the services step: the new selection and, when it changed others, why. */
    data class Pick(val selected: Set<String>, val reason: String?)

    const val REASON_NEEDS_PROWLARR = "Radarr and Sonarr need Prowlarr and a download client to find and download, so they were selected too."
    const val REASON_GROUP_NEEDS = "Download clients and Prowlarr work only with Radarr and Sonarr, so they were selected together."
    const val REASON_DROP_STACK = "The other services were unselected because they need each other."
    const val REASON_DROP_HELPERS = "Prowlarr and the download clients were unselected because neither Radarr nor Sonarr is selected."

    /** The two download clients: either or both can be picked; only one runs at a time. */
    const val QBITTORRENT = "qbittorrent"
    private val CLIENTS = listOf("transmission", QBITTORRENT)
    private val CORE = listOf("radarr", "sonarr", "prowlarr")

    /**
     * The download services go together. Picking Radarr or Sonarr also picks Prowlarr and a download client
     * (Transmission, unless a client is already picked or installed); picking Prowlarr or a client picks Radarr,
     * Sonarr and Prowlarr. Transmission and qBittorrent can be picked together or alone. Unpicking Prowlarr, or the
     * last download client, unpicks everything. Unpicking Radarr or Sonarr keeps the rest until both are gone, then
     * Prowlarr and the clients go too. Services that are already installed ([installed]) are never added.
     */
    fun pick(selected: Set<String>, id: String, on: Boolean, installed: Set<String>): Pick {
        val out = selected.toMutableSet()
        var reason: String? = null
        if (id !in CORE && id !in CLIENTS) return Pick(if (on) out + id else out - id, null)
        fun hasClient() = CLIENTS.any { it in out || it in installed }
        if (on) {
            out.add(id)
            val arr = id == "radarr" || id == "sonarr"
            val want = if (arr) listOf("prowlarr") else CORE
            val added = want.filter { it !in installed && out.add(it) }.toMutableList()
            if (!hasClient() && out.add("transmission")) added.add("transmission")
            if (added.isNotEmpty()) reason = if (arr) REASON_NEEDS_PROWLARR else REASON_GROUP_NEEDS
        } else {
            out.remove(id)
            if (id == "prowlarr" || (id in CLIENTS && !hasClient())) {
                if ((CORE + CLIENTS).filter { out.remove(it) }.isNotEmpty()) reason = REASON_DROP_STACK
            } else if (id !in CLIENTS && "radarr" !in out && "sonarr" !in out) {
                if ((listOf("prowlarr") + CLIENTS).filter { out.remove(it) }.isNotEmpty()) reason = REASON_DROP_HELPERS
            }
        }
        return Pick(out, reason)
    }

    fun clientInstalled(id: String) =
        if (id == QBITTORRENT) com.medram.aurelserver.services.QBit.installed() else com.medram.aurelserver.services.QBit.transmissionInstalled()

    fun companions(c: Context) = COMPANIONS.mapNotNull { (id, _) -> MediaServiceManager.getInstance(c).getService(id) }

    // ------------------------------------------------------------------ install

    var installRunning by mutableStateOf(false)
        private set
    var installCurrent by mutableStateOf<String?>(null)
        private set
    var installPercent by mutableIntStateOf(0)
        private set
    var installMessage by mutableStateOf("")
        private set
    /** id -> null when it installed, the reason when it failed. */
    val installResults = mutableStateMapOf<String, String?>()
    @Volatile private var installCancel = false

    fun cancelInstall() { installCancel = true }

    fun install(ctx: Context, ids: List<String>) {
        if (installRunning || ids.isEmpty()) return
        val app = ctx.applicationContext
        installRunning = true
        Thread({
            installBlocking(app, ids)
            ui {
                installRunning = false
                installCurrent = null
            }
        }, "setup-install").start()
    }

    /** Installs [ids] one after another on the calling (worker) thread; results land in [installResults]. */
    private fun installBlocking(app: Context, ids: List<String>) {
        installCancel = false
        // qBittorrent alone also gets Transmission as a backup: setup switches to it if qBittorrent cannot start.
        val backup = QBITTORRENT in ids && "transmission" !in ids && !clientInstalled("transmission")
        val all = if (backup) ids + "transmission" else ids
        ui { all.forEach { installResults.remove(it) } }
        val mgr = MediaServiceManager.getInstance(app)
        val clientsDone = HashSet<String>()
        for (id in all) {
            if (installCancel) break
            val client = id == "transmission" || id == QBITTORRENT
            val svc = mgr.getService(if (client) "transmission" else id) ?: continue
            val newlyInstalled = !svc.isInstalled
            ui {
                installCurrent = id
                installPercent = 0
                installMessage = "Preparing…"
            }
            val progress = object : InstallProgress {
                override val isCancelled: Boolean get() = installCancel
                override fun setTitle(title: String) {}
                override fun setMessage(msg: String) = ui { installMessage = msg }
                override fun setProgress(pct: Int) = ui { installPercent = pct.coerceIn(0, 100) }
                override fun setStep(stepDescription: String?, stats: String?) =
                    ui { if (!stepDescription.isNullOrEmpty()) installMessage = stepDescription }
                override fun updateDownloadProgress(stepDescription: String?, currentBytes: Long, totalBytes: Long, speedKbps: Double) = ui {
                    if (!stepDescription.isNullOrEmpty()) installMessage = stepDescription
                    if (totalBytes > 0) installPercent = (currentBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
                }
            }
            val error: String? = try {
                if (client) {
                    val qbit = id == QBITTORRENT
                    ServiceInstaller.installClient(app, qbit, progress)
                    if (clientInstalled(id)) null.also { clientsDone.add(id) } else "Not installed"
                } else {
                    ServiceInstaller.install(app, svc, progress)
                    svc.reconcileInstalledState()
                    if (svc.isInstalled) null else "Not installed"
                }
            } catch (t: Throwable) {
                ServiceInstaller.cleanupPartial(app, id)
                svc.reconcileInstalledState()
                if (installCancel || t is InterruptedException) "Cancelled" else (t.message ?: t.javaClass.simpleName)
            }
            if (error != null) Log.w(TAG, "install $id: $error")
            if (error == null && newlyInstalled && id in listOf("radarr", "sonarr") &&
                !SetupState.isDone(app) && !SetupState.wasRestored(app)) {
                app.getSharedPreferences("fresh_quality_setup", Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()
            }
            ui { installResults[id] = error }
        }
        // The slot runs the client picked alone (the backup does not count); with both picked it stays on
        // Transmission (switch in Settings).
        if (clientsDone.isNotEmpty()) mgr.selectDownloaderWhileStopped(QBITTORRENT in clientsDone && "transmission" !in ids)
        mgr.reconcileDownloader()
        mgr.getService("transmission")?.reconcileInstalledState()
    }

    // ------------------------------------------------------------------ start + account

    enum class Phase { IDLE, STARTING, APPLYING, DONE }

    var accountPhase by mutableStateOf(Phase.IDLE)
        private set
    /** Bumped whenever a service reports its account status. */
    var accountTick by mutableIntStateOf(0)
        private set
    /** id -> answering on its port. */
    val serviceUp = mutableStateMapOf<String, Boolean>()

    /** Ids (Jellyfin first) that the setup waits for: Jellyfin and every installed companion. */
    fun startTargets(c: Context): List<Pair<String, Int>> =
        listOf("jellyfin" to JELLYFIN_PORT) + COMPANIONS.map { (id, port) -> id to (MediaServiceManager.getInstance(c).getService(id)?.manifest?.defaultPort ?: port) }.filter { (id, _) -> MediaServiceManager.getInstance(c).getService(id)?.isInstalled == true }

    /** Blocking: waits until every target answers or [timeoutMs] passes. Updates [serviceUp] as they come up. */
    private fun waitForServices(app: Context, timeoutMs: Long): Boolean {
        val mgr = MediaServiceManager.getInstance(app)
        val start = System.currentTimeMillis()
        val end = start + timeoutMs
        val gaveUp = setOf(ServiceState.ERROR, ServiceState.FAILED, ServiceState.CRASH_LOOP_PROTECTION, ServiceState.NOT_INSTALLED)
        var triedBackup = false
        while (true) {
            var all = true
            // After a short grace (queued starts), a service that ended in an error is not waited for.
            val graceOver = System.currentTimeMillis() - start > 20_000L
            for ((id, port) in startTargets(app)) { // re-read: a switch to the backup client changes the port
                val up = mgr.isPortOccupied(port)
                ui { serviceUp[id] = up }
                val failed = !up && graceOver && id != "jellyfin" && mgr.getService(id)?.state in gaveUp
                if (failed && id == "transmission" && !triedBackup && switchToBackupClient(app)) {
                    triedBackup = true
                    all = false
                    continue
                }
                if (!up && !failed) all = false
            }
            if (all) return true
            if (System.currentTimeMillis() > end) return false
            try { Thread.sleep(2000) } catch (_: InterruptedException) { return false }
        }
    }

    /**
     * qBittorrent did not start: run Transmission in the download slot instead, so the setup goes on with a working
     * client. Only on a fresh setup (no torrents yet); qBittorrent stays installed and can be chosen in Settings.
     */
    private fun switchToBackupClient(app: Context): Boolean {
        if (!com.medram.aurelserver.services.QBit.enabled(app) || !clientInstalled("transmission") ||
            SetupState.isDone(app) || SetupState.wasRestored(app)) return false
        val mgr = MediaServiceManager.getInstance(app)
        if (!mgr.selectDownloaderWhileStopped(false)) return false
        Log.w(TAG, "qBittorrent did not start; using Transmission")
        mgr.getService("transmission")?.appendLog("qBittorrent did not start, so Transmission runs instead.")
        mgr.startService("transmission")
        return true
    }

    /**
     * Starts everything ([startAll] is called on the main thread and starts Jellyfin and the companions), waits for
     * them, then signs every running service in with the saved account. Services still busy creating their API key
     * are retried for a short while.
     */
    fun startAndApplyAccount(ctx: Context, startAll: () -> Unit) {
        if (accountPhase == Phase.STARTING || accountPhase == Phase.APPLYING) return
        val app = ctx.applicationContext
        accountPhase = Phase.STARTING
        serviceUp.clear()
        startAll()
        Thread({ applyAccountBlocking(app) }, "setup-account").start()
    }

    /** Waits for the started services, then signs them in with the saved account (worker thread). */
    private fun applyAccountBlocking(app: Context) {
        waitForServices(app, 240_000L)
        if (UnifiedAccount.isConfigured(app)) {
            ui { accountPhase = Phase.APPLYING }
            val cb = UnifiedAccount.Progress { _, _, _ -> ui { accountTick++ } }
            try {
                UnifiedAccount.applyAll(app, true, cb)
                var tries = 0
                while (tries < 8 && pendingRunning(app)) {
                    Thread.sleep(8000)
                    UnifiedAccount.applyAll(app, false, cb)
                    tries++
                }
            } catch (t: Throwable) {
                Log.w(TAG, "account apply: " + t.message)
            }
        }
        ui {
            accountPhase = Phase.DONE
            accountTick++
        }
    }

    /** A service that runs but has not taken the account yet (usually: its API key is not written yet). */
    private fun pendingRunning(app: Context): Boolean {
        val mgr = MediaServiceManager.getInstance(app)
        return startTargets(app).any { (id, port) -> "pending" == UnifiedAccount.getStatus(app, id) && mgr.isPortOccupied(port) }
    }

    fun resetAccountPhase() {
        if (accountPhase == Phase.DONE) accountPhase = Phase.IDLE
    }

    // ------------------------------------------------------------------ full sync

    var syncRunning by mutableStateOf(false)
        private set
    var syncWaiting by mutableStateOf(false)
        private set
    val syncLines = mutableStateListOf<String>()
    var syncResult by mutableStateOf<Pair<Boolean, String>?>(null)
        private set

    /** Starts the services when needed, waits for them, then runs the full sync with live steps. */
    fun runSync(ctx: Context, startAll: () -> Unit) {
        if (syncRunning) return
        val app = ctx.applicationContext
        val freshServices = if (!SetupState.isDone(app) && !SetupState.wasRestored(app)) {
            val pending = app.getSharedPreferences("fresh_quality_setup", Context.MODE_PRIVATE)
            listOf("radarr", "sonarr").filter { pending.getBoolean(it, false) }
        } else emptyList()
        syncRunning = true
        syncWaiting = true
        syncResult = null
        syncLines.clear()
        startAll()
        Thread({
            waitForServices(app, 240_000L)
            for (service in freshServices) {
                try {
                    if (DownloadQuality.applyForFreshInstall(app, service)) {
                        ui { syncLines.add("${service.uppercase()}: default download quality applied") }
                    }
                    app.getSharedPreferences("fresh_quality_setup", Context.MODE_PRIVATE).edit().remove(service).apply()
                } catch (error: Exception) {
                    ui { syncLines.add("${service.uppercase()}: could not set default quality: ${error.message}") }
                }
            }
            ui { syncWaiting = false }
            MediaServiceManager.getInstance(app).autoWireStack({ ok, message ->
                ui {
                    syncRunning = false
                    syncResult = ok to message
                }
            }, { line -> ui { syncLines.add(line) } })
        }, "setup-sync").start()
    }

    // ------------------------------------------------------------------ automatic setup

    /** The parts of the automatic setup, in the order they run. */
    enum class Stage { JELLYFIN, SERVICES, ACCOUNT, QUALITY, LINK, SITES }
    enum class StageState { WAITING, RUNNING, DONE, FAILED }

    val stageState = mutableStateMapOf<Stage, StageState>()
    /** What a stage is doing now, or why it failed. */
    val stageNote = mutableStateMapOf<Stage, String>()
    val autoLog = mutableStateListOf<String>()
    var autoRunning by mutableStateOf(false)
        private set
    /** The automatic setup ran to its end in this process (with or without problems). */
    var autoFinished by mutableStateOf(false)
        private set
    /** Jellyfin's download percent while the first stage runs. */
    var jellyfinPercent by mutableIntStateOf(0)
        private set
    /** The progress strip on top of the app was closed by the user. */
    var stripHidden by mutableStateOf(false)
    /** Runs on the main thread when the setup is finished (the activity runs what it held back). */
    @Volatile var onFinished: (() -> Unit)? = null

    val autoHasProblems: Boolean get() = stageState.values.any { it == StageState.FAILED }

    /** 0..100 for the whole setup, from the stage states and the current download. */
    fun autoPercent(): Int {
        if (autoFinished) return 100
        val weights = linkedMapOf(Stage.JELLYFIN to 40, Stage.SERVICES to 35, Stage.ACCOUNT to 10, Stage.QUALITY to 3,
            Stage.LINK to 8, Stage.SITES to 4)
        var done = 0.0
        for ((stage, w) in weights) {
            when (stageState[stage]) {
                StageState.DONE, StageState.FAILED -> done += w
                StageState.RUNNING -> done += w * when (stage) {
                    Stage.JELLYFIN -> jellyfinPercent / 100.0
                    Stage.SERVICES -> {
                        val ids = COMPANIONS.map { it.first }
                        val finished = ids.count { installResults.containsKey(it) }
                        (finished + installPercent / 100.0) / ids.size
                    }
                    else -> 0.3
                }
                else -> {}
            }
        }
        return done.toInt().coerceIn(0, 99)
    }

    private fun set(stage: Stage, state: StageState, note: String? = null) = ui {
        stageState[stage] = state
        if (note != null) stageNote[stage] = note else stageNote.remove(stage)
    }

    private fun log(line: String) = ui { autoLog.add(line) }

    /** Starts a server action of JellyfinServerService from the app context (the activity may be rebuilt). */
    private fun serverAction(app: Context, action: String) {
        val i = android.content.Intent(app, com.medram.aurelserver.JellyfinServerService::class.java).setAction(action)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
        } catch (t: Throwable) {
            Log.w(TAG, "server action $action: ${t.message}")
        }
    }

    private fun startAll(app: Context) {
        serverAction(app, com.medram.aurelserver.JellyfinServerService.ACTION_START_JELLYFIN)
        com.medram.aurelserver.JellyfinController.getInstance().start(app)
        try { MediaServiceManager.getInstance(app).startCompanionServices() } catch (_: Throwable) {}
    }

    /**
     * New installs start by themselves: the server when the app opens and the companion services with it. Set once,
     * at the first setup without a restored backup, so a choice the user made later is never overwritten.
     */
    internal fun applyStartDefaults(app: Context) {
        val p = app.getSharedPreferences("fishbowl", Context.MODE_PRIVATE)
        if (p.getBoolean("setup_defaults_applied", false) || SetupState.wasRestored(app)) return
        p.edit().putBoolean("auto_start_app", true).putBoolean("auto_start", true)
            .putBoolean("auto_start_companions", true).putBoolean("setup_defaults_applied", true).apply()
    }

    /**
     * The whole setup after the welcome screen, on its own thread: Jellyfin, the download services, the account,
     * the download quality, the links between the services and the search sites. Every step skips what is already
     * done, so it can run again after a failure or a restart of the app. The setup is marked done when Jellyfin works.
     */
    fun runAuto(ctx: Context) {
        if (autoRunning) return
        val app = ctx.applicationContext
        autoRunning = true
        autoFinished = false
        stripHidden = false
        autoLog.clear()
        Stage.values().forEach { stageState[it] = StageState.WAITING }
        stageNote.clear()
        Thread({
            try {
                applyStartDefaults(app)
                val jellyfinOk = runJellyfin(app)
                if (jellyfinOk) {
                    runServices(app)
                    runAccount(app)
                    runQuality(app)
                    runLink(app)
                    runSites(app)
                    SetupState.markDone(app)
                    SetupState.setStep(app, SetupStep.DONE)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "automatic setup", t)
                log("✗ ${t.message ?: t.javaClass.simpleName}")
            }
            ui {
                autoRunning = false
                autoFinished = SetupState.isDone(app)
                if (autoFinished) onFinished?.invoke()
            }
        }, "setup-auto").start()
    }

    private fun runJellyfin(app: Context): Boolean {
        val c = com.medram.aurelserver.JellyfinController.getInstance()
        set(Stage.JELLYFIN, StageState.RUNNING)
        if (!com.medram.aurelserver.JellyfinBootstrapper.isInitialized(app)) {
            serverAction(app, com.medram.aurelserver.JellyfinServerService.ACTION_START)
            c.start(app)
            val failedStates = setOf(com.medram.aurelserver.JellyfinController.State.FAILED,
                com.medram.aurelserver.JellyfinController.State.CRASHED, com.medram.aurelserver.JellyfinController.State.CRASH_LOOP)
            val end = System.currentTimeMillis() + 60 * 60_000L
            while (!com.medram.aurelserver.JellyfinBootstrapper.isInitialized(app)) {
                val pct = c.bootstrapProgressPercent
                val msg = c.bootstrapProgressMessage
                ui {
                    jellyfinPercent = pct.coerceIn(0, 100)
                    if (msg.isNotEmpty()) stageNote[Stage.JELLYFIN] = msg
                }
                if (c.state in failedStates || System.currentTimeMillis() > end) {
                    val why = com.medram.aurelserver.JellyfinBootstrapper.getLastError() ?: c.lastError ?: "Installation failed or incomplete."
                    set(Stage.JELLYFIN, StageState.FAILED, why)
                    log("✗ Jellyfin: $why")
                    return false
                }
                Thread.sleep(1000)
            }
        }
        ui { jellyfinPercent = 100 }
        set(Stage.JELLYFIN, StageState.DONE)
        log("✓ Jellyfin installed")
        return true
    }

    private fun runServices(app: Context) {
        set(Stage.SERVICES, StageState.RUNNING)
        val mgr = MediaServiceManager.getInstance(app)
        val todo = COMPANIONS.map { it.first }.filter { id ->
            val svc = mgr.getService(id)
            svc != null && !svc.isBlocked && !(if (id == "transmission") clientInstalled("transmission") else svc.isInstalled)
        }
        ui { installRunning = true }
        try {
            if (todo.isNotEmpty()) installBlocking(app, todo)
        } finally {
            ui {
                installRunning = false
                installCurrent = null
            }
        }
        Thread.sleep(300) // let the posted results land before they are read
        val failed = todo.mapNotNull { id -> installResults[id]?.let { "${names[id] ?: id}: $it" } }
        todo.filter { installResults[it] == null }.forEach { log("✓ ${names[it] ?: it} installed") }
        failed.forEach { log("✗ $it") }
        set(Stage.SERVICES, if (failed.isEmpty()) StageState.DONE else StageState.FAILED, failed.joinToString("\n").ifEmpty { null })
    }

    private fun runAccount(app: Context) {
        set(Stage.ACCOUNT, StageState.RUNNING)
        ui { serviceUp.clear() }
        startAll(app)
        applyAccountBlocking(app)
        val bad = (listOf("jellyfin") + COMPANIONS.map { it.first }).filter { "failed" == UnifiedAccount.getStatus(app, it) }
        val down = startTargets(app).filter { (_, port) -> !MediaServiceManager.getInstance(app).isPortOccupied(port) }.map { it.first }
        val problems = bad.map { "${names[it] ?: it}: " + UnifiedAccount.getMessage(app, it).ifEmpty { "sign-in failed" } } +
            down.map { "${names[it] ?: it}: did not start" }
        problems.forEach { log("✗ $it") }
        if (problems.isEmpty()) log("✓ Services started and signed in")
        set(Stage.ACCOUNT, if (problems.isEmpty()) StageState.DONE else StageState.FAILED, problems.joinToString("\n").ifEmpty { null })
    }

    private fun runQuality(app: Context) {
        set(Stage.QUALITY, StageState.RUNNING)
        val pending = app.getSharedPreferences("fresh_quality_setup", Context.MODE_PRIVATE)
        val errors = ArrayList<String>()
        for (service in listOf("radarr", "sonarr")) {
            if (!pending.getBoolean(service, false)) continue
            try {
                if (DownloadQuality.applyForFreshInstall(app, service)) log("✓ ${names[service]}: download quality set")
                pending.edit().remove(service).apply()
            } catch (e: Exception) {
                errors.add("${names[service]}: ${e.message}")
            }
        }
        errors.forEach { log("✗ $it") }
        set(Stage.QUALITY, if (errors.isEmpty()) StageState.DONE else StageState.FAILED, errors.joinToString("\n").ifEmpty { null })
    }

    private fun runLink(app: Context) {
        set(Stage.LINK, StageState.RUNNING)
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: Pair<Boolean, String>? = null
        MediaServiceManager.getInstance(app).autoWireStack({ ok, message ->
            result = ok to message
            latch.countDown()
        }, { line -> log(line) })
        latch.await(10, java.util.concurrent.TimeUnit.MINUTES)
        val r = result
        ui { syncResult = r }
        set(Stage.LINK, if (r?.first == true) StageState.DONE else StageState.FAILED,
            if (r?.first == true) null else r?.second ?: "The services did not answer in time.")
    }

    /** Every search site of the recommended list, switched on (added even when its first test fails). */
    private fun runSites(app: Context) {
        set(Stage.SITES, StageState.RUNNING)
        val ok = try {
            val presets = com.medram.aurelserver.services.StackPresets.load(app)
            val sel = com.medram.aurelserver.services.StackPresets.Selection().apply {
                presets.indexers.filter { it.recommended }.forEach { indexerIds.add(it.id) }
                forceIndexers = true
            }
            presets.apply(app, sel, com.medram.aurelserver.services.StackPresets.Log { line -> log(line) })
        } catch (t: Throwable) {
            log("✗ ${t.message}")
            false
        }
        set(Stage.SITES, if (ok) StageState.DONE else StageState.FAILED, if (ok) null else "Some search sites could not be added.")
    }

    private val names = mapOf("jellyfin" to "Jellyfin", "transmission" to "Transmission", "radarr" to "Radarr",
        "sonarr" to "Sonarr", "prowlarr" to "Prowlarr", QBITTORRENT to "qBittorrent")
}
