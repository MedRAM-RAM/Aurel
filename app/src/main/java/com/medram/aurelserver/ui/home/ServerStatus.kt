package com.medram.aurelserver.ui.home

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ProgressBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinController.StartupStage
import com.medram.aurelserver.JellyfinController.State
import com.medram.aurelserver.ui.F

/**
 * What the app says about the Jellyfin server: the text and the bulbs of the sign on Home ([sign]) and the slim loading
 * bar under the header of the other screens. [render] is called on every state change and, while the server is starting,
 * every 500 ms.
 */
class ServerStatus(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController?
        fun isSetupShowing(): Boolean
        fun setChromeForSetup(active: Boolean)
        /** Home has the sign, which shows the same progress. */
        fun isHomeShowing(): Boolean
        /** Re-render everything that depends on the server state (the poller calls this). */
        fun renderCurrentState()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poller = Runnable { host.renderCurrentState() }

    var sign by mutableStateOf(SignState(SignState.Power.OFF, "Stopped", OFF_NOTE, 0f))
        private set

    private var uptime = -1L
    private var headerProgress: ProgressBar? = null
    @Volatile private var healthInFlight = false

    /** The slim bar the activity put under its header. */
    fun bindHeader(progress: ProgressBar?) {
        headerProgress = progress
    }

    fun pollSoon(delayMs: Long) {
        handler.removeCallbacks(poller)
        handler.postDelayed(poller, delayMs)
    }

    fun stopPolling() = handler.removeCallbacks(poller)

    fun render(c: JellyfinController) {
        val state = c.state
        if (state != State.RUNNING) uptime = -1L
        sign = signFor(state, c.startupStage, c.bootstrapProgressMessage, c.bootstrapProgressPercent, uptime)
        renderHeaderBar(state)
        if (state == State.INITIALIZING || state == State.STARTING) pollSoon(500)
        refreshHealth()
    }

    /** The slim loading bar under the header (hidden on the setup screen and on Home, which show it themselves). */
    private fun renderHeaderBar(state: State) {
        val bar = headerProgress ?: return
        val setup = host.isSetupShowing()
        if (setup) host.setChromeForSetup(true)
        val loading = !setup && !host.isHomeShowing() && (state == State.INITIALIZING || state == State.STARTING)
        bar.visibility = if (loading) View.VISIBLE else View.GONE
        if (!loading) return
        val value = (sign.progress * 100).toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) bar.setProgress(value, true) else bar.progress = value
    }

    /** Re-reads the uptime, one probe at a time (the Home poller and USB events call this). */
    fun refreshHealth() {
        val c = host.controller() ?: return
        if (healthInFlight || c.state != State.RUNNING) return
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
                if (act.isFinishing || act.isDestroyed || c.state != State.RUNNING) return@runOnUiThread
                uptime = seconds.toLong()
                sign = signFor(State.RUNNING, c.startupStage, null, 0, uptime)
            }
        }, "server-uptime").start()
    }

    companion object {
        private const val OFF_NOTE = "Turn it on to watch your library on every screen at home."

        /** The sign for a server [state]; [message] and [percent] are the first-start installation's own progress. */
        internal fun signFor(state: State, stage: StartupStage, message: String?, percent: Int, uptimeSeconds: Long): SignState = when (state) {
            State.RUNNING -> SignState(SignState.Power.ON, "Running",
                if (uptimeSeconds < 60) "Your library is ready." else F.tf("Up for {0}", F.duration(uptimeSeconds)), 1f)
            State.INITIALIZING, State.STARTING -> {
                val installing = state == State.INITIALIZING && !message.isNullOrEmpty()
                val (progress, note) = when {
                    installing -> percent.coerceIn(3, 95) / 100f to "$message"
                    stage == StartupStage.LAUNCHING_SERVER -> 0.45f to "Starting the library server"
                    stage == StartupStage.WAITING_FOR_SERVER -> 0.65f to "Waiting for the server to answer"
                    stage == StartupStage.CHECKING_READINESS -> 0.85f to "Opening your library"
                    stage == StartupStage.READY -> 1f to "Your library is ready."
                    else -> 0.2f to "Preparing the server"
                }
                SignState(SignState.Power.STARTING, "Starting", note, progress)
            }
            State.STOPPING -> SignState(SignState.Power.STOPPING, "Stopping", "Closing your library safely", 0f)
            State.CRASH_LOOP -> SignState(SignState.Power.CRASH_LOOP, "Stopped", FAILED_NOTE, 0f)
            State.CRASHED, State.FAILED -> SignState(SignState.Power.FAILED, "Stopped", FAILED_NOTE, 0f)
            else -> SignState(SignState.Power.OFF, "Stopped", OFF_NOTE, 0f)
        }

        private const val FAILED_NOTE = "Something went wrong. The reason is below."
    }
}
