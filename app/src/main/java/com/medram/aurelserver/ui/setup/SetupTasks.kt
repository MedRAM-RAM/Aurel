package com.medram.aurelserver.ui.setup

import com.medram.aurelserver.services.Ports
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
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.install.InstallProgress
import com.medram.aurelserver.install.ServiceInstaller
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.NetworkRecovery
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks

/**
 * The long jobs of the first-run setup: installing the companion services, starting everything and signing it in
 * with the account, and the full sync. They live here, outside the screen, so a rebuilt activity (theme, rotation)
 * finds a running job and its progress instead of starting it twice. All state changes happen on the main thread.
 */
object SetupTasks {
    private const val TAG = "SetupTasks"
    private val main = Handler(Looper.getMainLooper())
    private fun ui(r: () -> Unit) { main.post(r) }

    /** The companion services in setup order. */
    val COMPANIONS = listOf("transmission", "radarr", "sonarr", "prowlarr")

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

    fun companions(c: Context) = COMPANIONS.mapNotNull { id -> MediaServiceManager.getInstance(c).getService(id) }

    // ------------------------------------------------------------------ install

    var installCurrent by mutableStateOf<String?>(null)
        internal set
    var installPercent by mutableIntStateOf(0)
        internal set
    var installMessage by mutableStateOf("")
        private set
    /** id -> null when it installed, the reason when it failed. */
    val installResults = mutableStateMapOf<String, String?>()

    /** How long the setup holds on an offline phone before it tries anyway (a network can work without Android's check). */
    private const val OFFLINE_WAIT_MS = 60_000L
    private const val WAITING_FOR_INTERNET = "Waiting for the internet…"

    /** Holds the setup while the phone is offline, at most [OFFLINE_WAIT_MS]. */
    private fun waitForInternet(app: Context, note: (String) -> Unit) {
        val end = System.currentTimeMillis() + OFFLINE_WAIT_MS
        while (!NetworkRecovery.hasInternet(app) && System.currentTimeMillis() < end) {
            note(WAITING_FOR_INTERNET)
            Thread.sleep(3000)
        }
    }

    /** Runs a download or install step up to three times; time spent offline does not count (see [SetupChecks.retry]). */
    private fun withRetries(app: Context, note: (String) -> Unit, attempt: () -> String?): String? {
        waitForInternet(app, note)
        return SetupChecks.retry(3, 30, { NetworkRecovery.hasInternet(app) }, { waitForInternet(app, note) }, { Thread.sleep(it) }, attempt)
    }

    /** The error with its type when that says more than the text ("timeout" alone does not name a connection error). */
    private fun describe(t: Throwable): String {
        val message = t.message?.takeIf { it.isNotBlank() } ?: return t.javaClass.simpleName
        return if (t is java.io.IOException && t.javaClass != java.io.IOException::class.java) "$message (${t.javaClass.simpleName})" else message
    }

