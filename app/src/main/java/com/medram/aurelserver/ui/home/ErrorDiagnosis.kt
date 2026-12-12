package com.medram.aurelserver.ui.home

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.provider.Settings
import android.view.View
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinController.State
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.Widgets
import java.util.Locale

/**
 * The Home card that explains why Jellyfin stopped (storage full, port taken, crash loop, runtime missing,
 * killed by Android) with what to do, and the popup shown once per incident.
 */
class ErrorDiagnosis(private val act: Activity, private val host: Host) {
    interface Host {
        fun controller(): JellyfinController?
        fun showClearCache()
        fun openLogs()
    }

    /** Hidden by DISMISS until the server runs again or the user starts it. */
    @JvmField
    var dismissed = false

    private var shown by mutableStateOf(false)
    private var category by mutableStateOf("DETECTED")
    private var what by mutableStateOf("")
    private var why by mutableStateOf("")
    private var fix by mutableStateOf("")
    private var raw by mutableStateOf("")
    private var storageRow by mutableStateOf(false)
    private var popupShown = false
    private var lastIncident = ""

    fun build(): View = composeView(act) {
        if (shown) ErrorCard(category, what, why, fix, raw, storageRow,
            onDismiss = { dismissed = true; shown = false },
            onClearCache = { host.showClearCache() }, onStorage = { openStorageSettings() },
            onCopy = { copyReport() }, onLogs = { host.openLogs() })
    }

    private fun storageFull(err: String?, freeMb: Long, withEnospc: Boolean): Boolean {
        val e = err?.lowercase(Locale.ROOT) ?: ""
        return freeMb < 50 || e.contains("storage is full") || e.contains("disk is full") || e.contains("sqlite_full") ||
            (withEnospc && e.contains("enospc"))
    }

    /** Shows, fills or hides the card for the server's [state]. */
    fun update(state: State) {
        val ctl = host.controller() ?: return
        val err = ctl.lastError ?: ""
        if (state == State.RUNNING) {
            dismissed = false
            shown = false
            return
        }
        val isError = state == State.CRASHED || state == State.CRASH_LOOP || state == State.FAILED
        val hasMsg = err.isNotBlank() && state != State.STOPPED
        if ((!isError && !hasMsg) || dismissed) {
            shown = false
            return
        }
        shown = true

        val full = storageFull(err, JellyfinController.getAvailableInternalStorageMb(), true)
        storageRow = full
        val e = err.lowercase(Locale.ROOT)
        val d: List<String> = when {
            full -> listOf("CRITICAL: STORAGE FULL",
                "Device internal storage is completely exhausted (< 50 MB free).",
                "Jellyfin SQLite databases and server logs require disk space. Server launch and auto-restarts have been halted to prevent a continuous crash loop.",
                "1. Tap CLEAR CACHE & FREE SPACE below to remove temporary transcode caches.\n2. Tap OPEN STORAGE SETTINGS to delete unused applications or media files.\n3. Relaunch server once at least 100 MB free space is available.")
            err.contains("8096") || e.contains("port") -> listOf("PORT CONFLICT",
                "HTTP Port 8096 is already bound or in use.",
                "Another instance of Jellyfin or another network server on your phone is occupying TCP port 8096.",
                "1. Tap RESTART SERVER to terminate stale process sockets.\n2. Verify no secondary background media servers are running.")
            state == State.CRASH_LOOP || e.contains("crash loop") -> listOf("CRASH LOOP",
                "Server failed repeatedly during launch sequence.",
                "Consecutive crashes exceeded the safety threshold (3 retries). This typically points to corrupted configuration, damaged database, or native library mismatch.",
                "1. Tap RESET CRASH LOOP to unlatch the server.\n2. Inspect terminal traces in the Logs tab.\n3. If database is corrupt, perform CLEAN REINSTALL in Settings.")
            e.contains("bootstrap") || e.contains("extract") || e.contains("runtime") -> listOf("RUNTIME INIT ERROR",
                "Jellyfin binary package initialization failed.",
                "Asset decompression or binary permission setup was interrupted. Device storage may be exhausted or file access restricted.",
                "1. Ensure at least 1 GB free internal storage.\n2. Confirm Storage permission is ON in Settings.\n3. Tap REINSTALL RUNTIME to unpack clean binaries.")
            err.contains("139") || err.contains("137") || e.contains("sigkill") || e.contains("sigsegv") -> listOf("PROCESS KILLED",
                "Jellyfin engine process was killed by the operating system.",
                "Android Low Memory Killer (LMK) stopped the background process to reclaim memory, or a native library segmentation fault occurred.",
                "1. Tap START SERVER to relaunch.\n2. Set Battery Optimization to UNRESTRICTED in Settings.\n3. Close heavy background apps before scanning large media libraries.")
            else -> listOf("STARTUP FAILURE",
                "Server process exited unexpectedly (" + state.name + ").",
                err.ifEmpty { "The Jellyfin daemon stopped without completing readiness handshake." },
                "1. Tap START SERVER or RESTART SERVER to retry.\n2. Review the terminal output in the Logs tab.\n3. Verify Storage and Battery permissions in Settings.")
        }
        category = d[0]
        what = d[1]
        why = d[2]
        fix = d[3]

        val tail = ctl.logs?.split("\n")?.takeLast(4)?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString("\n") ?: ""
        raw = "State: " + state.name + (if (err.isEmpty()) "" else "\nError: $err") + (if (tail.isEmpty()) "" else "\nLogs:\n$tail")
    }

