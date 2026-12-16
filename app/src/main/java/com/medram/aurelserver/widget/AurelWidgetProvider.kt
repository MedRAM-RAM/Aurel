package com.medram.aurelserver.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.JellyfinWebActivity
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.services.MediaServiceManager
import com.termux.R
import android.app.PendingIntent

/**
 * The server card on the home screen. It follows the app's theme and changes with its size: one row (state and a
 * start / stop button), a card (address, services online and four buttons), or a tall card that adds the service logos
 * and the live download.
 */
class AurelWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) updateAppWidget(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent == null) return
        val action = intent.action
        // Control actions go to the foreground service through explicit PendingIntents (not exported); this receiver
        // only redraws and answers the launcher's pin request.
        if (ACTION_PIN_WIDGET == action) {
            try {
                val mgr = AppWidgetManager.getInstance(context)
                if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
                    mgr.requestPinAppWidget(ComponentName(context, AurelWidgetProvider::class.java), null, null)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "requestPinAppWidget error: ${t.message}")
            }
        } else if (ACTION_WIDGET_UPDATE == action || AppWidgetManager.ACTION_APPWIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED == action
        ) {
            updateAllWidgets(context)
        }
    }

    companion object {
        private const val TAG = "AurelWidgetProvider"

        const val ACTION_PIN_WIDGET = "com.medram.aurelserver.widget.ACTION_PIN_WIDGET"
        const val ACTION_WIDGET_UPDATE = "com.medram.aurelserver.widget.ACTION_WIDGET_UPDATE"

        @JvmStatic
        fun updateAppWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val kit = WidgetKit
            val box = kit.box(mgr, appWidgetId)
            val size = if (box.widthDp < 150) kit.COMPACT else box.size
            val layout = when (size) {
                kit.COMPACT -> R.layout.widget_status_s
                kit.LARGE -> R.layout.widget_status_l
                else -> R.layout.widget_status_m
            }
            val v = RemoteViews(context.packageName, layout)
            val p = kit.palette(context)
            kit.card(v, p)

            val jf = JellyfinController.getInstance()
            val jfState = jf?.state ?: JellyfinController.State.STOPPED
            val sm = MediaServiceManager.getInstance(context)

            var online = 0
            var installed = 0
            var uptime = 0L
            if (jfState == JellyfinController.State.RUNNING) {
                online++
                // Start time only: serverHealth makes an HTTP call and scans the transcode folder (main thread here).
                val started = jf?.getServerStartTimeMs() ?: 0L
                if (started > 0) uptime = maxOf(0L, (System.currentTimeMillis() - started) / 1000)
            }
            installed++ // Jellyfin is always on the phone
            if (sm != null) {
                for (ms in sm.allServices) {
                    if (ms.manifest.isCore) continue
                    if (ms.isInstalled) installed++
                    if (ms.isRunning) {
                        online++
                        if (ms.uptimeSeconds > uptime) uptime = ms.uptimeSeconds
                    }
                }
            }
            val starting = jfState == JellyfinController.State.STARTING || jfState == JellyfinController.State.INITIALIZING
            val stopping = jfState == JellyfinController.State.STOPPING
            val running = online > 0

            // 0 off, 1 busy, 2 running
            val cat = when {
                running -> 2
                starting || stopping -> 1
                else -> 0
            }
            val stateText = when {
                running -> kit.tr("يعمل", "Running")
                starting -> kit.tr("جارٍ التشغيل", "Starting")
                stopping -> kit.tr("جارٍ الإيقاف", "Stopping")
                else -> kit.tr("متوقف", "Stopped")
            }
            val stateColor = if (cat == 2) p.success else if (cat == 1) p.warning else p.textMuted
            val pillBg = if (cat == 2) p.successBg else if (cat == 1) p.warningBg else p.inner

            kit.tint(v, R.id.widget_icon, p.accent)
            v.setTextColor(R.id.widget_title, p.text)
            v.setTextColor(R.id.widget_status_text, if (size == kit.COMPACT) stateColor else p.text)
            v.setTextViewText(R.id.widget_status_text, stateText)
            kit.tint(v, R.id.widget_dot, stateColor)

            v.setOnClickPendingIntent(R.id.widget_root, kit.openApp(context))

            val startPi = kit.serviceAction(context, 104, JellyfinServerService.ACTION_START_JELLYFIN)
            val restartPi = kit.serviceAction(context, 105, JellyfinServerService.ACTION_RESTART_ALL)
            val stopPi = kit.serviceAction(context, 106, JellyfinServerService.ACTION_STOP_ALL, foreground = false)

            if (size == kit.COMPACT) {
                // One button: stop while the server runs or starts, start otherwise.
                val stopMode = running || starting
                v.setImageViewResource(R.id.btn_toggle_ic, if (stopMode) R.drawable.ic_stop else R.drawable.ic_play)
                kit.tint(v, R.id.btn_toggle_bg, if (stopMode) p.dangerBg else p.accent)
                kit.tint(v, R.id.btn_toggle_ic, if (stopMode) p.danger else p.card)
                v.setOnClickPendingIntent(R.id.btn_toggle, if (stopMode) stopPi else startPi)
                appWidgetUpdate(mgr, appWidgetId, v)
                return
            }

            v.setTextViewText(R.id.widget_sub, if (running) kit.formatUptime(uptime) else kit.tr("الخادم غير مفعّل", "Server is off"))
            v.setTextColor(R.id.widget_sub, p.textSec)
            kit.tint(v, R.id.widget_pill_bg, pillBg)
            v.setTextViewText(
                R.id.widget_text_endpoint,
                if (running) "http://${NetworkUtils.getRawLanIp() ?: "127.0.0.1"}:8096" else kit.tr("اضغط تشغيل لبدء الخدمات", "Press start to launch the services"),
            )
            v.setTextColor(R.id.widget_text_endpoint, p.textSec)
            v.setTextViewText(R.id.widget_text_services, kit.tr("$online من $installed متصلة", "$online / $installed online"))
            v.setTextColor(R.id.widget_text_services, p.text)

            // The four buttons: the one that makes sense now is lit, the others are quiet.
            fun button(bgId: Int, icId: Int, clickId: Int, lit: Boolean, litColor: Int, pi: PendingIntent) {
                kit.tint(v, bgId, p.inner)
                kit.tint(v, icId, if (lit) litColor else p.textMuted)
                v.setOnClickPendingIntent(clickId, pi)
            }
            button(R.id.btn_start_bg, R.id.btn_start_ic, R.id.btn_start, !running && !starting, p.accent, startPi)
            button(R.id.btn_restart_bg, R.id.btn_restart_ic, R.id.btn_restart, running, p.warning, restartPi)
            button(R.id.btn_stop_bg, R.id.btn_stop_ic, R.id.btn_stop, running || starting, p.danger, stopPi)
            val web = Intent(context, JellyfinWebActivity::class.java)
                .putExtra(JellyfinWebActivity.EXTRA_URL, "http://127.0.0.1:8096")
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            button(
                R.id.btn_web_bg, R.id.btn_web_ic, R.id.btn_web, running, p.accent,
                PendingIntent.getActivity(context, 101, web, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )

            if (size == kit.LARGE) {
                for ((i, id) in kit.SERVICE_IDS.withIndex()) {
                    val s = kit.svc(context, id)
                    val chip = chipIds[id] ?: continue
                    if (!s.installed) {
                        v.setViewVisibility(chip[0], View.GONE)
                        continue
                    }
                    v.setViewVisibility(chip[0], View.VISIBLE)
                    kit.tint(v, chip[1], p.inner)
                    kit.tint(v, chip[2], kit.stateColor(p, s.cat))
                    v.setInt(chip[3], "setImageAlpha", if (s.cat == 0) 110 else 255)
                    v.setOnClickPendingIntent(chip[0], kit.toggle(context, i, id))
                }
                val dl = DownloadFeed.snapshot
                if (dl.active && dl.items.isNotEmpty()) {
                    val top = dl.items[0]
                    v.setViewVisibility(R.id.widget_download_container, View.VISIBLE)
                    kit.tint(v, R.id.widget_download_icon, p.accent)
                    v.setTextViewText(R.id.widget_download_text, "${top.name}  ${Math.round(top.fraction * 100)}%")
                    v.setTextColor(R.id.widget_download_text, p.textSec)
                    v.setTextViewText(R.id.widget_download_speed, kit.formatSpeed(dl.totalRate))
                    v.setTextColor(R.id.widget_download_speed, p.text)
                    v.setImageViewBitmap(R.id.widget_download_bar, kit.bar(top.fraction, p.accent, p.inner))
                } else {
                    v.setViewVisibility(R.id.widget_download_container, View.GONE)
                }
            }

            DownloadFeed.sync(context)
            appWidgetUpdate(mgr, appWidgetId, v)
        }

        private fun appWidgetUpdate(mgr: AppWidgetManager, id: Int, v: RemoteViews) {
            try { mgr.updateAppWidget(id, v) } catch (t: Throwable) { Log.w(TAG, "updateAppWidget failed: ${t.message}") }
        }

        /** container, fill, ring, logo of each service chip in the tall layout. */
        private val chipIds: Map<String, IntArray> = mapOf(
            "jellyfin" to intArrayOf(R.id.chip_jellyfin, R.id.chip_jellyfin_fill, R.id.chip_jellyfin_ring, R.id.chip_jellyfin_logo),
            "radarr" to intArrayOf(R.id.chip_radarr, R.id.chip_radarr_fill, R.id.chip_radarr_ring, R.id.chip_radarr_logo),
            "sonarr" to intArrayOf(R.id.chip_sonarr, R.id.chip_sonarr_fill, R.id.chip_sonarr_ring, R.id.chip_sonarr_logo),
            "prowlarr" to intArrayOf(R.id.chip_prowlarr, R.id.chip_prowlarr_fill, R.id.chip_prowlarr_ring, R.id.chip_prowlarr_logo),
            "transmission" to intArrayOf(R.id.chip_transmission, R.id.chip_transmission_fill, R.id.chip_transmission_ring, R.id.chip_transmission_logo),
        )

        /** Redraws the server card, the downloads card and the services tiles. */
        @JvmStatic
        fun updateAllWidgets(context: Context?) {
            if (context == null) return
            try {
                refreshStatusWidgets(context)
                AurelDownloadsWidgetProvider.updateAll(context)
                AurelServicesWidgetProvider.updateAllWidgets(context)
            } catch (t: Throwable) {
                Log.w(TAG, "updateAllWidgets failed: ${t.message}")
            }
        }

        /** Download progress changed: only the cards that show it. */
        internal fun refreshDownloadViews(context: Context) {
            try {
                refreshStatusWidgets(context)
                AurelDownloadsWidgetProvider.updateAll(context)
            } catch (t: Throwable) {
                Log.w(TAG, "refreshDownloadViews failed: ${t.message}")
            }
        }

        private fun refreshStatusWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            for (id in mgr.getAppWidgetIds(ComponentName(context, AurelWidgetProvider::class.java))) updateAppWidget(context, mgr, id)
        }
    }
}