    /** Installs [ids] one after another on the calling (worker) thread; returns each one's error, null when it installed. */
    private fun installBlocking(app: Context, ids: List<String>): Map<String, String?> {
        val results = HashMap<String, String?>()
        // qBittorrent alone also gets Transmission as a backup: setup switches to it if qBittorrent cannot start.
        val backup = QBITTORRENT in ids && "transmission" !in ids && !clientInstalled("transmission")
        val all = if (backup) ids + "transmission" else ids
        ui { all.forEach { installResults.remove(it) } }
        val mgr = MediaServiceManager.getInstance(app)
        val clientsDone = HashSet<String>()
        for (id in all) {
            val client = id == "transmission" || id == QBITTORRENT
            val svc = mgr.getService(if (client) "transmission" else id) ?: continue
            val newlyInstalled = !svc.isInstalled
            ui {
                installCurrent = id
                installPercent = 0
                installMessage = "Preparing…"
            }
            val progress = object : InstallProgress {
                override val isCancelled: Boolean get() = false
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
            val error = withRetries(app, { note -> ui { installMessage = note } }) {
                try {
                    if (client) {
                        ServiceInstaller.installClient(app, id == QBITTORRENT, progress)
                        if (clientInstalled(id)) null.also { clientsDone.add(id) } else "Not installed"
                    } else {
                        ServiceInstaller.install(app, svc, progress)
                        svc.reconcileInstalledState()
                        if (svc.isInstalled) null else "Not installed"
                    }
                } catch (t: Throwable) {
                    ServiceInstaller.cleanupPartial(app, id)
                    svc.reconcileInstalledState()
                    describe(t)
                }
            }
            if (error != null) Log.w(TAG, "install $id: $error")
            if (error == null && newlyInstalled && id in listOf("radarr", "sonarr") && firstRun && !SetupState.wasRestored(app)) {
                app.getSharedPreferences("fresh_quality_setup", Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()
            }
            results[id] = error
            ui { installResults[id] = error?.let { SetupChecks.explain(it) } }
        }
        // The slot runs the client picked alone (the backup does not count); with both picked it stays on
        // Transmission (switch in Settings).
        if (clientsDone.isNotEmpty()) mgr.selectDownloaderWhileStopped(QBITTORRENT in clientsDone && "transmission" !in ids)
        mgr.reconcileDownloader()
        mgr.getService("transmission")?.reconcileInstalledState()
        return results
    }

    // ------------------------------------------------------------------ start + account

    /** Ids (Jellyfin first) that the setup waits for: Jellyfin and every installed companion. */
    fun startTargets(c: Context): List<Pair<String, Int>> =
        listOf("jellyfin" to Ports.jellyfin) + companions(c).filter { it.isInstalled }.map { it.id to it.manifest.defaultPort }

    /** An open port alone can be another app's: Jellyfin counts once the controller knows it as ours. */
    private fun answers(mgr: MediaServiceManager, id: String, port: Int): Boolean =
        if (id == "jellyfin") JellyfinController.getInstance().state == JellyfinController.State.RUNNING else mgr.isPortOccupied(port)

    /** Blocking: waits until every target answers or [timeoutMs] passes. */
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
                val up = answers(mgr, id, port)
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

    /** Waits for the started services, then signs them in with the saved account (worker thread). */
    private fun applyAccountBlocking(app: Context) {
        waitForServices(app, 240_000L)
        if (!UnifiedAccount.isConfigured(app)) return
        try {
            UnifiedAccount.applyAll(app, true, null)
            var tries = 0
            while (tries < 8 && pendingRunning(app)) {
                Thread.sleep(8000)
                UnifiedAccount.applyAll(app, false, null)
                tries++
            }
        } catch (t: Throwable) {
            Log.w(TAG, "account apply: " + t.message)
        }
    }

    /** A service that runs but has not taken the account yet (usually: its API key is not written yet). */
    private fun pendingRunning(app: Context): Boolean {
        val mgr = MediaServiceManager.getInstance(app)
        return startTargets(app).any { (id, port) -> "pending" == UnifiedAccount.getStatus(app, id) && mgr.isPortOccupied(port) }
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
        internal set
    /** The automatic setup ran to its end in this process (with or without problems). */
    var autoFinished by mutableStateOf(false)
        private set
    /** Jellyfin's download percent while the first stage runs. */
    var jellyfinPercent by mutableIntStateOf(0)
        internal set
    /** The progress strip on top of the app was closed by the user. */
    var stripHidden by mutableStateOf(false)
    /** The first setup is running, or the part of it that failed is tried again. */
    @Volatile private var firstRun = false
    /** Why the setup stopped, to go on by itself once that is solved ([canContinue]). */
    @Volatile private var stoppedBy: SetupChecks.Problem? = null
    /** How each stage of the running setup ended, readable from its thread ([stageState] is written later, by the UI thread). */
    private val outcome = java.util.concurrent.ConcurrentHashMap<Stage, StageState>()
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
                StageState.DONE -> done += w
                StageState.FAILED -> if (stage != Stage.JELLYFIN) done += w // the setup goes on after the others only
                StageState.RUNNING -> done += w * when (stage) {
                    Stage.JELLYFIN -> jellyfinPercent / 100.0
                    Stage.SERVICES -> {
                        val ids = COMPANIONS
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

    private fun set(stage: Stage, state: StageState, note: String? = null) {
        outcome[stage] = state
        ui {
            stageState[stage] = state
            if (note != null) stageNote[stage] = note else stageNote.remove(stage)
        }
    }

    private fun log(line: String) = ui { autoLog.add(line) }

    /** Starts a server action of JellyfinServerService from the app context (the activity may be rebuilt). */
    private fun serverAction(app: Context, action: String) {
        val i = android.content.Intent(app, JellyfinServerService::class.java).setAction(action)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
        } catch (t: Throwable) {
            Log.w(TAG, "server action $action: ${t.message}")
        }
    }

    private fun startAll(app: Context) {
        serverAction(app, JellyfinServerService.ACTION_START_JELLYFIN)
        JellyfinController.getInstance().start(app)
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
        com.medram.aurelserver.ui.home.FirstSteps.setWanted(app, true)
    }

    /**
     * The whole setup after the welcome screen, on its own thread: Jellyfin, the download services, the account,
     * the download quality, the links between the services and the search sites. Every step skips what is already
     * done, so it can run again after a failure or a restart of the app. The setup is marked done when Jellyfin works;
     * the other steps that failed are remembered and tried again at the next start of the app ([resume]).
     * [stages] limits a repeat to the steps that need it.
     */
    fun runAuto(ctx: Context, stages: Set<Stage> = Stage.values().toSet()) {
        if (autoRunning) return
        val app = ctx.applicationContext
        autoRunning = true
        autoFinished = false
        stripHidden = false
        autoLog.clear()
        installResults.clear()
        outcome.clear()
        stoppedBy = null
        Stage.values().forEach { stageState[it] = if (it in stages) StageState.WAITING else StageState.DONE }
        stageNote.clear()
        Thread({
            try {
                firstRun = !SetupState.isDone(app) || SetupState.pending(app).isNotEmpty()
                applyStartDefaults(app)
                // Made here because the app starts before the storage permission is given.
                try { com.medram.aurelserver.MediaStorageManager.getInstance(app).ensureFolders() } catch (t: Throwable) { Log.w(TAG, "media folders", t) }
                if (runJellyfin(app)) {
                    fun run(stage: Stage, job: (Context) -> Unit) { if (stage in stages) guarded(app, stage, job) }
                    run(Stage.SERVICES, ::runServices)
                    if (Stage.ACCOUNT !in stages) {
                        startAll(app)
                        waitForServices(app, 180_000L)
                    }
                    run(Stage.ACCOUNT, ::runAccount)
                    run(Stage.QUALITY, ::runQuality)
                    run(Stage.LINK, ::runLink)
                    run(Stage.SITES, ::runSites)
                    SetupState.markDone(app)
                    SetupState.setStep(app, SetupStep.DONE)
                    SetupState.setPending(app, outcome.filterValues { it == StageState.FAILED }.keys.map { it.name }.toSet())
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

    /** An error nobody expected fails its own [stage]; the setup goes on with the next one. */
    private fun guarded(app: Context, stage: Stage, job: (Context) -> Unit) = try {
        job(app)
    } catch (t: Throwable) {
        Log.w(TAG, "setup $stage", t)
        log("✗ ${describe(t)}")
        set(stage, StageState.FAILED, SetupChecks.explain(describe(t)))
    }

    /** "Try again": the steps that failed and what builds on them, or everything when that is not known. */
    fun retryFailed(ctx: Context) {
        val failed = stageState.filterValues { it == StageState.FAILED }.keys.toSet()
        if (failed.isEmpty() || !SetupState.isDone(ctx)) runAuto(ctx) else runAuto(ctx, SetupChecks.stagesToRepeat(failed))
    }

    private const val MAX_RESUMES = 3

    /** The app opened: steps of the finished setup that failed last time are tried again, a few times at most. */
    fun resume(ctx: Context) {
        val app = ctx.applicationContext
        val failed = SetupState.pending(app).mapNotNull { name -> Stage.values().firstOrNull { it.name == name } }.toSet()
        if (autoRunning || autoFinished || failed.isEmpty()) return
        val stackOff = !app.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).getBoolean("media_stack_enabled", true)
        if (stackOff || SetupState.pendingTries(app) >= MAX_RESUMES) {
            SetupState.setPending(app, emptySet())
            return
        }
        SetupState.addPendingTry(app)
        runAuto(app, SetupChecks.stagesToRepeat(failed))
    }

    /** The user closed the strip: what is left is theirs to do, no more tries by itself. */
    fun closeStrip(ctx: Context) {
        stripHidden = true
        SetupState.setPending(ctx.applicationContext, emptySet())
    }

    /** What went wrong, for the feedback dialog: the user reads and edits it before anything is sent. */
    fun problemReport(): String {
        val errors = autoLog.filter { it.startsWith("✗") || "✖" in it || it.startsWith("[FAIL]") }.takeLast(12)
        return "Setup problem\n" + errors.ifEmpty { stageNote.values.toList() }.joinToString("\n")
    }

    /** The first setup stopped, and what stopped it (no space, no internet) is solved now. */
    fun canContinue(ctx: Context): Boolean {
        if (autoRunning || SetupState.isDone(ctx)) return false
        return when (stoppedBy) {
            SetupChecks.Problem.STORAGE -> SetupChecks.freeBytes(ctx) >= SetupChecks.MIN_FREE_BYTES
            SetupChecks.Problem.INTERNET, SetupChecks.Problem.SERVER -> NetworkRecovery.hasInternet(ctx)
            else -> false
        }
    }

    private fun runJellyfin(app: Context): Boolean {
        set(Stage.JELLYFIN, StageState.RUNNING)
        val error = when {
            JellyfinBootstrapper.isInitialized(app) -> null
            !SetupChecks.cpuSupported() -> SetupChecks.CPU_ERROR
            else -> withRetries(app, { note -> ui { stageNote[Stage.JELLYFIN] = note } }) { installJellyfin(app) }
        }
        if (error != null) {
            stoppedBy = SetupChecks.classify(error)
            set(Stage.JELLYFIN, StageState.FAILED, SetupChecks.explain(error))
            log("✗ Jellyfin: $error")
            return false
        }
        ui { jellyfinPercent = 100 }
        set(Stage.JELLYFIN, StageState.DONE)
        log("✓ Jellyfin installed")
        return true
    }

    /** One try at downloading and unpacking Jellyfin; returns why it failed. */
    private fun installJellyfin(app: Context): String? {
        val c = JellyfinController.getInstance()
        serverAction(app, JellyfinServerService.ACTION_START)
        c.start(app)
        val failedStates = setOf(JellyfinController.State.FAILED, JellyfinController.State.CRASHED, JellyfinController.State.CRASH_LOOP)
        val end = System.currentTimeMillis() + 60 * 60_000L
        while (!JellyfinBootstrapper.isInitialized(app)) {
            val pct = c.bootstrapProgressPercent
            val msg = c.bootstrapProgressMessage
            ui {
                jellyfinPercent = pct.coerceIn(0, 100)
                if (msg.isNotEmpty()) stageNote[Stage.JELLYFIN] = msg
            }
            if (c.state in failedStates || System.currentTimeMillis() > end) {
                // The controller repeats the installer's reason, or has its own (the port is taken).
                val own = c.lastError
                val boot = JellyfinBootstrapper.getLastError()
                return if (own != null && (boot == null || boot !in own)) own else boot ?: "Installation failed or incomplete."
            }
            Thread.sleep(1000)
        }
        return null
    }

    private fun runServices(app: Context) {
        set(Stage.SERVICES, StageState.RUNNING)
        val mgr = MediaServiceManager.getInstance(app)
        val todo = COMPANIONS.filter { id ->
            val svc = mgr.getService(id)
            svc != null && !svc.isBlocked && !(if (id == "transmission") clientInstalled("transmission") else svc.isInstalled)
        }
        val results = try {
            if (todo.isNotEmpty()) installBlocking(app, todo) else emptyMap()
        } finally {
            ui { installCurrent = null }
        }
        val failed = todo.mapNotNull { id -> results[id]?.let { "${names[id] ?: id}: $it" } }
        todo.filter { results[it] == null }.forEach { log("✓ ${names[it] ?: it} installed") }
        failed.forEach { log("✗ $it") }
        set(Stage.SERVICES, if (failed.isEmpty()) StageState.DONE else StageState.FAILED, failed.joinToString("\n").ifEmpty { null })
    }

    private fun runAccount(app: Context) {
        set(Stage.ACCOUNT, StageState.RUNNING)
        startAll(app)
        applyAccountBlocking(app)
        val bad = (listOf("jellyfin") + COMPANIONS).filter { "failed" == UnifiedAccount.getStatus(app, it) }
        val down = startTargets(app).filter { (id, port) -> !answers(MediaServiceManager.getInstance(app), id, port) }.map { it.first }
        val problems = bad.map { it to UnifiedAccount.getMessage(app, it).ifEmpty { "The sign-in did not work." } } + down.map { it to "It did not start." }
        problems.forEach { (id, what) -> log("✗ ${names[id] ?: id}: $what") }
        if (problems.isEmpty()) log("✓ Services started and signed in")
        set(Stage.ACCOUNT, if (problems.isEmpty()) StageState.DONE else StageState.FAILED, problems.joinToString("\n") { (id, what) -> named(id, what) }.ifEmpty { null })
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
                log("✗ ${names[service]}: ${e.message}")
                errors.add(named(service, "The quality could not be set. Choose it in Media > Download quality."))
            }
        }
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
        // Sites go down all the time: one that cannot be added now is no reason to call the setup broken.
        val usable = ok || try { com.medram.aurelserver.services.ProwlarrApi.get(app).indexers().length() > 0 } catch (_: Throwable) { false }
        set(Stage.SITES, if (usable) StageState.DONE else StageState.FAILED, if (ok) null else "Some search sites could not be added.")
    }

    /** "Movies: It did not start." in the app's language. */
    private fun named(id: String, what: String) = F.tr(ServiceLooks.title(id)) + ": " + F.tr(what)

    private val names = mapOf("jellyfin" to "Jellyfin", "transmission" to "Transmission", "radarr" to "Radarr",
        "sonarr" to "Sonarr", "prowlarr" to "Prowlarr", QBITTORRENT to "qBittorrent")
}
