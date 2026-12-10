package com.jellyarr.app.model

import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runtime state representation and log collector for an individual media service.
 * Every accessor takes the instance lock: the state is read from UI, monitor and process threads.
 */
class ManagedService(val manifest: ServiceManifest) {
    private var st = ServiceState.NOT_INSTALLED
    private var startTimeMs = 0L
    private var lastCrashTime = 0L
    private var crashes = 0
    private var errorText: String? = null
    private var healthy = false
    private var stopped = false
    private var on = true
    private var blockedFlag = false
    private var blockedWhy: String? = null
    private var pid = 0L
    private val lines = ArrayList<String>()
    private val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    init {
        reconcileInstalledState()
    }

    val id: String get() = manifest.id

    val displayName: String get() = manifest.displayName

    val isInstalled: Boolean
        get() {
            synchronized(this) { return computeInstalled() }
        }

    private fun computeInstalled(): Boolean {
            val id = manifest.id
            if (id.equals("jellyfin", true) || id.equals("flaresolverr", true)) return true
            if (id.equals("aria2", true)) return File(TermuxConstants.TERMUX_PREFIX_DIR, "bin/aria2c").exists()
            if (id.equals("transmission", true)) return File(TermuxConstants.TERMUX_PREFIX_DIR, "bin/transmission-daemon").exists()
            if (File(manifest.executableOrDllPath).exists()) return true
            val dir = File(manifest.installDir)
            if (dir.exists() && dir.isDirectory) {
                val cap = capitalised(id)
                if (File(dir, "$cap.dll").exists() || File(dir, "$id.dll").exists() || File(dir, id).exists()) return true
                if (hasExecutableOrDll(dir, id)) return true
            }
            return false
    }

    fun reconcileInstalledState(): Unit = synchronized(this) {
        if (blockedFlag) {
            st = ServiceState.BLOCKED
            return
        }
        if (!on) {
            st = ServiceState.DISABLED
            return
        }
        if (!isInstalled) {
            st = ServiceState.NOT_INSTALLED
            return
        }
        when (st) {
            ServiceState.RUNNING, ServiceState.API_READY, ServiceState.SOCKET_READY, ServiceState.PROCESS_READY,
            ServiceState.STARTING, ServiceState.STOPPING, ServiceState.RECOVERING, ServiceState.CRASH_LOOP_PROTECTION -> return
            ServiceState.NOT_INSTALLED, ServiceState.DISABLED -> st = ServiceState.STOPPED
            else -> {}
        }
        Unit
    }

    var state: ServiceState
        get() = synchronized(this) { st }
        set(value) = synchronized(this) {
            st = value
            when (value) {
                ServiceState.RUNNING, ServiceState.API_READY -> if (startTimeMs == 0L) startTimeMs = System.currentTimeMillis()
                ServiceState.STOPPED, ServiceState.FAILED, ServiceState.ERROR, ServiceState.NOT_INSTALLED,
                ServiceState.DISABLED, ServiceState.BLOCKED -> {
                    startTimeMs = 0
                    healthy = false
                    pid = 0
                }
                else -> {}
            }
            Unit
        }

    var isEnabled: Boolean
        get() = synchronized(this) { on }
        set(value) = synchronized(this) {
            on = value
            if (!value && !isRunning) {
                st = ServiceState.DISABLED
            } else if (value && st == ServiceState.DISABLED) {
                st = if (isInstalled) ServiceState.STOPPED else ServiceState.NOT_INSTALLED
            }
            Unit
        }

    val isBlocked: Boolean get() = synchronized(this) { blockedFlag }

    fun setBlocked(blocked: Boolean, reason: String?): Unit = synchronized(this) {
        blockedFlag = blocked
        blockedWhy = reason
        if (blocked) {
            st = ServiceState.BLOCKED
            errorText = reason
        }
        Unit
    }

    val blockedReason: String? get() = synchronized(this) { blockedWhy }

    var processPid: Long
        get() = synchronized(this) { pid }
        set(value) = synchronized(this) { pid = value }

    var isUserStopped: Boolean
        get() = synchronized(this) { stopped }
        set(value) = synchronized(this) { stopped = value }

    val crashCount: Int get() = synchronized(this) { crashes }

    fun recordCrash(): Unit = synchronized(this) {
        val now = System.currentTimeMillis()
        // A crash more than a minute after the previous one starts a new count.
        if (now - lastCrashTime > 60_000) crashes = 0
        crashes++
        lastCrashTime = now
    }

    fun resetCrashCount(): Unit = synchronized(this) {
        crashes = 0
        lastCrashTime = 0
    }

