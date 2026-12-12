package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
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
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.ui.shell.RadialMenu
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
        /** A [QuickAction] from a Home tile's pop-up (web page, start, stop, restart, logs, details). */
        fun serviceAction(id: String, action: String)
        /** Settings > Addons. */
        fun openAddons()
        fun startServer()
        fun stopServer()
        fun showReinstall()
        fun runBg(r: Runnable)
        /** Home cards, built by their own classes. */
        fun resetBannerView(): View
        fun heroView(): View
        fun errorView(): View
        fun startupView(): View
        fun connectView(): View
        /** Pressing start / restart clears a dismissed error card. */
        fun clearErrorDismissed()
    }

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private val main = Handler(Looper.getMainLooper())

    var dashboard: HomeDashboard? = null
        private set
    private var controls: ServerControls? = null
    private var lastPressMs = 0L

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
            // Bottom padding ensures content scrolls completely clear of the docked action bar
            setPadding(dp(16), dp(12), dp(16), dp(96))
            clipToPadding = false
        }
        val layout = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

        layout.addView(host.resetBannerView())   // emergency password reset banner (auto-hides)
        layout.addView(host.heroView())
        // While the server starts its progress card comes first and pushes the rest down; it hides when done.
        layout.addView(host.startupView())
        layout.addView(host.errorView())      // error diagnosis, hides itself when idle

        // Dashboard (Compose): performance and storage, one downloads bar, waiting imports, service tiles
        val d = HomeDashboard(act, object : HomeDashboard.Host {
            override fun jellyfinState(): Int = when (host.controller()?.state ?: State.STOPPED) {
                State.RUNNING -> 2
                State.INITIALIZING, State.STARTING, State.STOPPING -> 1
                State.FAILED, State.CRASHED, State.CRASH_LOOP -> 3
                else -> 0
            }
            override fun openService(id: String) { act.runOnUiThread { host.selectTab(tabForService(id)) } }
            override fun serviceAction(id: String, action: String) { act.runOnUiThread { host.serviceAction(id, action) } }
            override fun openDownloads() {
                act.runOnUiThread { host.selectTab(if (host.isMediaStackEnabled()) RadialMenu.TAB_DOWNLOADS else 2) }
            }
            override fun openMedia() { act.runOnUiThread { host.openImport() } }
            override fun openAddons() { act.runOnUiThread { host.openAddons() } }
        }).also { dashboard = it }
        layout.addView(d.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // Streaming addresses and linked account: last, reached by scrolling.
        layout.addView(View(act), LinearLayout.LayoutParams(-1, dp(16)))
        layout.addView(host.connectView())

        scroll.addView(layout)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(buildDock(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.BOTTOM })
        return root
    }

    fun tabForService(id: String?): Int {
        if (id == null) return 0
        val stack = host.isMediaStackEnabled()
        return when (id) {
            "jellyfin" -> 5
            "sonarr" -> if (stack) 6 else 0
            "radarr" -> if (stack) RadialMenu.TAB_RADARR else 0
            "prowlarr" -> if (stack) RadialMenu.TAB_PROWLARR else 0
            "transmission" -> if (stack) RadialMenu.TAB_TRANSMISSION else 0
            else -> 1
        }
    }

    private fun debounce(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPressMs < DEBOUNCE_MS) return false
        lastPressMs = now
        return true
    }

    private fun buildDock(): View {
        val c = ServerControls(act,
            Runnable {
                if (!debounce()) return@Runnable
                host.clearErrorDismissed()
                controls?.render(ServerControls.BUSY)
                host.startServer()
            },
            Runnable {
                if (!debounce()) return@Runnable
                controls?.render(ServerControls.BUSY)
                host.stopServer()
            },
            Runnable {
                if (!debounce()) return@Runnable
                host.clearErrorDismissed()
                controls?.render(ServerControls.BUSY)
                host.stopServer()
                main.postDelayed({ host.startServer() }, 3500)
            },
            Runnable { if (debounce()) host.controller()?.resetCrashLoop(act) },
            Runnable { host.showReinstall() })
        controls = c
        return c.view
    }

    /** Server state changed: the circles, the crash-loop button and the reinstall button follow it. */
    fun render(state: State) {
        val busy = state == State.INITIALIZING || state == State.STARTING || state == State.STOPPING
        val crashLoop = state == State.CRASH_LOOP
        val failed = state == State.FAILED || state == State.CRASHED

        controls?.render(when {
            state == State.RUNNING -> ServerControls.RUNNING
            busy -> ServerControls.BUSY
            crashLoop -> ServerControls.CRASH_LOOP
            failed -> ServerControls.FAILED
            else -> ServerControls.STOPPED
        })

        if (crashLoop) {
            // PRAGMA quick_check on a large jellyfin.db must not run on the UI thread.
            refreshDbHealth()
            controls?.setCrash(crashLabel())
        } else {
            controls?.setCrash(null)
        }
        controls?.setReinstall(failed || !JellyfinBootstrapper.isInitialized(act), !busy)
    }

    private fun crashLabel(): String =
        SettingsKit.buttonLabel(if (dbCorrupt) "AUTO-HEAL DATABASE & RESTART" else "RESET CRASH LOOP & RESTART") ?: ""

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
                if (host.controller()?.state == State.CRASH_LOOP) controls?.setCrash(crashLabel())
            }
        })
    }

    companion object {
        private const val DEBOUNCE_MS = 1500L
    }
}
