package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinController.StartupStage
import com.medram.aurelserver.services.MediaServiceManager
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

    /** What the hero and the startup card draw; [render] fills it. */
    class Step(val label: String, val state: Int)   // 0 waiting, 1 in progress, 2 ready

    private var badgeText by mutableStateOf("SERVER STOPPED")
    private var badgeColor by mutableIntStateOf(AppTheme.textSecondary())
    private var uptimeText by mutableStateOf("0s")
    private var cardShown by mutableStateOf(false)
    private var cardTitle by mutableStateOf("Starting Aurel Server Server")
    private var cardBusy by mutableStateOf(true)
    private var stageSteps by mutableStateOf<List<Step>>(emptyList())
    private var companionSteps by mutableStateOf<List<Step>>(emptyList())

    private var headerProgress: ProgressBar? = null
    private var headerBanner: TextView? = null

    private var completedAt = 0L
    private var lastActivityAt = 0L
    @Volatile private var healthInFlight = false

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

    fun buildHero(): View = composeView(act) { Hero(badgeText, badgeColor, uptimeText) }

    fun buildStartupCard(): View = composeView(act) {
        if (cardShown) StartupCard(cardTitle, cardBusy, stageSteps, companionSteps)
    }

    private fun step(label: String, done: Boolean, active: Boolean) = Step(label, if (done) 2 else if (active) 1 else 0)

    /** One startup row per installed companion service. Returns (any starting, any still waiting). */
    private fun updateCompanionRows(): Pair<Boolean, Boolean> {
        val installed = runCatching {
            MediaServiceManager.getInstance(act).allServices.filter { !"jellyfin".equals(it.id, ignoreCase = true) && it.isInstalled }
        }.getOrDefault(emptyList())
        var starting = false
        var waiting = false
        val rows = ArrayList<Step>()
        for (s in installed) {
            val running = s.isRunning
            val busy = s.isStarting
            if (busy) starting = true
            if (!running && !busy) waiting = true
            rows.add(step(s.manifest.displayName, running, busy))
        }
        companionSteps = rows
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
        badgeText = text
        badgeColor = color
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

        cardShown = show
        if (show) {
            cardTitle = if (starting) "Starting Aurel Server Server..." else if (anyBusy) "Starting companion services..." else "Aurel Server Server Ready"
            cardBusy = anyBusy || starting
            val msg = c.bootstrapProgressMessage
            val pct = c.bootstrapProgressPercent
            val running = state == JellyfinController.State.RUNNING
            fun after(s: StartupStage) = stage.ordinal > s.ordinal || running
            val runtimeDone = initialized || pct == 100 || after(StartupStage.STARTING_RUNTIME)
            val label1 = if (!msg.isNullOrEmpty()) "1. $msg ($pct%)"
            else if (initialized) "1. Runtime environment ready" else "1. Starting runtime environment"
            stageSteps = if (starting || justReady) listOf(
                step(label1, runtimeDone, !runtimeDone && (stage == StartupStage.STARTING_RUNTIME || state == JellyfinController.State.INITIALIZING)),
                step("2. Launching Aurel Server core server process", after(StartupStage.LAUNCHING_SERVER), stage == StartupStage.LAUNCHING_SERVER && !running),
                step("3. Waiting for server (binding port 8096)", after(StartupStage.WAITING_FOR_SERVER), stage == StartupStage.WAITING_FOR_SERVER && !running),
                step("4. Checking readiness & migrating database", after(StartupStage.CHECKING_READINESS), stage == StartupStage.CHECKING_READINESS && !running),
                step("5. Ready (Server running)", stage == StartupStage.READY || running, false),
            ) else emptyList()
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
                uptimeText = when {
                    h > 0 -> String.format(Locale.ROOT, "%dh %dm %ds", h, m, s)
                    m > 0 -> String.format(Locale.ROOT, "%dm %ds", m, s)
                    else -> String.format(Locale.ROOT, "%ds", s)
                }
            }
        }, "server-uptime").start()
    }
}
