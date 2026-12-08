package com.jellyarr.app.ui.home

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.JellyfinBootstrapper
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.JellyfinController.StartupStage
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.ui.Widgets
import java.util.Locale

/**
 * What the Home tab says about the Jellyfin server: the status pill and uptime at the top, the startup progress
 * card (five Jellyfin stages plus one row per companion service while they start) and the slim loading bar and
 * banner under the header. [render] is called on every state change and, while something is starting, every 500 ms.
 */
class ServerStatus(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController?
        fun isSetupShowing(): Boolean
        fun setChromeForSetup(active: Boolean)
        /** Re-render everything that depends on the server state (the poller calls this). */
        fun renderCurrentState()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poller = Runnable { host.renderCurrentState() }

    private var badge: TextView? = null
    private var uptime: TextView? = null
    private var card: LinearLayout? = null
    private var header: TextView? = null
    private var bar: ProgressBar? = null
    private var stages: List<TextView> = emptyList()
    private var companions: LinearLayout? = null
    private val companionRows = LinkedHashMap<String, TextView>()

    private var headerProgress: ProgressBar? = null
    private var headerBanner: TextView? = null

    private var completedAt = 0L
    private var lastActivityAt = 0L
    @Volatile private var healthInFlight = false

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    /** The slim bar and the banner the activity put under its header. */
    fun bindHeader(progress: ProgressBar?, banner: TextView?) {
        headerProgress = progress
        headerBanner = banner
    }

    fun pollSoon(delayMs: Long) {
        handler.removeCallbacks(poller)
        handler.postDelayed(poller, delayMs)
    }

    fun stopPolling() = handler.removeCallbacks(poller)

    /** The server was asked to stop: forget that it was just ready. */
    fun resetStartup() {
        completedAt = 0
        stopPolling()
    }

    // ---- views ----

    fun buildHero(): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val b = TextView(act).apply {
            text = "● SERVER STOPPED"
            textSize = 12f
            typeface = UiKit.BOLD
            letterSpacing = 0.05f
            setSingleLine(true)
            setTextColor(AppTheme.textSecondary())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = UiKit.shape(act, AppTheme.withAlpha(AppTheme.textSecondary(), 0x22), 0, UiKit.R_PILL)
        }
        badge = b
        // pill hugs its text; the remaining width goes to a flexible gap before the uptime
        row.addView(b, LinearLayout.LayoutParams(-2, -2))
        row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))

        val up = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        up.addView(UiKit.text(act, "UPTIME", 11f, AppTheme.textMuted(), UiKit.BOLD).apply { letterSpacing = 0.08f },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        uptime = TextView(act).apply {
            text = "0s"
            textSize = 12.5f
            typeface = UiKit.MEDIUM
            setTextColor(AppTheme.text())
        }
        up.addView(uptime)
        row.addView(up)
        return row
    }

    private fun stageText(text: String) = TextView(act).apply {
        this.text = text
        textSize = 13f
        setTextColor(AppTheme.textSecondary())
        setPadding(0, dp(2), 0, dp(2))
    }

    fun buildStartupCard(): View {
        val c = UiKit.column(act).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = Widgets.roundedBordered(act, AppTheme.card(), AppTheme.outline(), dp(1), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        header = TextView(act).apply {
            text = "Starting Jellyarr Server"
            textSize = 13f
            typeface = UiKit.BOLD
            setTextColor(AppTheme.text())
        }
        c.addView(header)
        bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        c.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(8); bottomMargin = dp(10) })
        stages = listOf(
            "1. Starting runtime environment",
            "2. Launching Jellyarr core server process",
            "3. Waiting for server (binding port 8096)",
            "4. Checking readiness & migrating database",
            "5. Ready",
        ).map { stageText(it).also(c::addView) }
        // Companion services (Transmission, Prowlarr, Radarr, Sonarr): one row each while they start
        companions = UiKit.column(act).apply { setPadding(0, dp(8), 0, 0) }
        c.addView(companions)
        card = c
        return c
    }

    private fun paintRow(tv: TextView?, label: String, done: Boolean, active: Boolean) {
        tv ?: return
        when {
            done -> { tv.text = "[READY]  $label"; tv.setTextColor(AppTheme.success()) }
            active -> { tv.text = "[IN PROGRESS]  $label"; tv.setTextColor(AppTheme.warning()) }
            else -> { tv.text = "[WAITING]  $label"; tv.setTextColor(AppTheme.textSecondary()) }
        }
    }

    /** Updates one startup row per installed companion service. Returns (any starting, any still waiting). */
    private fun updateCompanionRows(): Pair<Boolean, Boolean> {
        val box = companions ?: return false to false
        val installed = runCatching {
            MediaServiceManager.getInstance(act).allServices.filter { !"jellyfin".equals(it.id, ignoreCase = true) && it.isInstalled }
        }.getOrDefault(emptyList())
        // Rebuild the rows only when the set of installed services changed.
        if (installed.map { it.id } != companionRows.keys.toList()) {
            box.removeAllViews()
            companionRows.clear()
            for (s in installed) {
                val row = stageText(s.manifest.displayName)
                companionRows[s.id] = row
                box.addView(row)
            }
        }
        var starting = false
        var waiting = false
        for (s in installed) {
            val running = s.isRunning
            val busy = s.isStarting
            if (busy) starting = true
            if (!running && !busy) waiting = true
            paintRow(companionRows[s.id], s.manifest.displayName, running, busy)
        }
        box.visibility = if (installed.isEmpty()) View.GONE else View.VISIBLE
        return starting to waiting
    }

    // ---- rendering ----

    fun render(c: JellyfinController) {
        val state = c.state
        val stage = c.startupStage
        renderBadge(state)
        renderHeaderBar(c, state, stage)
        renderStartupCard(c, state, stage)
        refreshUptime(c)
    }

    private fun renderBadge(state: JellyfinController.State) {
        val b = badge ?: return
        val (color, text) = when (state) {
            JellyfinController.State.RUNNING -> AppTheme.success() to "SERVER RUNNING"
            JellyfinController.State.STARTING -> AppTheme.warning() to "STARTING SERVER"
            JellyfinController.State.INITIALIZING -> AppTheme.warning() to "INITIALIZING RUNTIME"
            JellyfinController.State.STOPPING -> AppTheme.warning() to "STOPPING SERVER"
            JellyfinController.State.UNINITIALIZED, JellyfinController.State.STOPPED -> AppTheme.textSecondary() to "SERVER STOPPED"
            JellyfinController.State.CRASHED, JellyfinController.State.FAILED -> AppTheme.danger() to "SERVER FAILED"
            JellyfinController.State.CRASH_LOOP -> AppTheme.danger() to "CRASH LOOP DETECTED"
            else -> AppTheme.warning() to state.name
        }
        b.text = "● $text"
        b.setTextColor(color)
        b.background = UiKit.shape(act, AppTheme.withAlpha(color, 0x22), 0, UiKit.R_PILL)
        b.setPadding(dp(12), dp(6), dp(12), dp(6))
    }

    /** The slim loading bar and banner under the header (hidden on the setup screen, which has its own). */
    private fun renderHeaderBar(c: JellyfinController, state: JellyfinController.State, stage: StartupStage) {
        val bar = headerProgress ?: return
        val setup = host.isSetupShowing()
        if (setup) host.setChromeForSetup(true)
        val loading = !setup && (state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING)
        if (!loading) {
            bar.visibility = View.GONE
            headerBanner?.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        headerBanner?.visibility = View.VISIBLE
        val msg = c.bootstrapProgressMessage
        val pct = c.bootstrapProgressPercent
        val (value, text) = if (state == JellyfinController.State.INITIALIZING && !msg.isNullOrEmpty()) {
            val v = maxOf(5, pct)
            v to "1/4 $msg ($v%)"
        } else when (stage) {
            StartupStage.STARTING_RUNTIME -> (if (pct > 0) pct else 25) to
                if (!msg.isNullOrEmpty()) "1/4 $msg" else "1/4 Starting runtime environment..."
            StartupStage.LAUNCHING_SERVER -> 50 to "2/4 Launching Jellyfin server process..."
            StartupStage.WAITING_FOR_SERVER -> 70 to "3/4 Binding HTTP ports..."
            StartupStage.CHECKING_READINESS -> 90 to "4/4 Polling readiness & migrating database..."
            StartupStage.READY -> 100 to "Server Ready"
            else -> 15 to "Initializing Jellyfin server..."
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) bar.setProgress(value, true) else bar.progress = value
        headerBanner?.text = text
    }

    private fun renderStartupCard(c: JellyfinController, state: JellyfinController.State, stage: StartupStage) {
        val card = card ?: return
        val initialized = JellyfinBootstrapper.isInitialized(act)
        val starting = state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING
        val readyGraceMs = 1500L
        if (state != JellyfinController.State.RUNNING) {
            if (!starting) completedAt = 0
        } else if (stage == StartupStage.READY && completedAt == 0L) {
            completedAt = System.currentTimeMillis()
        }
        val justReady = state == JellyfinController.State.RUNNING && stage == StartupStage.READY &&
            completedAt > 0 && System.currentTimeMillis() - completedAt < readyGraceMs
        val (companionsStarting, companionsWaiting) = updateCompanionRows()
        val now = System.currentTimeMillis()
        if (starting || companionsStarting) lastActivityAt = now
        // Companions are started one after the other: stay visible while some still wait their turn.
        val graceMs = if (companionsWaiting) 8000L else readyGraceMs
        val sessionGrace = lastActivityAt > 0 && now - lastActivityAt < graceMs
        val anyBusy = starting || companionsStarting || (sessionGrace && companionsWaiting)
        val show = starting || justReady || companionsStarting || sessionGrace

        card.visibility = if (show) View.VISIBLE else View.GONE
        stages.forEach { it.visibility = if (starting || justReady) View.VISIBLE else View.GONE }

        if (show) {
            header?.text = if (starting) "Starting Jellyarr Server..." else if (anyBusy) "Starting companion services..." else "Jellyarr Server Ready"
            bar?.let {
                if (!anyBusy && !starting) {
                    it.isIndeterminate = false
                    it.progress = 100
                } else {
                    it.isIndeterminate = true
                }
            }
            val msg = c.bootstrapProgressMessage
            val pct = c.bootstrapProgressPercent
            val running = state == JellyfinController.State.RUNNING
            fun after(s: StartupStage) = stage.ordinal > s.ordinal || running
            val runtimeDone = initialized || pct == 100 || after(StartupStage.STARTING_RUNTIME)
            val label1 = if (!msg.isNullOrEmpty()) "1. $msg ($pct%)"
            else if (initialized) "1. Runtime environment ready" else "1. Starting runtime environment"
            paintRow(stages[0], label1, runtimeDone, !runtimeDone && (stage == StartupStage.STARTING_RUNTIME || state == JellyfinController.State.INITIALIZING))
            paintRow(stages[1], "2. Launching Jellyarr core server process", after(StartupStage.LAUNCHING_SERVER),
                stage == StartupStage.LAUNCHING_SERVER && !running)
            paintRow(stages[2], "3. Waiting for server (binding port 8096)", after(StartupStage.WAITING_FOR_SERVER),
                stage == StartupStage.WAITING_FOR_SERVER && !running)
            paintRow(stages[3], "4. Checking readiness & migrating database", after(StartupStage.CHECKING_READINESS),
                stage == StartupStage.CHECKING_READINESS && !running)
            paintRow(stages[4], "5. Ready (Server running)", stage == StartupStage.READY || running, false)
        }

        if (starting || companionsStarting || anyBusy) {
            pollSoon(500)
        } else if (show) {
            pollSoon(maxOf(100L, graceMs - (System.currentTimeMillis() - lastActivityAt) + 50))
        }
    }

    /** Re-reads the uptime (the Home poller and USB events call this). */
    fun refreshHealth() {
        host.controller()?.let { refreshUptime(it) }
    }

    /** One health probe at a time: render() runs every 500 ms while the server starts. */
    private fun refreshUptime(c: JellyfinController) {
        val tv = uptime ?: return
        if (healthInFlight) return
        healthInFlight = true
        Thread({
            val seconds = try {
                c.serverHealth?.uptimeSeconds
            } catch (t: Throwable) {
                null
            }
            healthInFlight = false
            if (seconds == null) return@Thread
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                val h = seconds / 3600
                val m = seconds % 3600 / 60
                val s = seconds % 60
                tv.text = when {
                    h > 0 -> String.format(Locale.ROOT, "%dh %dm %ds", h, m, s)
                    m > 0 -> String.format(Locale.ROOT, "%dm %ds", m, s)
                    else -> String.format(Locale.ROOT, "%ds", s)
                }
            }
        }, "server-uptime").start()
    }
}
