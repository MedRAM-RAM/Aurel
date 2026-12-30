package com.medram.aurelserver

import com.medram.aurelserver.services.JellyfinIdentity
import com.medram.aurelserver.services.PortReclaimer
import com.medram.aurelserver.services.Ports
import android.content.Context
import android.os.StatFs
import android.util.Log
import com.medram.aurelserver.services.JellyfinSubtitlesPlugin
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.TraktSync
import com.medram.aurelserver.widget.AurelWidgetProvider
import com.termux.BuildConfig
import com.termux.shared.termux.TermuxConstants
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.FileReader
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single-process Jellyfin server controller.
 *
 *  - Duplicate-start protection: only one dotnet process ever
 *  - State machine: UNINITIALIZED→INITIALIZING→STARTING→RUNNING→STOPPING→STOPPED / FAILED / CRASHED / CRASH_LOOP
 *  - Health check = sole RUNNING signal; polling stops once healthy
 *  - Crash vs. normal-stop differentiation; recovery: max 3 auto-retries, then CRASH_LOOP
 *  - STOP kills the process tree (Jellyfin + child FFmpeg); port-conflict pre-check
 *  - Persistent Jellyfin data separated from the replaceable runtime via --datadir
 *  - No leaked executors on re-launch; timestamped logging; clearDisplayedLogs only clears the UI buffer
 *  - All ProcessBuilder, no shell invocation
 */
class JellyfinController private constructor() {

    enum class State { UNINITIALIZED, INITIALIZING, STARTING, RUNNING, STOPPING, STOPPED, FAILED, CRASHED, CRASH_LOOP }

    enum class StartupStage { NONE, STARTING_RUNTIME, LAUNCHING_SERVER, WAITING_FOR_SERVER, CHECKING_READINESS, READY, FAILED }

    interface Listener {
        fun onServerChanged(state: State)
        fun onBootstrapProgress(message: String?, percent: Int) {}
    }

    interface LogListener { fun onLogAppended() }

    class KillEvent(
        @JvmField val timestamp: Long,
        @JvmField val reason: String,
        @JvmField val exitCode: Int,
        @JvmField val uptimeSeconds: Long,
        @JvmField val freeStorageMb: Long,
        @JvmField val freeRamMb: Long,
    ) {
        fun toFormattedString(): String {
            val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            return df.format(Date(timestamp)) + " | " + reason +
                (if (exitCode != 0) " (Exit $exitCode)" else "") +
                " | Uptime: ${uptimeSeconds}s | Free Disk: $freeStorageMb MB | Free RAM: $freeRamMb MB"
        }
    }

    class ServerHealth(
        @JvmField val isHealthy: Boolean,
        @JvmField val status: String,
        @JvmField val uptimeSeconds: Long,
        @JvmField val totalRamMb: Long,
        @JvmField val usedRamMb: Long,
        @JvmField val ramUsagePercent: Int,
        @JvmField val storageFreeMb: Long,
        @JvmField val storageTotalMb: Long,
        @JvmField val isTranscodingActive: Boolean,
        @JvmField val activeTranscodeCount: Int,
    )

    class TranscodeStatus(
        @JvmField val isActive: Boolean,
        @JvmField val activeFileCount: Int,
        @JvmField val cacheBytes: Long,
    )

    /** Single-threaded command executor: serializes start/stop/restart. */
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    /** Per-launch workers for output reader + exit monitor. */
    private var processWorkers: ExecutorService? = null

    private var healthCheckExecutor: ScheduledExecutorService? = null
    private var healthCheckFuture: ScheduledFuture<*>? = null

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val logListeners = CopyOnWriteArraySet<LogListener>()
    private val liveLines = ArrayList<String>()
    private val preservedErrors = ArrayList<String>()
    private val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var currentState = State.UNINITIALIZED
    private var currentStage = StartupStage.NONE
    private var jellyfinProcess: Process? = null
    private var stopRequested = false

    @get:Synchronized var lastExitCode: Int? = null
        private set

    @get:Synchronized var lastError: String? = null
        private set

    @get:Synchronized var bootstrapProgressMessage: String = ""
        private set

    @get:Synchronized var bootstrapProgressPercent: Int = 0
        private set

    private val autoRestartCounter = AtomicInteger(0)
    private val healthPollAttempt = AtomicInteger(0)
    private var serverStartTimeMs = 0L
    private var startupStartTimeMs = 0L
    private var listeningStartTimeMs = 0L
    private var stopStartTimeMs = 0L
    private var lastSuccessfulHealthCheckMs = 0L

    @Volatile
    private var appContext: Context? = null

    fun setContext(context: Context?) {
        if (context != null) appContext = context.applicationContext
    }

    // ── Public accessors ───────────────────────────────────────────────────────

    val state: State @Synchronized get() = currentState

    val startupStage: StartupStage @Synchronized get() = currentStage

    val isRunning: Boolean @Synchronized get() = currentState == State.RUNNING

    val isProcessActive: Boolean
        @Synchronized get() = currentState == State.STARTING || currentState == State.RUNNING ||
            currentState == State.STOPPING || (jellyfinProcess?.isAlive == true)

    val logs: String @Synchronized get() = liveLines.joinToString("") { it + "\n" }

    val preservedErrorLogs: String
        @Synchronized get() =
            if (preservedErrors.isEmpty()) "--- No server errors recorded ---"
            else preservedErrors.joinToString("") { it + "\n" }

    val preservedErrorCount: Int @Synchronized get() = preservedErrors.size

    val restartCount: Int @Synchronized get() = autoRestartCounter.get()

    val autoRestartCount: Int get() = autoRestartCounter.get()

    fun getServerStartTimeMs(): Long = synchronized(this) { serverStartTimeMs }

