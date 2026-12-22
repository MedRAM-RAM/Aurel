package com.medram.aurelserver

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.termux.R

/**
 * Native Android Quick Settings Tile for Aurel Server.
 *
 * Exactly ONE tile representing Aurel Server's Jellyfin media server.
 *  - Branding: Aurel Server logo (no Jellyfin branding).
 *  - Function: 1-tap start / stop toggle of the Jellyfin server.
 *  - State synchronization: live reflection of the JellyfinController state.
 *  - Long-press: launches AurelActivity via QS_TILE_PREFERENCES.
 *
 * Android 10+ adds dynamic subtitles, 11+ state descriptions, 12+ background launch exemption and 13+ the in-app
 * request to add the tile.
 */
class AurelQuickSettingsTileService : TileService(), JellyfinController.Listener {

    enum class DesiredAction { START, STOP, NONE }

    class TilePresentation(
        @JvmField val state: Int,
        @JvmField val label: String,
        @JvmField val subtitle: String,
        @JvmField val contentDescription: String,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isListeningNow = false

    // -- Lifecycle -------------------------------------------------------------

    override fun onTileAdded() {
        super.onTileAdded()
        Log.i(TAG, "Quick Settings tile added to panel")
        updateTileForState(JellyfinController.getInstance()?.state ?: JellyfinController.State.STOPPED)
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        Log.i(TAG, "Quick Settings tile removed from panel")
        isListeningNow = false
        JellyfinController.getInstance()?.removeListener(this)
    }

    override fun onStartListening() {
        super.onStartListening()
        isListeningNow = true
        Log.d(TAG, "Tile became visible in Quick Settings panel")
        val controller = JellyfinController.getInstance()
        controller?.addListener(this)
        updateTileForState(controller?.state ?: JellyfinController.State.STOPPED)
    }

    override fun onStopListening() {
        super.onStopListening()
        isListeningNow = false
        Log.d(TAG, "Tile no longer visible in Quick Settings panel")
        JellyfinController.getInstance()?.removeListener(this)
    }

    // -- Interaction -----------------------------------------------------------

    override fun onClick() {
        super.onClick()
        val now = SystemClock.elapsedRealtime()
        if (!isClickAllowed(now, lastClickTime)) {
            Log.d(TAG, "Ignoring rapid repeated click (debounced)")
            return
        }
        lastClickTime = now

        val controller = JellyfinController.getInstance()
        if (controller == null) {
            Log.w(TAG, "JellyfinController is null; cannot process tile click")
            return
        }

        val currentState = controller.state
        val action = resolveNextAction(currentState)
        Log.i(TAG, "Quick Settings tile tapped. Current server state: $currentState -> Action: $action")
        val tile = qsTile

        when (action) {
            DesiredAction.STOP -> {
                // immediate transitional feedback, then stop through the foreground service
                if (tile != null) applyTransitionalState(tile, "Stopping", "The server is stopping.")
                startService(Intent(this, JellyfinServerService::class.java).setAction(JellyfinServerService.ACTION_STOP_JELLYFIN))
            }
            DesiredAction.START -> {
                if (tile != null) applyTransitionalState(tile, "Starting", "The server is starting.")
                // started through the foreground service so it holds the wake locks and shows its notification
                val start = Intent(this, JellyfinServerService::class.java).setAction(JellyfinServerService.ACTION_START_JELLYFIN)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(start) else startService(start)
            }
            DesiredAction.NONE -> Log.d(TAG, "Server is currently transitional ($currentState). Tap ignored.")
        }
    }

    // -- State Synchronization -------------------------------------------------

    override fun onServerChanged(state: JellyfinController.State) {
        if (!isListeningNow) return
        mainHandler.post { updateTileForState(state) }
    }

    private fun applyTransitionalState(tile: Tile, subtitle: String, contentDescription: String) {
        tile.state = Tile.STATE_UNAVAILABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = I18n.tr(subtitle)
            tile.contentDescription = I18n.tr(contentDescription)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = I18n.tr(contentDescription)
        try {
            tile.updateTile()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to apply transitional state to tile: ${t.message}")
        }
    }

    fun updateTileForState(state: JellyfinController.State?) {
        val tile = qsTile ?: return
        val p = computePresentation(state)
        tile.state = p.state
        tile.label = p.label
        tile.icon = Icon.createWithResource(this, R.drawable.ic_aurel_logo)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = I18n.tr(p.subtitle)
            tile.contentDescription = I18n.tr(p.contentDescription)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = I18n.tr(p.contentDescription)
        try {
            tile.updateTile()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to update QS tile: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "AurelQSTile"

        const val STATE_UNAVAILABLE = 0 // Tile.STATE_UNAVAILABLE
        const val STATE_INACTIVE = 1 // Tile.STATE_INACTIVE
        const val STATE_ACTIVE = 2 // Tile.STATE_ACTIVE

        const val CLICK_DEBOUNCE_MS = 1000L
        @Volatile private var lastClickTime = 0L

        // -- Pure logic helpers (visible for testing) ----------------------------

        @JvmStatic
        fun computePresentation(state: JellyfinController.State?): TilePresentation {
            val label = "Aurel Server"
            val stopped = TilePresentation(STATE_INACTIVE, label, "Stopped", "The server is off. Tap to start it.")
            return when (state) {
                JellyfinController.State.RUNNING ->
                    TilePresentation(STATE_ACTIVE, label, "Running", "The server is on. Tap to stop it.")
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING ->
                    TilePresentation(STATE_UNAVAILABLE, label, "Starting", "The server is starting.")
                JellyfinController.State.STOPPING ->
                    TilePresentation(STATE_UNAVAILABLE, label, "Stopping", "The server is stopping.")
                JellyfinController.State.FAILED, JellyfinController.State.CRASHED, JellyfinController.State.CRASH_LOOP ->
                    TilePresentation(STATE_INACTIVE, label, "Failed", "The server stopped with an error. Tap to start it again.")
                else -> stopped
            }
        }

        @JvmStatic
        fun resolveNextAction(state: JellyfinController.State?): DesiredAction = when (state) {
            JellyfinController.State.RUNNING -> DesiredAction.STOP
            // transitional: ignore the tap to prevent race conditions
            JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING, JellyfinController.State.STOPPING -> DesiredAction.NONE
            else -> DesiredAction.START
        }

        @JvmStatic
        fun isClickAllowed(now: Long, lastClickTime: Long): Boolean = (now - lastClickTime) >= CLICK_DEBOUNCE_MS

        // -- Static invocation helpers ---------------------------------------------

        /**
         * Asks System UI for a tile update. When the tile is visible in Quick Settings, System UI will call
         * onStartListening().
         */
        @JvmStatic
        fun requestTileUpdate(context: Context?) {
            if (context == null) return
            try {
                val app = context.applicationContext
                TileService.requestListeningState(app, ComponentName(app, AurelQuickSettingsTileService::class.java))
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to request tile listening state: ${t.message}")
            }
        }

        /** Asks the system to prompt the user to add the Aurel Server tile to Quick Settings (Android 13+). */
        @JvmStatic
        fun requestAddTile(context: Context?, onSuccess: Runnable?, onFailure: Runnable?) {
            if (context == null) {
                onFailure?.run()
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    val sbm = context.getSystemService(StatusBarManager::class.java)
                    if (sbm != null) {
                        sbm.requestAddTileService(
                            ComponentName(context, AurelQuickSettingsTileService::class.java),
                            "Aurel Server",
                            Icon.createWithResource(context, R.drawable.ic_aurel_logo),
                            context.mainExecutor,
                        ) { resultCode ->
                            if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ||
                                resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                            ) onSuccess?.run() else onFailure?.run()
                        }
                        return
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "StatusBarManager.requestAddTileService failed: ${t.message}")
                }
            }
            onFailure?.run()
        }
    }
}