    fun copyReport() {
        val sb = StringBuilder()
        sb.append("Aurel Server Jellyfin Diagnostic Report\n")
        sb.append("App Version: ").append(com.termux.BuildConfig.VERSION_NAME).append(" (Build ").append(com.termux.BuildConfig.VERSION_CODE).append(")\n")
        sb.append("Jellyfin Core: 12.4.0 ARM64\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n")
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        host.controller()?.let { ctl ->
            sb.append("Server State: ").append(ctl.state.name).append("\n")
            sb.append("Last Error: ").append(ctl.lastError).append("\n")
            sb.append("\n--- Log Tail ---\n")
            ctl.logs?.takeIf { it.isNotEmpty() }?.split("\n")?.takeLast(20)?.forEach { sb.append(it).append("\n") }
        }
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Aurel Server Error Diagnostics", sb.toString()))
        Toast.makeText(act, I18n.tr("Diagnostic report copied to clipboard"), Toast.LENGTH_SHORT).show()
    }

    /** Pops up once per incident (state + error) when the server crashed or storage is full. */
    fun maybePopup(state: State, lastError: String?) {
        if (state == State.RUNNING || state == State.STOPPED || state == State.UNINITIALIZED) {
            popupShown = false
            lastIncident = ""
            return
        }
        val critical = state == State.CRASHED || state == State.CRASH_LOOP || state == State.FAILED
        val full = storageFull(lastError, JellyfinController.getAvailableInternalStorageMb(), false)
        if (!critical && !full) return
        val key = state.name + ":" + (lastError ?: "") + ":" + if (full) "storage" else "normal"
        if (popupShown && key == lastIncident) return
        popupShown = true
        lastIncident = key
        if (act.isFinishing || act.isDestroyed) return

        val tv = UiKit.text(act, "", 11.5f, AppTheme.textSecondary(), null).apply { setLineSpacing(UiKit.dp(act, 2f).toFloat(), 1.15f) }
        if (full) {
            tv.text = "Device internal storage has less than 50 MB remaining. The server cannot safely write to SQLite or log files and auto-restart has been halted to prevent a crash loop.\n\nPlease free up internal storage space."
            Widgets.dialog(act, "Critical: Storage Full", "Device storage space exhausted", tv,
                "CLEAR CACHE", AppTheme.danger(), { host.showClearCache() }, "DISMISS", null)
        } else {
            tv.text = (if (!lastError.isNullOrEmpty()) lastError else "The server process exited unexpectedly.") +
                "\n\nA diagnostic report can be copied or submitted to GitHub."
            Widgets.dialog(act, "Server Crash Detected", "State: " + state.name, tv,
                "COPY REPORT", AppTheme.accent(), { copyReport() }, "DISMISS", null)
        }
    }

    private fun openStorageSettings() {
        val intents = listOf(
            Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.packageName)),
        )
        for (i in intents) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                act.startActivity(i)
                return
            } catch (_: Throwable) {
            }
        }
    }
}