    fun isDiskLogActivelyProgressing(): Boolean {
        try {
            val logDir = File(programDataDir(), "log")
            if (logDir.exists() && logDir.isDirectory) {
                val now = System.currentTimeMillis()
                logDir.listFiles()?.forEach { if (now - it.lastModified() < 15_000L) return true }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    val transcodeStatus: TranscodeStatus
        get() {
            var active = false
            var activeCount = 0
            var totalBytes = 0L
            try {
                val dir = File(TermuxConstants.TERMUX_HOME_DIR, ".cache/jellyfin/transcodes")
                if (dir.exists() && dir.isDirectory) {
                    val now = System.currentTimeMillis()
                    dir.listFiles()?.forEach { f ->
                        totalBytes += f.length()
                        if (now - f.lastModified() < 5000) {
                            active = true
                            activeCount++
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return TranscodeStatus(active, activeCount, totalBytes)
        }

    val isTranscodingActive: Boolean get() = transcodeStatus.isActive

    /** Real-time server health and system resource sampler (lightweight). */
    val serverHealth: ServerHealth
        get() {
            val healthy = isHealthy()
            val st = state
            val status = if (healthy) "Healthy" else if (st == State.RUNNING) "Responding" else st.name
            var uptime = 0L
            val started = getServerStartTimeMs()
            if (started > 0 && (st == State.RUNNING || healthy)) {
                uptime = maxOf(0L, (System.currentTimeMillis() - started) / 1000)
            }
            var totalKb = 0L
            var availKb = 0L
            try {
                BufferedReader(FileReader("/proc/meminfo")).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        if (line.startsWith("MemTotal:")) totalKb = parseMemKb(line)
                        else if (line.startsWith("MemAvailable:")) availKb = parseMemKb(line)
                        if (totalKb > 0 && availKb > 0) break
                    }
                }
            } catch (_: Throwable) {
            }
            val totalMb = totalKb / 1024
            val usedMb = maxOf(0L, (totalKb - availKb) / 1024)
            val percent = if (totalMb > 0) ((usedMb * 100) / totalMb).toInt() else 0
            var freeMb = 0L
            var allMb = 0L
            try {
                val stat = StatFs(TermuxConstants.TERMUX_FILES_DIR.absolutePath)
                freeMb = stat.availableBytes / (1024 * 1024)
                allMb = stat.totalBytes / (1024 * 1024)
            } catch (_: Throwable) {
            }
            val ts = transcodeStatus
            return ServerHealth(healthy, status, uptime, totalMb, usedMb, percent, freeMb, allMb, ts.isActive, ts.activeFileCount)
        }

    /** CLEAR DISPLAY only clears the UI log buffer; the server's own logs on disk are truncated explicitly. */
    @Synchronized
    fun clearDisplayedLogs() {
        liveLines.clear()
        preservedErrors.clear()
        truncateDiskLogs()
        notifyListeners()
        notifyLogListeners()
    }

    @Synchronized
    fun truncateDiskLogs() {
        try {
            val logDir = File(programDataDir(), "log")
            if (logDir.exists() && logDir.isDirectory) {
                logDir.listFiles { _, name -> name.endsWith(".log") }?.forEach { f ->
                    try {
                        FileOutputStream(f).use { }
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun addListener(l: Listener) {
        listeners.add(l)
        l.onServerChanged(state)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun addLogListener(l: LogListener) {
        logListeners.add(l)
    }

    fun removeLogListener(l: LogListener) {
        logListeners.remove(l)
    }

    /**
     * Immediate server state hydration / reconciliation: syncs the internal state with the real process and HTTP
     * endpoint. Runs on the command executor so the UI thread never blocks.
     */
    fun reconcileStateAsync() {
        executor.execute reconcile@{
            synchronized(this) {
                if (currentState == State.STARTING || currentState == State.INITIALIZING) {
                    val elapsed = if (startupStartTimeMs > 0) System.currentTimeMillis() - startupStartTimeMs else 0L
                    val logActive = isDiskLogActivelyProgressing()
                    val processAlive = jellyfinProcess?.isAlive == true
                    if (currentState == State.INITIALIZING) {
                        if (elapsed < MAX_STARTUP_DEADLINE_MS) return@reconcile
                    } else if (currentState == State.STARTING) {
                        if (processAlive && elapsed < MAX_STARTUP_DEADLINE_MS) return@reconcile
                        if (logActive) return@reconcile // database migration or heavy startup still writing logs
                    }
                    appendLogLocked("reconcileStateAsync: Transitional state $currentState stuck beyond deadline (${elapsed / 1000}s, logActive=$logActive). Executing safe recovery.")
                    if (!processAlive) {
                        var code = -1
                        jellyfinProcess?.let { try { code = it.exitValue() } catch (_: Throwable) {} }
                        lastExitCode = code
                        jellyfinProcess = null
                        cancelHealthCheckLocked()
                        setStateLocked(State.FAILED)
                        return@reconcile
                    } else {
                        if (isReady()) {
                            setStateLocked(State.RUNNING)
                            cancelHealthCheckLocked()
                            return@reconcile
                        }
                        jellyfinProcess?.destroyForcibly()
                        jellyfinProcess = null
                        cancelHealthCheckLocked()
                        lastError = "STARTUP TIMEOUT (Process hung in $currentState for ${elapsed / 1000}s)"
                        setStateLocked(State.FAILED)
                        return@reconcile
                    }
                } else if (currentState == State.STOPPING) {
                    val elapsed = if (stopStartTimeMs > 0) System.currentTimeMillis() - stopStartTimeMs else 0L
                    if (elapsed < 15_000L && jellyfinProcess?.isAlive == true) return@reconcile
                    appendLogLocked("reconcileStateAsync: STOPPING stuck beyond deadline. Forcing STOPPED.")
                    jellyfinProcess?.destroyForcibly()
                    jellyfinProcess = null
                    setStateLocked(State.STOPPED)
                    return@reconcile
                }
            }
            if (!JellyfinBootstrapper.isInitialized(null)) {
                synchronized(this) {
                    if (currentState != State.INITIALIZING && currentState != State.STARTING) setStateLocked(State.UNINITIALIZED)
                }
                return@reconcile
            }
            val ready = isReady()
            synchronized(this) {
                if (ready) {
                    if (currentState != State.RUNNING) {
                        appendLogLocked("State reconciled -> HTTP 200 JSON confirmed (SERVER RUNNING)")
                        setStateLocked(State.RUNNING)
                    }
                } else {
                    // Do not mark STOPPED if the process is actually running or starting
                    if (jellyfinProcess?.isAlive == true) {
                        Log.d(TAG, "reconcileStateAsync: process is alive, waiting for HTTP readiness without marking STOPPED")
                        return@reconcile
                    }
                    if (currentState == State.UNINITIALIZED || currentState == State.RUNNING) setStateLocked(State.STOPPED)
                }
            }
        }
    }

    // ── Commands ───────────────────────────────────────────────────────────────

    /** Start with duplicate-process protection. Idempotent. */
    fun start(context: Context?) {
        setContext(context)
        synchronized(this) {
            when (currentState) {
                State.RUNNING -> { appendLogLocked("SERVER ALREADY RUNNING — ignoring duplicate start"); return }
                State.STARTING, State.INITIALIZING -> { appendLogLocked("Server is already starting — ignoring request"); return }
                State.STOPPING -> { appendLogLocked("Server is stopping — ignoring start request"); return }
                State.CRASH_LOOP -> { appendLogLocked("CRASH LOOP DETECTED — use RESET CRASH LOOP first"); return }
                else -> {}
            }
            stopRequested = false
            lastError = null
            startupStartTimeMs = System.currentTimeMillis()
            setStateLocked(State.INITIALIZING)
            appendLogLocked("Initializing Jellyfin runtime")
        }

        executor.execute init@{
            synchronized(this) {
                if (stopRequested || currentState != State.INITIALIZING) return@init
            }
            val ctx = context?.applicationContext ?: appContext
            if (ctx == null) {
                synchronized(this) {
                    lastError = "Cannot initialize runtime without context"
                    appendLogLocked("ERROR: $lastError")
                    setStateLocked(State.FAILED)
                }
                return@init
            }
            val initialized = JellyfinBootstrapper.initializeIfNeeded(ctx, JellyfinBootstrapper.ProgressCallback { msg, pct ->
                synchronized(this) {
                    bootstrapProgressMessage = msg ?: ""
                    bootstrapProgressPercent = pct
                    appendLogLocked("[BOOTSTRAP $pct%] $msg")
                }
                notifyBootstrapProgress(msg, pct)
            })
            if (!initialized) {
                synchronized(this) {
                    val detail = JellyfinBootstrapper.getLastError()
                    lastError = if (!detail.isNullOrEmpty()) "Runtime initialization failed — $detail" else "Runtime initialization failed — bootstrap error"
                    appendLogLocked("ERROR: $lastError")
                    setStateLocked(State.FAILED)
                }
                return@init
            }
            launchServer(appContext)
        }
    }

    /** Reinstall the Jellyfin runtime from scratch without losing media, database, or settings. */
    fun reinstallRuntime(context: Context) {
        setContext(context)
        executor.execute reinstall@{
            stopAndWait()
            waitForPortRelease()
            synchronized(this) {
                lastError = null
                startupStartTimeMs = System.currentTimeMillis()
                setStateLocked(State.INITIALIZING)
                appendLogLocked("Reinstalling Jellyfin runtime from bundled packages...")
            }
            val app = context.applicationContext
            val ok = JellyfinBootstrapper.reinstallRuntime(app, JellyfinBootstrapper.ProgressCallback { msg, pct ->
                synchronized(this) {
                    bootstrapProgressMessage = msg ?: ""
                    bootstrapProgressPercent = pct
                    appendLogLocked("[REINSTALL $pct%] $msg")
                }
                notifyBootstrapProgress(msg, pct)
            })
            if (!ok) {
                synchronized(this) {
                    val detail = JellyfinBootstrapper.getLastError()
                    lastError = if (!detail.isNullOrEmpty()) "Runtime reinstallation failed — $detail" else "Runtime reinstallation failed"
                    appendLogLocked("ERROR: $lastError")
                    setStateLocked(State.FAILED)
                }
                return@reinstall
            }
            launchServer(app)
        }
    }

    /** Restart is stop + start. Idempotent. Resets crash-loop. */
    fun restart(context: Context?) {
        setContext(context)
        executor.execute {
            synchronized(this) {
                if (currentState == State.CRASH_LOOP) {
                    autoRestartCounter.set(0)
                    appendLogLocked("Manual restart — crash loop counter reset")
                }
            }
            stopAndWait()
            waitForPortRelease()
            start(context)
        }
    }

    /** Stop is idempotent. */
    fun stop() {
        executor.execute {
            synchronized(this) { stopRequested = true }
            stopAndWait()
        }
    }

    /** Complete on the controller executor, after stop, backup and port cleanup have all finished. */
    internal fun stopForRestart(onStopped: () -> Unit) {
        executor.execute {
            stopAndWait()
            waitForPortRelease()
            if (!isPortListening(Ports.jellyfin) || !PortReclaimer.ownRuns("jellyfin")) onStopped()
        }
    }

    /** Closes the library, repairs its database and starts it again when it is in order. [onDone] runs off the main thread. */
    fun repairDatabase(context: Context, onDone: (Boolean) -> Unit) {
        setContext(context)
        executor.execute {
            stopAndWait()
            waitForPortRelease()
            val ok = try { BackupRestoreManager.verifyAndHealJellyfinDatabase(context) } catch (_: Throwable) { false }
            if (ok) start(context)
            onDone(ok)
        }
    }

    /** Reset crash-loop state and start. */
    fun resetCrashLoop(context: Context?) {
        setContext(context)
        executor.execute {
            try {
                BackupRestoreManager.verifyAndHealJellyfinDatabase(context ?: appContext)
            } catch (_: Throwable) {
            }
            synchronized(this) {
                if (currentState == State.CRASH_LOOP) {
                    autoRestartCounter.set(0)
                    appendLogLocked("Crash loop manually reset & database verified — ready to start")
                    setStateLocked(State.STOPPED)
                }
            }
            start(context)
        }
    }

    fun setStateForTest(state: State) {
        synchronized(this) { setStateLocked(state) }
    }

    fun incrementAutoRestartCountForTest(): Int = autoRestartCounter.incrementAndGet()

    fun resetAutoRestartCountForTest() {
        autoRestartCounter.set(0)
    }

    // ── Launch ─────────────────────────────────────────────────────────────────

    private fun launchServer(ctx: Context?) {
        val context = ctx ?: appContext
        synchronized(this) {
            if (stopRequested) { setStateLocked(State.STOPPED); return }
            val existing = jellyfinProcess
            if (existing != null && existing.isAlive) {
                if (isReady()) {
                    appendLogLocked("launchServer: Process is already alive and HTTP ready — marking RUNNING")
                    setStateLocked(State.RUNNING)
                    return
                }
                appendLogLocked("launchServer: Terminating previous deadlocked/stale Jellyfin process before launching new instance")
                existing.destroyForcibly()
                jellyfinProcess = null
            } else if (isHealthy()) {
                appendLogLocked("launchServer: Port ${Ports.jellyfin} occupied by external or unmanaged process. Reclaiming port before launch...")
                try { MediaServiceManager.getInstance(context).killProcessByPattern("jellyfin.dll") } catch (_: Throwable) {}
                try { Thread.sleep(600) } catch (_: InterruptedException) {}
                waitForPortRelease()
            }

            // Terminate orphaned zombie processes occupying media service ports
            try { MediaServiceManager.getInstance(context).reclaimAllZombiePorts() } catch (_: Throwable) {}

            // Pre-flight database integrity verification & auto-healing
            try {
                BackupRestoreManager.verifyAndHealJellyfinDatabase(context)
            } catch (t: Throwable) {
                Log.w(TAG, "Pre-flight database healing error: ${t.message}")
            }

            startupStartTimeMs = System.currentTimeMillis()
            listeningStartTimeMs = 0
            setStateLocked(State.STARTING)
        }
        if (!settlePort(context)) return
        synchronized(this) {
            if (stopRequested) { setStateLocked(State.STOPPED); return }
            startupStartTimeMs = System.currentTimeMillis()
            appendLogLocked("Launching Jellyfin server process on port ${Ports.jellyfin}")
        }
        try {
            val freeStorageMb = getAvailableInternalStorageMb()
            if (freeStorageMb < 50) {
                synchronized(this) {
                    lastError = "STORAGE IS FULL ($freeStorageMb MB free). Jellyfin requires at least 150 MB free space to launch. Clear cache or free device space to proceed."
                    appendLogLocked("CRITICAL: $lastError")
                    setStateLocked(State.FAILED)
                }
                recordKillEvent(context, "Storage Full Launch Abort (<50MB free)", 1, 0)
                return
            }

            val prefixDir = TermuxConstants.TERMUX_PREFIX_DIR
            val dotnetBin = File(prefixDir, "lib/dotnet/dotnet")
            val jellyfinDll = File(prefixDir, "lib/jellyfin/jellyfin.dll")
            val ffmpegBin = File(prefixDir, "opt/jellyfin/bin/ffmpeg")
            val dataDir = programDataDir()

            if (!dotnetBin.exists()) throw RuntimeException("dotnet executable not found: ${dotnetBin.absolutePath}")
            if (!jellyfinDll.exists()) throw RuntimeException("jellyfin.dll not found: ${jellyfinDll.absolutePath}")
            if (!ffmpegBin.exists()) throw RuntimeException("ffmpeg not found: ${ffmpegBin.absolutePath}")

            if (!dataDir.exists()) dataDir.mkdirs()
            BackupRestoreManager.autoRestoreJellyfinDatabaseIfNeeded(context)
            JellyfinSubtitlesPlugin.ensureInstalled(context)
            context?.let { TraktSync.removeLegacyPlugin(it) }
            JellyfinBootstrapper.ensureNativeLibrarySymlinks()

            val homeDir = TermuxConstants.TERMUX_HOME_DIR
            val configDir = File(homeDir, ".config/jellyfin")
            val cacheDir = File(homeDir, ".cache/jellyfin")
            val logDir = File(dataDir, "log")
            if (!configDir.exists()) configDir.mkdirs()
            if (!cacheDir.exists()) cacheDir.mkdirs()
            if (!logDir.exists()) logDir.mkdirs()

            synchronized(this) {
                appendLogLocked("dotnet: ${dotnetBin.absolutePath}")
                appendLogLocked("jellyfin.dll: ${jellyfinDll.absolutePath}")
                appendLogLocked("ffmpeg: ${ffmpegBin.absolutePath}")
                appendLogLocked("DATA_DIR: ${dataDir.absolutePath}")
                appendLogLocked("CONFIG_DIR: ${configDir.absolutePath}")
                appendLogLocked("CACHE_DIR: ${cacheDir.absolutePath}")
                appendLogLocked("LOG_DIR: ${logDir.absolutePath}")
            }

            // Direct ProcessBuilder, no shell invocation, explicit arguments
            val pb = ProcessBuilder(
                dotnetBin.absolutePath,
                jellyfinDll.absolutePath,
                "--nonetchange",
                "--ffmpeg", ffmpegBin.absolutePath,
                "--datadir", dataDir.absolutePath,
                "--configdir", configDir.absolutePath,
                "--cachedir", cacheDir.absolutePath,
                "--logdir", logDir.absolutePath,
            )

            val env = pb.environment()
            env["HOME"] = homeDir.absolutePath
            env["DOTNET_ROOT"] = File(prefixDir, "lib/dotnet").absolutePath
            val existingPath = env.getOrDefault("PATH", "")
            env["PATH"] = File(prefixDir, "lib/dotnet").absolutePath +
                ":" + File(prefixDir, "opt/jellyfin/bin").absolutePath +
                ":" + File(prefixDir, "bin").absolutePath +
                (if (existingPath.isEmpty()) "" else ":$existingPath")

            // LD_LIBRARY_PATH: $PREFIX/lib (e_sqlite3, SkiaSharp) and $PREFIX/opt/jellyfin/lib (ffmpeg libraries)
            val libDir = File(prefixDir, "lib").absolutePath
            val ffmpegLibDir = File(prefixDir, "opt/jellyfin/lib").absolutePath
            val existingLd = env.getOrDefault("LD_LIBRARY_PATH", "")
            env["LD_LIBRARY_PATH"] = "$libDir:$ffmpegLibDir" + (if (existingLd.isEmpty()) "" else ":$existingLd")

            // CA bundle for .NET outbound HTTPS (TMDb, OMDb, ...)
            val certFile = File(prefixDir, "etc/tls/cert.pem")
            if (certFile.exists()) {
                env["SSL_CERT_FILE"] = certFile.absolutePath
                env["SSL_CERT_DIR"] = certFile.parentFile!!.absolutePath
            }
            val sslCnf = File(prefixDir, "etc/tls/openssl.cnf")
            env["OPENSSL_CONF"] = if (sslCnf.exists()) sslCnf.absolutePath else "/dev/null"
            env["DOTNET_SYSTEM_NET_HTTP_USESOCKETSHTTPHANDLER"] = "1"
            env["DOTNET_gcServer"] = "0"
            env["DOTNET_gcConcurrent"] = "1"
            env["DOTNET_GCHighMemPercent"] = "80"
            env["DOTNET_ThreadPool_MinThreads"] = "4"
            env["DOTNET_ThreadPool_MaxThreads"] = "48"
            env["DOTNET_DefaultStackSize"] = "2097152"
            env["COMPlus_DefaultStackSize"] = "2097152"
            env["DOTNET_EnableWriteXorExecute"] = "0"
            env["DOTNET_TieredPGO"] = "0"

            // Merge stdout+stderr to prevent a blocked pipe
            pb.redirectErrorStream(true)

            val process = pb.start()
            try {
                val f = process.javaClass.getDeclaredField("pid")
                f.isAccessible = true
                val jfPid = f.getLong(process)
                if (jfPid > 0) android.os.Process.setThreadPriority(jfPid.toInt(), android.os.Process.THREAD_PRIORITY_DEFAULT)
            } catch (_: Throwable) {
            }

            // Clean up previous workers before creating new ones
            shutdownProcessWorkers()
            processWorkers = Executors.newFixedThreadPool(2)

            synchronized(this) { jellyfinProcess = process }

            readOutput(process)
            monitorExit(process, context)
            startHealthCheck(process)
        } catch (e: Exception) {
            synchronized(this) {
                lastError = "Failed to start Jellyfin: ${e.message}"
                appendLogLocked("ERROR: $lastError")
                setStateLocked(State.FAILED)
            }
            Log.e(TAG, "Failed to start Jellyfin process", e)
        }
    }

    // ── Output reader (captures stdout+stderr safely) ──────────────────────────

    private fun readOutput(process: Process) {
        processWorkers?.execute {
            try {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        synchronized(this) { appendLogLocked(line) }
                        if (BuildConfig.DEBUG) Log.d("JellyfinOut", line)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Jellyfin output reader ended: ${e.message}")
            }
        }
    }

    // ── Exit monitor (crash detection & differentiation) ───────────────────────

    private fun monitorExit(process: Process, ctx: Context?) {
        processWorkers?.execute monitor@{
            try {
                val exitCode = process.waitFor()
                synchronized(this) {
                    if (process !== jellyfinProcess) return@monitor // stale
                    lastExitCode = exitCode
                    jellyfinProcess = null
                    cancelHealthCheckLocked()

                    val uptime = if (serverStartTimeMs > 0) (System.currentTimeMillis() - serverStartTimeMs) / 1000 else 0L

                    if (stopRequested) {
                        if (exitCode == 137 || exitCode == 143) {
                            appendLogLocked("Jellyfin force-killed upon user stop request (exit $exitCode)")
                            setStateLocked(State.STOPPED)
                            recordKillEvent(ctx, "Manual Force-Stop (destroyForcibly / exit $exitCode)", exitCode, uptime)
                        } else {
                            appendLogLocked("Jellyfin stopped normally (exit $exitCode)")
                            setStateLocked(State.STOPPED)
                            recordKillEvent(ctx, "Manual Stop by User (exit $exitCode)", exitCode, uptime)
                        }
                    } else {
                        val freeMb = getAvailableInternalStorageMb()
                        var diskFull = freeMb < 50
                        val diskLog = diskLogs.lowercase(Locale.ROOT)
                        if (diskLog.contains("database or disk is full") || diskLog.contains("sqlite_full") ||
                            diskLog.contains("no space left") || diskLog.contains("not enough space") || diskLog.contains("enospc")
                        ) {
                            diskFull = true
                        }
                        if (diskFull) {
                            lastError = "STORAGE IS FULL — Device internal storage is full ($freeMb MB free). SQLite database or disk is full."
                            appendLogLocked("CRITICAL: $lastError")
                            setStateLocked(State.FAILED)
                            recordKillEvent(ctx, "Storage Full (SQLite ENOSPC)", exitCode, uptime)
                        } else if (exitCode == 137 || exitCode == 143) {
                            lastError = "PROCESS KILLED BY OS (exit $exitCode - SIGKILL/LMK)"
                            appendLogLocked("ERROR: $lastError")
                            setStateLocked(State.CRASHED)
                            recordKillEvent(ctx, "Killed by Android OS (Low Memory Killer)", exitCode, uptime)
                        } else if (currentState == State.STARTING) {
                            lastError = "JELLYFIN FAILED TO START (exit $exitCode)"
                            appendLogLocked("ERROR: $lastError")
                            setStateLocked(State.FAILED)
                            recordKillEvent(ctx, "Startup Sequence Failure", exitCode, uptime)
                        } else {
                            lastError = "JELLYFIN CRASHED (exit $exitCode)"
                            appendLogLocked("ERROR: $lastError")
                            setStateLocked(State.CRASHED)
                            recordKillEvent(ctx, "Process Crash", exitCode, uptime)
                        }
                    }
                }
                // Crash recovery outside the lock
                if (!stopRequested) handleCrashRecovery(ctx)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    // ── Health check (sole RUNNING signal; stops polling once healthy) ─────────

    @Synchronized
    private fun startHealthCheck(process: Process) {
        cancelHealthCheckLocked()
        healthPollAttempt.set(0)
        listeningStartTimeMs = 0
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        healthCheckExecutor = scheduler
        val ctx = appContext
        healthCheckFuture = scheduler.scheduleAtFixedRate(Runnable poll@{
            val ready = isReady()
            val listening = isPortListening(Ports.jellyfin)
            val attempt = healthPollAttempt.incrementAndGet()
            synchronized(this) {
                if (process !== jellyfinProcess || stopRequested) return@poll

                // 1. Process termination during the startup sequence
                if (!process.isAlive) {
                    var exitCode = -1
                    try { exitCode = process.exitValue() } catch (_: Throwable) {}
                    lastExitCode = exitCode
                    jellyfinProcess = null
                    cancelHealthCheckLocked()
                    appendLogLocked("Jellyfin process terminated unexpectedly during startup (exit $exitCode)")
                    if (exitCode == 137 || exitCode == 143) {
                        lastError = "PROCESS KILLED BY OS (exit $exitCode - LMK)"
                        setStateLocked(State.CRASHED)
                    } else {
                        lastError = "JELLYFIN FAILED TO START (exit $exitCode)"
                        setStateLocked(State.FAILED)
                    }
                    recordKillEvent(ctx, "Startup Sequence Process Exit", exitCode, 0)
                    handleCrashRecovery(ctx)
                    return@poll
                }

                // 2. HTTP readiness (HTTP 200 on /system/info/public)
                if (ready && currentState == State.STARTING) {
                    lastSuccessfulHealthCheckMs = System.currentTimeMillis()
                    autoRestartCounter.set(0) // a successful start resets the crash counter
                    appendLogLocked("Public System Info -> HTTP 200 JSON - server is RUNNING (READY)")
                    setStateLocked(State.RUNNING)
                    cancelHealthCheckLocked() // stop polling once healthy
                    return@poll
                } else if (currentState == State.STARTING) {
                    if (listening) {
                        if (listeningStartTimeMs == 0L) listeningStartTimeMs = System.currentTimeMillis()
                        currentStage = StartupStage.CHECKING_READINESS
                        val listeningElapsed = System.currentTimeMillis() - listeningStartTimeMs
                        val logProgressing = isDiskLogActivelyProgressing()

                        // Port listening but HTTP readiness unresponsive
                        if (listeningElapsed > HEALTH_RESPONSE_DEADLINE_MS && !logProgressing) {
                            appendLogLocked("HEALTH TIMEOUT: Port ${Ports.jellyfin} listening but /system/info/public unresponsive for ${listeningElapsed / 1000}s. No active log writes. Server hung.")
                            cancelHealthCheckLocked()
                            process.destroyForcibly()
                            jellyfinProcess = null
                            lastError = "SERVER UNRESPONSIVE (Health check timed out after ${listeningElapsed / 1000}s)"
                            setStateLocked(State.FAILED)
                            recordKillEvent(ctx, "HTTP Readiness Timeout (Hung Server)", -1, listeningElapsed / 1000)
                            handleCrashRecovery(ctx)
                            return@poll
                        }
                        if (attempt % 4 == 0) {
                            appendLogLocked("Port ${Ports.jellyfin} listening — database migration & startup in progress (${listeningElapsed / 1000}s, log active: $logProgressing)...")
                        }
                    } else {
                        currentStage = StartupStage.WAITING_FOR_SERVER
                        val totalElapsed = System.currentTimeMillis() - startupStartTimeMs
                        val logProgressing = isDiskLogActivelyProgressing()

                        // Process did not open the port within the deadline
                        if (totalElapsed > MAX_STARTUP_DEADLINE_MS && !logProgressing) {
                            appendLogLocked("STARTUP TIMEOUT: Jellyfin process did not open port ${Ports.jellyfin} within ${totalElapsed / 1000}s. No active log writes.")
                            cancelHealthCheckLocked()
                            process.destroyForcibly()
                            jellyfinProcess = null
                            lastError = "STARTUP TIMEOUT (Process did not open port within 90s)"
                            setStateLocked(State.FAILED)
                            recordKillEvent(ctx, "Startup Timeout (Port ${Ports.jellyfin} not opened)", -1, totalElapsed / 1000)
                            handleCrashRecovery(ctx)
                            return@poll
                        }
                    }
                    notifyListeners()
                }
            }
        }, HEALTH_INITIAL_DELAY_S.toLong(), HEALTH_PERIOD_S.toLong(), TimeUnit.SECONDS)
    }

    // ── Stop (kills the process tree including child FFmpeg) ───────────────────

    private fun stopAndWait() {
        val process: Process = synchronized(this) {
            stopRequested = true
            stopStartTimeMs = System.currentTimeMillis()
            cancelHealthCheckLocked()
            val p = jellyfinProcess
            if (p == null || !p.isAlive) {
                jellyfinProcess = null
                if (isHealthy()) {
                    try { MediaServiceManager.getInstance(appContext).killProcessByPattern("jellyfin.dll") } catch (_: Throwable) {}
                }
                if (currentState != State.STOPPED) setStateLocked(State.STOPPED)
                return
            }
            appendLogLocked("STOPPING — requesting process termination")
            setStateLocked(State.STOPPING)
            p
        }

        // destroy() sends SIGTERM to the process group: terminates Jellyfin and its child FFmpeg processes
        process.destroy()
        try {
            if (!process.waitFor(STOP_TIMEOUT_S.toLong(), TimeUnit.SECONDS)) {
                synchronized(this) { appendLogLocked("Process did not exit in time — force killing") }
                process.destroyForcibly()
                process.waitFor(3, TimeUnit.SECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        synchronized(this) {
            jellyfinProcess = null
            val portStillBound = isHealthy()
            appendLogLocked("Server stopped. Port ${Ports.jellyfin} released: ${!portStillBound}")
            lastError = null
            setStateLocked(State.STOPPED)
        }
        BackupRestoreManager.autoBackupJellyfinDatabase(appContext)
    }

    /** Wait until port 8096 is released before restart. */
    private fun waitForPortRelease() {
        try {
            appContext?.let { MediaServiceManager.getInstance(it).reclaimPort(Ports.jellyfin, "jellyfin") }
        } catch (_: Throwable) {
        }
        val deadline = System.currentTimeMillis() + PORT_RELEASE_TIMEOUT_S * 1000L
        while (System.currentTimeMillis() < deadline) {
            if (!isHealthy()) return
            try { Thread.sleep(300) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
        synchronized(this) { appendLogLocked("WARNING: port ${Ports.jellyfin} may still be in use") }
    }

    // ── Crash recovery ─────────────────────────────────────────────────────────

    private fun handleCrashRecovery(ctx: Context?) {
        if (getAvailableInternalStorageMb() < 50 || lastError?.contains("STORAGE IS FULL") == true) {
            synchronized(this) {
                appendLogLocked("Halting auto-restart loop: Storage is full (${getAvailableInternalStorageMb()} MB free). Please clear cache or free device space.")
                setStateLocked(State.FAILED)
            }
            return
        }

        // SQLite health check & healing during crash recovery
        try {
            val dbFile = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/jellyfin.db")
            if (dbFile.exists() && !BackupRestoreManager.isDatabaseHealthy(dbFile)) {
                synchronized(this) { appendLogLocked("Detected corrupted SQLite database or torn WAL log. Auto-healing before restart...") }
                if (BackupRestoreManager.verifyAndHealJellyfinDatabase(ctx ?: appContext)) {
                    synchronized(this) { appendLogLocked("Database auto-healed successfully. Resetting crash counter.") }
                    autoRestartCounter.set(0)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Database recovery error during crash handling: ${t.message}")
        }

        val attempt = autoRestartCounter.incrementAndGet()
        if (attempt > MAX_AUTO_RESTARTS) {
            // Last-resort healing before locking into CRASH_LOOP
            try {
                if (BackupRestoreManager.verifyAndHealJellyfinDatabase(ctx ?: appContext)) {
                    synchronized(this) { appendLogLocked("Last-resort database healing succeeded. Retrying server launch...") }
                    autoRestartCounter.set(0)
                    launchServer(ctx)
                    return
                }
            } catch (_: Throwable) {
            }
            synchronized(this) {
                lastError = "CRASH LOOP DETECTED — $MAX_AUTO_RESTARTS consecutive crashes. Auto-restart disabled."
                appendLogLocked("ERROR: $lastError")
                setStateLocked(State.CRASH_LOOP)
            }
            return
        }

        synchronized(this) { appendLogLocked("Auto-restart attempt $attempt/$MAX_AUTO_RESTARTS") }

        // Back-off: 3s, 6s, 9s
        try { Thread.sleep(3000L * attempt) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }

        synchronized(this) {
            if (stopRequested) return
            stopRequested = false
        }
        launchServer(ctx)
    }

    // ── Port conflict detection ────────────────────────────────────────────────

    /**
     * Before every launch: a port of our own. When another app holds it (often a second Jellyfin), the server moves to the
     * next free one and goes on starting. False when no port is free.
     */
    private fun settlePort(context: Context?): Boolean {
        val port = Ports.jellyfin
        if (!PortReclaimer(MediaServiceManager.getInstance(context)).freeForStart(port, "jellyfin")) {
            val moved = Ports.move(Ports.JELLYFIN)
            synchronized(this) {
                if (moved == null) {
                    lastError = "PORT_CONFLICT: Port $port is used by another app"
                    appendLogLocked("ERROR: $lastError")
                    setStateLocked(State.FAILED)
                    return false
                }
                appendLogLocked("Another app uses port ${moved.from}. Going on with port ${moved.to}.")
            }
        }
        if (JellyfinIdentity.makeUnique()) {
            synchronized(this) { appendLogLocked("Another server on this network has the same id (a restored backup). This one gets a new id.") }
        }
        JellyfinBootstrapper.writeJellyfinPort(Ports.jellyfin)
        return true
    }

    /** The user chose [port]: the server takes it at once, and starts again when it was on or could not start. */
    fun changePort(context: Context, port: Int) {
        setContext(context)
        executor.execute {
            val wanted = state !in setOf(State.STOPPED, State.UNINITIALIZED)
            stopAndWait()
            try { MediaServiceManager.getInstance(context).killProcessByPattern("jellyfin.dll") } catch (_: Throwable) {}
            Ports.set(Ports.JELLYFIN, port)
            autoRestartCounter.set(0)
            if (wanted) start(context)
        }
    }

    fun isPortListening(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
        true
    } catch (_: Exception) {
        false
    }

    private fun isReady(): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("http://127.0.0.1:${Ports.jellyfin}/system/info/public").openConnection() as HttpURLConnection
            conn.connectTimeout = 2000
            conn.readTimeout = 2000
            conn.requestMethod = "GET"
            if (conn.responseCode == 200) {
                val contentType = conn.contentType
                if (contentType != null && contentType.contains("application/json")) {
                    val body = conn.inputStream.bufferedReader().use { it.readText().replace("\n", "").replace("\r", "") }
                    if (!body.lowercase().contains("jellyfin")) return false
                    // Our own process has the port. Without one, only the id tells ours from another app's Jellyfin.
                    return jellyfinProcess?.isAlive == true || JellyfinIdentity.isOurs(body, JellyfinIdentity.own())
                }
            }
            false
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun isHealthy(): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("http://127.0.0.1:${Ports.jellyfin}/health").openConnection() as HttpURLConnection
            conn.connectTimeout = 2000
            conn.readTimeout = 2000
            conn.requestMethod = "GET"
            if (conn.responseCode == 200) {
                BufferedReader(InputStreamReader(conn.inputStream)).use { it.readLine()?.contains("Healthy") == true }
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * The newest Jellyfin server log from disk ($DATA_DIR/log): database migrations, SQLite errors and startup
     * details, visible immediately.
     */
    val diskLogs: String
        @Synchronized get() = readDiskLog()

    private fun readDiskLog(): String {
        val logDir = File(programDataDir(), "log")
        if (!logDir.exists() || !logDir.isDirectory) return ""
        // Prefer the official server logs (log_YYYYMMDD.log)
        var files = logDir.listFiles { _, name -> name.startsWith("log_") && name.endsWith(".log") }
        if (files.isNullOrEmpty()) {
            files = logDir.listFiles { _, name ->
                name.endsWith(".log") && !name.startsWith("FFmpeg") && !name.startsWith("JellyfinEnhanced")
            }
        }
        if (files.isNullOrEmpty()) files = logDir.listFiles { _, name -> name.endsWith(".log") }
        if (files.isNullOrEmpty()) return ""
        val latest = files.maxByOrNull { it.lastModified() } ?: return ""
        return try {
            RandomAccessFile(latest, "r").use { raf ->
                val len = raf.length()
                val start = maxOf(0L, len - 131072)
                raf.seek(start)
                val bytes = ByteArray((len - start).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
        } catch (e: Throwable) {
            "Error reading disk log: ${e.message}"
        }
    }

    // ── Resource cleanup ───────────────────────────────────────────────────────

    private fun cancelHealthCheckLocked() {
        healthCheckFuture?.cancel(false)
        healthCheckFuture = null
        healthCheckExecutor?.shutdownNow()
        healthCheckExecutor = null
    }

    private fun shutdownProcessWorkers() {
        processWorkers?.shutdownNow()
        processWorkers = null
    }

    // ── Logging ────────────────────────────────────────────────────────────────

    @Synchronized
    fun appendLog(message: String?) {
        appendLogLocked(message)
    }

    private fun appendLogLocked(message: String?) {
        val msg = message ?: "null"
        Log.i(TAG, msg)
        val entry = sdf.format(Date()) + "  " + msg

        // Preserve errors so they are never lost when live lines scroll past
        val lower = msg.lowercase(Locale.ROOT)
        if (lower.contains("[err]") || lower.contains("[error]") || lower.contains("[ftl]") ||
            lower.contains("[fatal]") || lower.contains("exception") || lower.contains("error:") ||
            lower.contains("sqlite_full") || lower.contains("database or disk is full") ||
            lower.contains("no space left") || lower.contains("not enough space") || lower.contains("fail")
        ) {
            preservedErrors.add(entry)
            if (preservedErrors.size > MAX_PRESERVED_ERRORS) preservedErrors.removeAt(0)
        }
        liveLines.add(entry)
        notifyLogListeners()
    }

    private fun notifyLogListeners() {
        for (l in logListeners) l.onLogAppended()
    }

    private fun setStateLocked(state: State) {
        currentState = state
        when (state) {
            State.INITIALIZING -> currentStage = StartupStage.STARTING_RUNTIME
            State.STARTING -> currentStage = StartupStage.LAUNCHING_SERVER
            State.RUNNING -> {
                currentStage = StartupStage.READY
                if (serverStartTimeMs == 0L) serverStartTimeMs = System.currentTimeMillis()
            }
            State.FAILED, State.CRASHED, State.CRASH_LOOP -> {
                currentStage = StartupStage.FAILED
                serverStartTimeMs = 0
            }
            else -> {
                currentStage = StartupStage.NONE
                serverStartTimeMs = 0
            }
        }
        Log.i(TAG, "State → $state (Stage: $currentStage)")
        notifyListeners()
        appContext?.let {
            try { AurelWidgetProvider.updateAllWidgets(it) } catch (_: Throwable) {}
        }
    }

    private fun notifyListeners() {
        for (l in listeners) l.onServerChanged(currentState)
    }

    private fun notifyBootstrapProgress(message: String?, percent: Int) {
        for (l in listeners) {
            try { l.onBootstrapProgress(message, percent) } catch (_: Throwable) {}
        }
    }

    companion object {
        private const val TAG = "JellyfinController"
        private const val MAX_AUTO_RESTARTS = 3
        private const val HEALTH_INITIAL_DELAY_S = 2
        private const val HEALTH_PERIOD_S = 3
        private const val STOP_TIMEOUT_S = 15
        private const val PORT_RELEASE_TIMEOUT_S = 10
        private const val MAX_PRESERVED_ERRORS = 500
        private const val MAX_STARTUP_DEADLINE_MS = 90_000L
        private const val HEALTH_RESPONSE_DEADLINE_MS = 45_000L

        private var instance: JellyfinController? = null

        @JvmStatic
        @Synchronized
        fun getInstance(): JellyfinController {
            val i = instance ?: JellyfinController()
            instance = i
            return i
        }

        @JvmStatic
        fun getMaxAutoRestarts(): Int = MAX_AUTO_RESTARTS

        /** Persistent Jellyfin data lives apart from the replaceable runtime and survives updates and re-bootstraps. */
        private fun programDataDir(): File = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin")

        private fun parseMemKb(line: String): Long = try {
            val parts = line.split(Regex("\\s+"))
            if (parts.size >= 2) parts[1].toLong() else 0L
        } catch (_: Throwable) {
            0L
        }

        @JvmStatic
        fun getAvailableInternalStorageMb(): Long = try {
            StatFs(TermuxConstants.TERMUX_FILES_DIR.absolutePath).availableBytes / (1024 * 1024)
        } catch (_: Throwable) {
            1024L
        }

        @JvmStatic
        fun recordKillEvent(ctx: Context?, reason: String, exitCode: Int, uptimeSeconds: Long) {
            if (ctx == null) return
            try {
                val freeStorage = getAvailableInternalStorageMb()
                var freeRam = 0L
                try {
                    BufferedReader(FileReader("/proc/meminfo")).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.startsWith("MemAvailable:")) {
                                freeRam = parseMemKb(line) / 1024
                                break
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                val sp = ctx.getSharedPreferences("jellyfin_kill_history", Context.MODE_PRIVATE)
                val existing = sp.getString("events", "") ?: ""
                val entry = "${System.currentTimeMillis()}::$reason::$exitCode::$uptimeSeconds::$freeStorage::$freeRam"
                val updated = if (existing.isEmpty()) {
                    entry
                } else {
                    val items = existing.split(";;;")
                    (listOf(entry) + items.take(9)).joinToString(";;;") // keep the last 10
                }
                sp.edit().putString("events", updated).apply()
                Log.w(TAG, "Recorded kill event: $entry")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to record kill event", t)
            }
        }

        @JvmStatic
        fun getKillHistory(ctx: Context?): List<KillEvent> {
            val list = ArrayList<KillEvent>()
            if (ctx == null) return list
            try {
                val raw = ctx.getSharedPreferences("jellyfin_kill_history", Context.MODE_PRIVATE).getString("events", "") ?: ""
                if (raw.isEmpty()) return list
                for (item in raw.split(";;;")) {
                    val p = item.split("::")
                    if (p.size >= 6) {
                        list.add(KillEvent(p[0].toLong(), p[1], p[2].toInt(), p[3].toLong(), p[4].toLong(), p[5].toLong()))
                    }
                }
            } catch (_: Throwable) {
            }
            return list
        }

        @JvmStatic
        fun clearKillHistory(ctx: Context?) {
            ctx?.getSharedPreferences("jellyfin_kill_history", Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
        }
    }
}