    val isReady: Boolean get() = synchronized(this) { st == ServiceState.API_READY || st == ServiceState.RUNNING }

    val isRunning: Boolean get() = synchronized(this) { st == ServiceState.RUNNING || st == ServiceState.API_READY }

    val isStarting: Boolean
        get() = synchronized(this) {
            st == ServiceState.STARTING || st == ServiceState.PROCESS_READY || st == ServiceState.SOCKET_READY
        }

    var lastError: String?
        get() = synchronized(this) { errorText }
        set(value) = synchronized(this) { errorText = value }

    var isHealthy: Boolean
        get() = synchronized(this) { healthy }
        set(value) = synchronized(this) { healthy = value }

    val uptimeSeconds: Long
        get() = synchronized(this) {
            if (startTimeMs > 0 && st == ServiceState.RUNNING) (System.currentTimeMillis() - startTimeMs) / 1000 else 0L
        }

    val uptimeFormatted: String
        get() {
            val sec = uptimeSeconds
            if (sec <= 0) return "--"
            val h = sec / 3600
            val m = (sec % 3600) / 60
            val s = sec % 60
            return if (h > 0) String.format(Locale.US, "%dh %02dm", h, m) else String.format(Locale.US, "%dm %02ds", m, s)
        }

    fun appendLog(message: String?): Unit = synchronized(this) {
        lines.add(sdf.format(Date()) + "  " + message)
    }

    val logs: String
        get() = synchronized(this) {
            val sb = StringBuilder()
            for (line in lines) sb.append(line).append('\n')
            sb.toString()
        }

    fun getRecentLogs(maxLines: Int): String = synchronized(this) {
        if (lines.isEmpty()) return "--- No logs recorded for ${manifest.displayName} ---"
        val start = maxOf(0, lines.size - maxLines)
        val sb = StringBuilder()
        for (i in start until lines.size) sb.append(lines[i]).append('\n')
        sb.toString()
    }

    /** Only errors, crashes, critical warnings and exception stack traces (in-memory log). */
    fun getErrorAndCrashLogs(maxLines: Int): String = synchronized(this) {
        val errorLines = ArrayList<String>()
        var inStackTrace = false
        for (line in lines) {
            val lower = line.lowercase(Locale.ROOT)
            val isError = ERROR_WORDS.any { lower.contains(it) }
            if (isError) {
                errorLines.add(line)
                inStackTrace = lower.contains("exception") || lower.contains("traceback")
            } else if (inStackTrace && (line.startsWith("   at ") || line.startsWith("\tat ") || line.startsWith("  File "))) {
                errorLines.add(line)
            } else {
                inStackTrace = false
            }
        }
        val err = errorText
        if (errorLines.isEmpty()) {
            return if (!err.isNullOrEmpty()) "[LAST RECORDED ERROR]\n$err" else ""
        }
        val start = maxOf(0, errorLines.size - maxLines)
        val sb = StringBuilder()
        if (!err.isNullOrEmpty()) sb.append("[CURRENT ERROR STATE] ").append(err).append("\n\n")
        for (i in start until errorLines.size) sb.append(errorLines[i]).append('\n')
        sb.toString()
    }

    fun clearLogs(): Unit = synchronized(this) {
        lines.clear()
        try {
            val logDir = File(manifest.logDir)
            if (logDir.exists() && logDir.isDirectory) {
                logDir.listFiles()?.forEach { f ->
                    if (f.isFile && (f.name.endsWith(".log") || f.name.endsWith(".txt"))) {
                        try { FileOutputStream(f).close() } catch (_: Throwable) {}
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    private companion object {
        val ERROR_WORDS = arrayOf(
            "error", "crit", "fatal", "crash", "exception", "fail", "warn", "traceback", "sigkill", "sigsegv",
            "unhandled", "exited unexpectedly", "exit code:", "halted",
        )

        fun capitalised(id: String) = id.substring(0, 1).uppercase(Locale.ROOT) + id.substring(1)

        fun hasExecutableOrDll(dir: File, id: String): Boolean {
            if (!dir.exists() || !dir.isDirectory) return false
            val cap = capitalised(id)
            val files = dir.listFiles() ?: return false
            for (f in files) {
                if (f.isFile) {
                    val name = f.name
                    if (name.equals("$cap.dll", true) || name.equals("$id.dll", true) || name.equals(id, true)) return true
                } else if (f.isDirectory && !f.name.startsWith(".")) {
                    if (hasExecutableOrDll(f, id)) return true
                }
            }
            return false
        }
    }
}
