package com.jellyarr.app.ui.home

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.JellyfinController.State
import com.jellyarr.app.UiKit
import com.jellyarr.app.ui.Widgets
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

    private var card: View? = null
    private lateinit var category: TextView
    private lateinit var what: TextView
    private lateinit var why: TextView
    private lateinit var fix: TextView
    private lateinit var raw: TextView
    private lateinit var storageRow: View
    private var popupShown = false
    private var lastIncident = ""

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    private fun label(text: String, top: Int) = UiKit.text(act, text, 10f, AppTheme.textSecondary(), UiKit.BOLD)
        .apply { setPadding(0, dp(top), 0, dp(2)) }

    fun build(): View {
        val c = UiKit.column(act).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = Widgets.roundedBordered(act, AppTheme.dangerContainer(), AppTheme.dangerContainer(), dp(1), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        val header = UiKit.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(UiKit.text(act, "ERROR DIAGNOSIS", 11f, AppTheme.danger(), UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 1f))
        category = UiKit.text(act, "DETECTED", 10f, AppTheme.danger(), UiKit.BOLD).apply {
            background = Widgets.rounded(act, AppTheme.dangerContainer(), dp(6))
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        header.addView(category, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        header.addView(pillButton("DISMISS").apply {
            setOnClickListener {
                dismissed = true
                card?.visibility = View.GONE
            }
        })
        c.addView(header)

        c.addView(label("WHAT HAPPENED", 10))
        what = UiKit.text(act, "Server process exited unexpectedly.", 13f, AppTheme.text(), UiKit.BOLD).also { c.addView(it) }
        c.addView(label("ROOT CAUSE & ANALYSIS", 8))
        why = UiKit.text(act, "An unhandled exception occurred during runtime launch.", 12f, AppTheme.danger(), null).also { c.addView(it) }
        c.addView(label("RECOMMENDED ACTION", 8))
        fix = UiKit.text(act, "1. Tap RESTART SERVER to relaunch the process.\n2. Review terminal logs for stack trace details.", 12f, AppTheme.success(), null)
            .also { c.addView(it) }

        val rawBox = UiKit.column(act).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = Widgets.rounded(act, AppTheme.dangerContainer(), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        raw = UiKit.text(act, "", 11f, AppTheme.danger(), Typeface.MONOSPACE).apply {
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        rawBox.addView(raw)
        c.addView(rawBox)

        // shown only when storage is full
        val clear = Widgets.button(act, "CLEAR CACHE & FREE SPACE", AppTheme.danger(), Color.WHITE).apply { setOnClickListener { host.showClearCache() } }
        val open = Widgets.button(act, "OPEN STORAGE SETTINGS", AppTheme.card(), AppTheme.warning()).apply { setOnClickListener { openStorageSettings() } }
        storageRow = pair(clear, open, dp(38), 8).apply { visibility = View.GONE }
        c.addView(storageRow)

        val copy = Widgets.button(act, "COPY DIAGNOSTICS", AppTheme.dangerContainer(), AppTheme.danger()).apply { setOnClickListener { copyReport() } }
        val logs = Widgets.button(act, "VIEW LOGS", AppTheme.card(), AppTheme.text()).apply { setOnClickListener { host.openLogs() } }
        c.addView(pair(copy, logs, -2, 10))

        c.visibility = View.GONE
        card = c
        return c
    }

    private fun pair(a: View, b: View, height: Int, topDp: Int): LinearLayout {
        val row = UiKit.row(act).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(topDp) } }
        row.addView(a, LinearLayout.LayoutParams(0, height, 1f))
        row.addView(View(act), LinearLayout.LayoutParams(dp(8), 1))
        row.addView(b, LinearLayout.LayoutParams(0, height, 1f))
        return row
    }

    private fun pillButton(text: String) = Button(act).apply {
        this.text = text
        isAllCaps = true
        Widgets.baseMetrics(this, 10f, 0.06f)
        Widgets.applyColors(this, AppTheme.inner(), AppTheme.text())
        background = Widgets.buttonBackground(act, AppTheme.inner(), 0, 0, Widgets.withAlpha(AppTheme.accent(), 60))
        setPadding(dp(12), 0, dp(12), 0)
        minWidth = dp(56)
        layoutParams = LinearLayout.LayoutParams(-2, dp(30))
        Widgets.attachPressMotion(this)
    }

    private fun storageFull(err: String?, freeMb: Long, withEnospc: Boolean): Boolean {
        val e = err?.lowercase(Locale.ROOT) ?: ""
        return freeMb < 50 || e.contains("storage is full") || e.contains("disk is full") || e.contains("sqlite_full") ||
            (withEnospc && e.contains("enospc"))
    }

    /** Shows, fills or hides the card for the server's [state]. */
    fun update(state: State) {
        val c = card ?: return
        val ctl = host.controller() ?: return
        val err = ctl.lastError ?: ""
        if (state == State.RUNNING) {
            dismissed = false
            c.visibility = View.GONE
            return
        }
        val isError = state == State.CRASHED || state == State.CRASH_LOOP || state == State.FAILED
        val hasMsg = err.isNotBlank() && state != State.STOPPED
        if ((!isError && !hasMsg) || dismissed) {
            c.visibility = View.GONE
            return
        }
        c.visibility = View.VISIBLE

        val full = storageFull(err, JellyfinController.getAvailableInternalStorageMb(), true)
        storageRow.visibility = if (full) View.VISIBLE else View.GONE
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
        category.text = d[0]
        what.text = d[1]
        why.text = d[2]
        fix.text = d[3]

        val tail = ctl.logs?.split("\n")?.takeLast(4)?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString("\n") ?: ""
        raw.text = "State: " + state.name + (if (err.isEmpty()) "" else "\nError: $err") + (if (tail.isEmpty()) "" else "\nLogs:\n$tail")
    }

    fun copyReport() {
        val sb = StringBuilder()
        sb.append("Jellyarr Jellyfin Diagnostic Report\n")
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
        cm.setPrimaryClip(ClipData.newPlainText("Jellyarr Error Diagnostics", sb.toString()))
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

        val tv = UiKit.text(act, "", 11.5f, AppTheme.textSecondary(), null).apply { setLineSpacing(dp(2).toFloat(), 1.15f) }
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
