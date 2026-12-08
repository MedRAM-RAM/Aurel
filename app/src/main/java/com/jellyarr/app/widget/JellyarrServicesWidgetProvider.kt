package com.jellyarr.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.JellyfinServerService
import com.jellyarr.app.model.ServiceState
import com.jellyarr.app.services.MediaServiceManager
import com.termux.R

/**
 * Dedicated Android Home Screen Widget for individual Jellyarr media services.
 * Renders glanceable, tappable service logos that dynamically reflect installed
 * availability and live status beacons (running vs stopped), allowing direct one-tap toggling.
 */
class JellyarrServicesWidgetProvider : AppWidgetProvider() {

    private class ServiceEntry(
        val id: String,
        val containerId: Int,
        val tileId: Int,
        val iconId: Int,
        val dotId: Int,
        val brandColor: String,
        val isRow2: Boolean,
    )

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) updateAppWidget(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent == null) return
        val action = intent.action
        Log.d(TAG, "onReceive action=$action")

        // Security: individual service toggles are dispatched strictly via explicit PendingIntents
        // to JellyfinServerService (exported="false"). The broadcast receiver handles only
        // layout refresh and launcher lifecycle events.
        if (ACTION_PIN_WIDGET == action) {
            Log.i(TAG, "Requesting launcher to pin Jellyarr Services widget")
            try {
                val mgr = AppWidgetManager.getInstance(context)
                val provider = ComponentName(context, JellyarrServicesWidgetProvider::class.java)
                if (mgr != null && mgr.isRequestPinAppWidgetSupported) mgr.requestPinAppWidget(provider, null, null)
            } catch (t: Throwable) {
                Log.w(TAG, "requestPinAppWidget error: ${t.message}")
            }
        } else if (ACTION_SERVICES_WIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED == action
        ) {
            updateAllWidgets(context)
        }
    }

    companion object {
        private const val TAG = "JellyarrServicesWidget"

        const val ACTION_SERVICES_WIDGET_UPDATE = "com.jellyarr.app.widget.ACTION_SERVICES_WIDGET_UPDATE"
        const val ACTION_TOGGLE_SERVICE = "com.jellyarr.app.widget.ACTION_TOGGLE_SERVICE"
        const val ACTION_PIN_WIDGET = "com.jellyarr.app.widget.ACTION_PIN_SERVICES_WIDGET"
        const val EXTRA_SERVICE_ID = "com.jellyarr.app.widget.EXTRA_SERVICE_ID"

        private val SERVICES = listOf(
            // Row 1: core and primary indexers / download orchestrators
            ServiceEntry("jellyfin", R.id.svc_container_jellyfin, R.id.svc_tile_jellyfin, R.id.svc_icon_jellyfin, R.id.svc_dot_jellyfin, "#AB03A9", false),
            ServiceEntry("radarr", R.id.svc_container_radarr, R.id.svc_tile_radarr, R.id.svc_icon_radarr, R.id.svc_dot_radarr, "#FF9E20", false),
            ServiceEntry("sonarr", R.id.svc_container_sonarr, R.id.svc_tile_sonarr, R.id.svc_icon_sonarr, R.id.svc_dot_sonarr, "#CCFBFA", false),
            ServiceEntry("prowlarr", R.id.svc_container_prowlarr, R.id.svc_tile_prowlarr, R.id.svc_icon_prowlarr, R.id.svc_dot_prowlarr, "#FFFC8C", false),
            // Row 2: download client
            ServiceEntry("transmission", R.id.svc_container_transmission, R.id.svc_tile_transmission, R.id.svc_icon_transmission, R.id.svc_dot_transmission, "#FF788D", true),
        )

        @JvmStatic
        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_jellyarr_services)
            val jfCtrl = JellyfinController.getInstance()
            val sm = MediaServiceManager.getInstance(context)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

            var row2InstalledCount = 0
            for ((i, entry) in SERVICES.withIndex()) {
                var installed = false
                var running = false
                var starting = false
                var crashed = false

                if (entry.id.equals("jellyfin", ignoreCase = true)) {
                    installed = true
                    if (jfCtrl != null) {
                        val js = jfCtrl.state
                        running = js == JellyfinController.State.RUNNING
                        starting = js == JellyfinController.State.STARTING || js == JellyfinController.State.INITIALIZING
                        crashed = js == JellyfinController.State.CRASHED || js == JellyfinController.State.FAILED ||
                            js == JellyfinController.State.CRASH_LOOP
                    }
                } else if (sm != null) {
                    val ms = sm.getService(entry.id)
                    if (ms != null) {
                        installed = ms.isInstalled
                        running = ms.isRunning
                        starting = ms.isStarting
                        val st = ms.state
                        crashed = st == ServiceState.FAILED || st == ServiceState.ERROR ||
                            st == ServiceState.CRASH_LOOP_PROTECTION || st == ServiceState.UNHEALTHY
                    }
                }

                if (entry.isRow2 && installed) row2InstalledCount++

                if (!installed) {
                    // not installed on this device: hide the whole container
                    views.setViewVisibility(entry.containerId, View.GONE)
                    continue
                }
                views.setViewVisibility(entry.containerId, View.VISIBLE)
                val (tileBg, dot, iconColor) = when {
                    crashed -> Triple(R.drawable.widget_service_tile_bg, R.drawable.widget_status_dot_red, "#FF1744") // red alert
                    running -> Triple(R.drawable.widget_service_tile_active_bg, R.drawable.widget_status_dot_green, entry.brandColor)
                    starting -> Triple(R.drawable.widget_service_tile_bg, R.drawable.widget_status_dot_amber, "#FFD51E")
                    else -> Triple(R.drawable.widget_service_tile_bg, R.drawable.widget_status_dot_grey, "#52525B")
                }
                views.setInt(entry.tileId, "setBackgroundResource", tileBg)
                views.setImageViewResource(entry.dotId, dot)
                views.setInt(entry.iconId, "setColorFilter", Color.parseColor(iconColor))

                // the toggle goes straight to JellyfinServerService through a foreground-service PendingIntent
                val toggle = Intent(context, JellyfinServerService::class.java)
                    .setAction(JellyfinServerService.ACTION_TOGGLE_SERVICE)
                    .putExtra(JellyfinServerService.EXTRA_SERVICE_ID, entry.id)
                val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PendingIntent.getForegroundService(context, 300 + i, toggle, flags)
                } else {
                    PendingIntent.getService(context, 300 + i, toggle, flags)
                }
                views.setOnClickPendingIntent(entry.tileId, pi)
            }

            views.setViewVisibility(R.id.svc_row_2, if (row2InstalledCount == 0) View.GONE else View.VISIBLE)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        /** Refreshes the layout of every active Jellyarr services widget at once. */
        @JvmStatic
        fun updateAllWidgets(context: Context?) {
            if (context == null) return
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, JellyarrServicesWidgetProvider::class.java))
            for (id in ids) updateAppWidget(context, manager, id)
        }
    }
}
