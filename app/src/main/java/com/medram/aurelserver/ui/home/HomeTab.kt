package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinController.State
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.shell.ServicesMenu
import java.io.File

/**
 * Tab 0, Home: the server status, startup progress (only while starting), error diagnosis, the dashboard, the
 * Connect card at the end, and the power / restart circles with the crash-loop and reinstall buttons docked at the
 * bottom.
 */
class HomeTab(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController?
        fun isMediaStackEnabled(): Boolean
        fun selectTab(tab: Int)
        /** The Import section of the Media tab. */
        fun openImport()
        /** The queue of "radarr" or "sonarr". */
        fun openQueue(service: String)
        /** A [QuickAction] from a Home tile's pop-up (web page, start, stop, restart, logs, details). */
        fun serviceAction(id: String, action: String)
        /** Settings > Addons. */
        fun openAddons()
        fun startServer()
        fun stopServer()
        fun restartServer()
        fun showReinstall()
        fun runBg(r: Runnable)
        /** Home cards, built by their own classes. */
        fun resetBannerView(): View
        fun serverStatus(): ServerStatus
        fun connectCard(): ConnectCard
        fun errorView(): View
        fun firstStepsView(): View
        /** Pressing start / restart clears a dismissed error card. */
        fun clearErrorDismissed()
    }

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    var dashboard: HomeDashboard? = null
        private set
    private var lastPressMs = 0L

    /** The extra buttons of the sign when something is wrong with the server. */
    private var repairLabel by mutableStateOf<String?>(null)
    private var showReinstall by mutableStateOf(false)

    @Volatile private var dbCorrupt = false
    @Volatile private var dbCheckRunning = false
    private var dbCheckedAt = 0L

    fun build(): View {
        val root = FrameLayout(act)
        root.setBackgroundColor(AppTheme.bg())

        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isSmoothScrollingEnabled = true
            isFillViewport = true
            setBackgroundColor(AppTheme.bg())
            setPadding(dp(16), dp(4), dp(16), dp(24))
            clipToPadding = false
        }
        val layout = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

        layout.addView(host.resetBannerView())   // emergency password reset banner (auto-hides)
        layout.addView(buildSign())
        layout.addView(host.errorView())      // error diagnosis, hides itself when idle
        layout.addView(host.firstStepsView()) // after a first setup, until the user closes it

        // Dashboard (Compose): the services with the downloads, waiting imports, the phone's load
        dashboard?.dispose()
        val d = HomeDashboard(act, object : HomeDashboard.Host {
            override fun jellyfinState(): Int = when (host.controller()?.state ?: State.STOPPED) {
                State.RUNNING -> 2
                State.INITIALIZING, State.STARTING -> 1
                State.STOPPING -> 4
                State.FAILED, State.CRASHED, State.CRASH_LOOP -> 3
                else -> 0
            }
            override fun openService(id: String) { act.runOnUiThread { host.selectTab(tabForService(id)) } }
            override fun serviceAction(id: String, action: String) { act.runOnUiThread { host.serviceAction(id, action) } }
            override fun openDownloads() {
                act.runOnUiThread { host.selectTab(if (host.isMediaStackEnabled()) ServicesMenu.TAB_DOWNLOADS else 2) }
            }
            override fun openMedia() { act.runOnUiThread { host.openImport() } }
            override fun openQueue(service: String) { act.runOnUiThread { host.openQueue(service) } }
            override fun openAddons() { act.runOnUiThread { host.openAddons() } }
        }).also { dashboard = it }
        layout.addView(d.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        layout.addView(host.connectCard().build())

        scroll.addView(layout)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    fun tabForService(id: String?): Int {
        if (id == null) return 0
        val stack = host.isMediaStackEnabled()
        return when (id) {
            "jellyfin" -> 5
            "sonarr" -> if (stack) 6 else 0
            "radarr" -> if (stack) ServicesMenu.TAB_RADARR else 0
            "prowlarr" -> if (stack) ServicesMenu.TAB_PROWLARR else 0
            "transmission" -> if (stack) ServicesMenu.TAB_TRANSMISSION else 0
            else -> 1
        }
    }

    private fun debounce(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPressMs < DEBOUNCE_MS) return false
        lastPressMs = now
        return true
    }

    private fun buildSign(): View = composeView(act) {
        LitSign(host.serverStatus().sign, host.connectCard().address, SignActions(
            onStart = { press { host.clearErrorDismissed(); host.startServer() } },
            onStop = { press { host.stopServer() } },
            onRestart = { press { host.clearErrorDismissed(); host.restartServer() } },
            onCopy = { host.connectCard().copyAddress() },
            repairLabel = repairLabel, onRepair = { press { host.controller()?.resetCrashLoop(act) } },
            showReinstall = showReinstall, onReinstall = { host.showReinstall() },
        ))
    }

    private fun press(action: () -> Unit) {
        if (debounce()) action()
    }

    /** Server state changed: which repair buttons the sign offers. */
    fun render(state: State) {
        if (state == State.CRASH_LOOP) {
            // PRAGMA quick_check on a large jellyfin.db must not run on the UI thread.
            refreshDbHealth()
            repairLabel = crashLabel()
        } else {
            repairLabel = null
        }
        showReinstall = state == State.FAILED || state == State.CRASHED || !JellyfinBootstrapper.isInitialized(act)
    }

    private fun crashLabel(): String = if (dbCorrupt) "Repair the library database and start" else "Reset and start again"

    private fun refreshDbHealth() {
        if (dbCheckRunning || (dbCheckedAt > 0 && SystemClock.elapsedRealtime() - dbCheckedAt < 30000L)) return
        dbCheckRunning = true
        host.runBg(Runnable {
            val corrupt = try {
                !BackupRestoreManager.isDatabaseHealthy(
                    File(com.termux.shared.termux.TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/jellyfin.db"))
            } catch (t: Throwable) {
                false
            }
            act.runOnUiThread {
                dbCheckRunning = false
                dbCheckedAt = SystemClock.elapsedRealtime()
                dbCorrupt = corrupt
                if (host.controller()?.state == State.CRASH_LOOP) repairLabel = crashLabel()
            }
        })
    }

    companion object {
        private const val DEBOUNCE_MS = 1500L
    }
}
