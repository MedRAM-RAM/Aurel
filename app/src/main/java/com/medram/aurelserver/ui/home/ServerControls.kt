package com.medram.aurelserver.ui.home

import android.content.Context
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.medram.aurelserver.AppTheme

/**
 * The bottom corner of Home: the Jellyfin server's two round buttons (power starts the server when it is stopped
 * and stops it while it runs; restart only while it runs) and the emergency buttons above them.
 */
class ServerControls(
    ctx: Context,
    private val onStart: Runnable,
    private val onStop: Runnable,
    private val onRestart: Runnable,
    private val onResetCrash: Runnable,
    private val onReinstall: Runnable,
) {
    private var state by mutableIntStateOf(STOPPED)
    private var crashLabel by mutableStateOf<String?>(null)
    private var reinstall by mutableStateOf(false)
    private var reinstallEnabled by mutableStateOf(true)

    /** Put it at the bottom of the screen. */
    @JvmField
    val view: View = composeView(ctx) {
        Dock(crashLabel, reinstall, reinstallEnabled, model(state),
            onCrash = { onResetCrash.run() }, onReinstall = { onReinstall.run() },
            onPower = {
                when (state) {
                    RUNNING -> onStop.run()
                    STOPPED, FAILED -> onStart.run()
                }
            },
            onRestart = { if (state == RUNNING) onRestart.run() })
    }

    private fun model(s: Int): ServerControlsModel {
        val canRestart = s == RUNNING
        return when (s) {
            RUNNING -> ServerControlsModel("Stop server", Color(AppTheme.danger()), Color.White, true, canRestart)
            BUSY -> ServerControlsModel("Working...", Color(AppTheme.card()), Color(AppTheme.warning()), false, canRestart)
            CRASH_LOOP -> ServerControlsModel("Server crashed", Color(AppTheme.card()), Color(AppTheme.danger()), false, canRestart)
            else -> ServerControlsModel("Start server", Color(AppTheme.accent()), Color(AppTheme.onAccent()), true, canRestart)
        }
    }

    /** [s]: one of STOPPED, BUSY, RUNNING, FAILED, CRASH_LOOP. */
    fun render(s: Int) {
        state = s
    }

    /** The crash-loop button: hidden when [label] is null. */
    fun setCrash(label: String?) {
        crashLabel = label
    }

    fun setReinstall(show: Boolean, enabled: Boolean) {
        reinstall = show
        reinstallEnabled = enabled
    }

    companion object {
        const val STOPPED = 0
        const val BUSY = 1
        const val RUNNING = 2
        const val FAILED = 3
        const val CRASH_LOOP = 4
    }
}
