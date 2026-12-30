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
import com.medram.aurelserver.ui.setup.SetupState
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

    /** What happened, in one line, and what to do about it. */
    class Diagnosis(val what: String, val fix: String, val storage: Boolean = false, val port: Boolean = false)

    private var shown by mutableStateOf<Diagnosis?>(null)
    private var raw by mutableStateOf("")
    private var popupShown = false
    private var lastIncident = ""

    fun build(): View = composeView(act) {
        shown?.let {
            ErrorCard(it, raw,
                onDismiss = { dismissed = true; shown = null },
                onClearCache = { host.showClearCache() }, onStorage = { openStorageSettings(act) },
                onCopy = { copyReport() }, onLogs = { host.openLogs() })
        }
    }

    /** Shows, fills or hides the card for the server's [state]. */
    fun update(state: State) {
        val ctl = host.controller() ?: return
        val err = ctl.lastError ?: ""
        if (!SetupState.isDone(act)) { // the setup shows its own errors, and nothing crashed yet
            shown = null
            return
        }
        if (state == State.RUNNING) {
            dismissed = false
            shown = null
            return
        }
        val isError = state == State.CRASHED || state == State.CRASH_LOOP || state == State.FAILED
        val hasMsg = err.isNotBlank() && state != State.STOPPED
        if ((!isError && !hasMsg) || dismissed) {
            shown = null
            return
        }
        shown = diagnose(state, err, JellyfinController.getAvailableInternalStorageMb())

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
        if (state == State.RUNNING || state == State.STOPPED || state == State.UNINITIALIZED || !SetupState.isDone(act)) {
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

        val d = diagnose(state, lastError.orEmpty(), if (full) 0 else JellyfinController.getAvailableInternalStorageMb())
        val text = UiKit.body(act, I18n.tr(d.fix))
        if (full) {
            Widgets.dialog(act, I18n.tr(d.what), null, text, I18n.tr("Free up space"), AppTheme.accent(), { host.showClearCache() }, I18n.tr("Close"), null)
        } else if (d.port) {
            Widgets.dialog(act, I18n.tr(d.what), null, text, I18n.tr("Change the port"), AppTheme.accent(),
                { com.medram.aurelserver.ui.services.PortDialog.ask(act, com.medram.aurelserver.services.Ports.JELLYFIN) }, I18n.tr("Close"), null)
        } else {
            Widgets.dialog(act, I18n.tr(d.what), null, text, I18n.tr("Copy the report"), AppTheme.accent(), { copyReport() }, I18n.tr("Close"), null)
        }
    }

    companion object {
        private fun storageFull(err: String?, freeMb: Long, withEnospc: Boolean): Boolean {
            val e = err?.lowercase(Locale.ROOT) ?: ""
            return freeMb < 50 || e.contains("storage is full") || e.contains("disk is full") || e.contains("sqlite_full") ||
                (withEnospc && e.contains("enospc"))
        }

        /** The likely cause of a stopped server, from its [state], its last error and the free space in MB. */
        internal fun diagnose(state: State, err: String, freeMb: Long): Diagnosis {
            val e = err.lowercase(Locale.ROOT)
            return when {
                storageFull(err, freeMb, true) -> Diagnosis("The phone's storage is full",
                    "The server needs free space to run, so it stopped. Free up at least 500 MB, then start it again.", storage = true)
                e.contains("port_conflict") || e.contains("address already in use") -> Diagnosis("Another app is using the server's port",
                    "Give the server another port, and it starts at once.", port = true)
                e.contains("timeout") || e.contains("timed out") -> Diagnosis("The server took too long to start",
                    "The phone was busy. Close other apps, then start the server again. If it happens again, send us the report.")
                state == State.CRASH_LOOP || e.contains("crash loop") -> Diagnosis("The server stopped several times in a row",
                    "It was kept off to protect your library. Start it again. If it stops again, send us the report.")
                e.contains("bootstrap") || e.contains("extract") || e.contains("runtime") -> Diagnosis("The server's files are not complete",
                    "The installation was interrupted. Make sure at least 1 GB is free, then tap Reinstall on the Home screen.")
                err.contains("139") || err.contains("137") || e.contains("sigkill") || e.contains("sigsegv") -> Diagnosis("Android closed the server",
                    "The phone was short of memory. Start it again, and allow the app to run in the background in Settings > Startup & permissions.")
                else -> Diagnosis("The server stopped unexpectedly",
                    "Start it again. If it keeps stopping, copy the report and send it to us from Settings > Check & help.")
            }
        }
    }
}

/** The phone's storage settings, where space is freed up. */
internal fun openStorageSettings(act: Activity) {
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
