package com.medram.aurelserver.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.termux.R

/**
 * One tile per installed service: its logo, a ring in the colour of its state, and a tap that starts or stops it.
 * Follows the app's theme. Small sizes show logos only; wider ones add the name, taller ones the state.
 */
class AurelServicesWidgetProvider : AppWidgetProvider() {

    private class Tile(val id: String, val container: Int, val tile: Int, val fill: Int, val ring: Int, val icon: Int, val dot: Int, val name: Int, val state: Int)

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) updateAppWidget(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent == null) return
        val action = intent.action
        if (ACTION_PIN_WIDGET == action) {
            try {
                val mgr = AppWidgetManager.getInstance(context)
                if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
                    mgr.requestPinAppWidget(ComponentName(context, AurelServicesWidgetProvider::class.java), null, null)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "requestPinAppWidget error: ${t.message}")
            }
        } else if (ACTION_SERVICES_WIDGET_UPDATE == action || AppWidgetManager.ACTION_APPWIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED == action
        ) {
            updateAllWidgets(context)
        }
    }

    companion object {
        private const val TAG = "AurelServicesWidget"

        const val ACTION_SERVICES_WIDGET_UPDATE = "com.medram.aurelserver.widget.ACTION_SERVICES_WIDGET_UPDATE"
        const val ACTION_TOGGLE_SERVICE = "com.medram.aurelserver.widget.ACTION_TOGGLE_SERVICE"
        const val ACTION_PIN_WIDGET = "com.medram.aurelserver.widget.ACTION_PIN_SERVICES_WIDGET"
        const val EXTRA_SERVICE_ID = "com.medram.aurelserver.widget.EXTRA_SERVICE_ID"

        private val TILES = listOf(
            Tile("jellyfin", R.id.svc_container_jellyfin, R.id.svc_tile_jellyfin, R.id.svc_fill_jellyfin, R.id.svc_ring_jellyfin, R.id.svc_icon_jellyfin, R.id.svc_dot_jellyfin, R.id.svc_name_jellyfin, R.id.svc_state_jellyfin),
            Tile("radarr", R.id.svc_container_radarr, R.id.svc_tile_radarr, R.id.svc_fill_radarr, R.id.svc_ring_radarr, R.id.svc_icon_radarr, R.id.svc_dot_radarr, R.id.svc_name_radarr, R.id.svc_state_radarr),
            Tile("sonarr", R.id.svc_container_sonarr, R.id.svc_tile_sonarr, R.id.svc_fill_sonarr, R.id.svc_ring_sonarr, R.id.svc_icon_sonarr, R.id.svc_dot_sonarr, R.id.svc_name_sonarr, R.id.svc_state_sonarr),
            Tile("prowlarr", R.id.svc_container_prowlarr, R.id.svc_tile_prowlarr, R.id.svc_fill_prowlarr, R.id.svc_ring_prowlarr, R.id.svc_icon_prowlarr, R.id.svc_dot_prowlarr, R.id.svc_name_prowlarr, R.id.svc_state_prowlarr),
            Tile("transmission", R.id.svc_container_transmission, R.id.svc_tile_transmission, R.id.svc_fill_transmission, R.id.svc_ring_transmission, R.id.svc_icon_transmission, R.id.svc_dot_transmission, R.id.svc_name_transmission, R.id.svc_state_transmission),
        )

        @JvmStatic
        fun updateAppWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val kit = WidgetKit
            val box = kit.box(mgr, appWidgetId)
            // names need about 46 dp per tile
            val size = if (box.widthDp < 230) kit.COMPACT else box.size
            val v = RemoteViews(
                context.packageName,
                when (size) {
                    kit.COMPACT -> R.layout.widget_services_s
                    kit.LARGE -> R.layout.widget_services_l
                    else -> R.layout.widget_services_m
                },
            )
            val p = kit.palette(context)
            kit.card(v, p)
            v.setOnClickPendingIntent(R.id.services_widget_root, kit.openApp(context))

            var installed = 0
            var online = 0
            for ((i, t) in TILES.withIndex()) {
                val s = kit.svc(context, t.id)
                if (!s.installed) {
                    v.setViewVisibility(t.container, View.GONE)
                    continue
                }
                installed++
                if (s.cat == 2) online++
                v.setViewVisibility(t.container, View.VISIBLE)
                val color = kit.stateColor(p, s.cat)
                val on = s.cat == 2
                kit.tint(v, t.fill, if (on) p.successBg else p.inner)
                kit.tint(v, t.ring, if (s.cat == 0) p.outline else color)
                kit.tint(v, t.dot, if (s.cat == 0) p.textMuted else color)
                v.setInt(t.icon, "setImageAlpha", if (s.cat == 0) 110 else 255)
                if (t.id == "transmission") v.setImageViewResource(t.icon, com.medram.aurelserver.ui.ServiceLooks.iconRes("transmission"))
                if (size != kit.COMPACT) {
                    v.setTextViewText(t.name, displayName(t.id))
                    v.setTextColor(t.name, if (s.cat == 0) p.textSec else p.text)
                }
                if (size == kit.LARGE) {
                    v.setTextViewText(t.state, kit.catLabel(s.cat))
                    v.setTextColor(t.state, if (s.cat == 0) p.textMuted else color)
                }
                // the tap goes straight to the foreground service (not exported)
                v.setOnClickPendingIntent(t.tile, kit.toggle(context, i, t.id))
            }

            if (size != kit.COMPACT) {
                kit.tint(v, R.id.widget_icon, p.accent)
                v.setTextViewText(R.id.widget_title, kit.tr("خدمات Aurel Server", "Aurel Server services"))
                v.setTextColor(R.id.widget_title, p.text)
                v.setTextViewText(R.id.widget_sub, kit.tr("$online من $installed متصلة", "$online / $installed online"))
                v.setTextColor(R.id.widget_sub, p.textSec)
            }
            try { mgr.updateAppWidget(appWidgetId, v) } catch (t: Throwable) { Log.w(TAG, "updateAppWidget failed: ${t.message}") }
        }

        private fun displayName(id: String): String = when (id) {
            "jellyfin" -> "Jellyfin"
            "radarr" -> "Radarr"
            "sonarr" -> "Sonarr"
            "prowlarr" -> "Prowlarr"
            else -> if (com.medram.aurelserver.services.QBit.activeSlot()) "qBittorrent" else "Transmission"
        }

        /** Refreshes every services widget at once. */
        @JvmStatic
        fun updateAllWidgets(context: Context?) {
            if (context == null) return
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, AurelServicesWidgetProvider::class.java))
            for (id in ids) updateAppWidget(context, manager, id)
        }
    }
}
