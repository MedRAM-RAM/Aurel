package com.jellyarr.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.jellyarr.app.JellyarrActivity
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.JellyfinServerService
import com.jellyarr.app.JellyfinWebActivity
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.NetworkUtils
import com.jellyarr.app.services.MediaServiceManager
import com.termux.R
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Android Home Screen Widget Provider for Jellyarr.
 * Provides glanceable server status, live endpoint details, active companion services,
 * real-time runtime/uptime counters, and quick controls (START, RESTART, STOP, WEB UI).
 */
class JellyarrWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) updateAppWidget(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent == null) return
        val action = intent.action
        Log.d(TAG, "onReceive action=$action")

        // Security: Widget control actions are executed strictly via explicit PendingIntents
        // to JellyfinServerService (exported="false"). The broadcast receiver handles only
        // layout refresh and launcher lifecycle events.
        if (ACTION_PIN_WIDGET == action) {
            Log.i(TAG, "Requesting launcher to pin Jellyarr widget")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val mgr = AppWidgetManager.getInstance(context)
                    val provider = ComponentName(context, JellyarrWidgetProvider::class.java)
                    if (mgr != null && mgr.isRequestPinAppWidgetSupported) mgr.requestPinAppWidget(provider, null, null)
                } catch (t: Throwable) {
                    Log.w(TAG, "requestPinAppWidget error: ${t.message}")
                }
            }
        } else if (ACTION_WIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_UPDATE == action ||
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED == action
        ) {
            updateAllWidgets(context)
        }
    }

    private class DownloadSnapshot(
        val isDownloading: Boolean,
        val dlCount: Int,
        val totalRate: Long,
        val topName: String?,
        val topPct: Double,
    )

    /** Everything the status card shows for one state. */
    private class Look(
        val dot: Int,
        val status: String, val statusColor: String,
        val uptime: String, val uptimeColor: String,
        val endpoint: String, val endpointColor: String,
        val services: String, val servicesColor: String,
        val detail: String, val detailColor: String,
        val start: String, val restart: String, val stop: String, val web: String,
    )

    companion object {
        private const val TAG = "JellyarrWidgetProvider"

        const val ACTION_START_JELLYFIN = "com.jellyarr.app.widget.ACTION_START_JELLYFIN"
        const val ACTION_START_ALL = "com.jellyarr.app.widget.ACTION_START_ALL"
        const val ACTION_RESTART_ALL = "com.jellyarr.app.widget.ACTION_RESTART_ALL"
        const val ACTION_STOP_ALL = "com.jellyarr.app.widget.ACTION_STOP_ALL"
        const val ACTION_PIN_WIDGET = "com.jellyarr.app.widget.ACTION_PIN_WIDGET"
        const val ACTION_TOGGLE_SERVER = "com.jellyarr.app.widget.ACTION_TOGGLE_SERVER"
        const val ACTION_WIDGET_UPDATE = "com.jellyarr.app.widget.ACTION_WIDGET_UPDATE"

        @Volatile private var lastDownload: DownloadSnapshot? = null
        private val handler = Handler(Looper.getMainLooper())
        private var pollRunnable: Runnable? = null
        private val async = Executors.newSingleThreadExecutor()
        @Volatile private var polling = false

        private const val MUTED = "#52525B"

        @JvmStatic
        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_jellyarr_status)

            val controller = JellyfinController.getInstance()
            val serviceManager = MediaServiceManager.getInstance(context)
            val jfState = controller?.state ?: JellyfinController.State.STOPPED

            // Active services and detailed companion runtime info
            val running = ArrayList<String>()
            val details = ArrayList<String>()

            var serverUptimeSec = 0L
            if (controller != null && jfState == JellyfinController.State.RUNNING) {
                serverUptimeSec = controller.serverHealth.uptimeSeconds
                running.add("Jellyfin")
                details.add("● Jellyfin:8096 (${if (serverUptimeSec > 0) formatShortTime(serverUptimeSec) else "up"})")
            }

            var totalInstalled = 1 // Jellyfin is core installed
            if (serviceManager != null) {
                for (ms in serviceManager.allServices) {
                    if (ms.manifest.isCore) continue
                    if (ms.isInstalled) totalInstalled++
                    if (ms.isRunning) {
                        running.add(ms.displayName)
                        var compSec = ms.uptimeSeconds
                        if (compSec <= 0 && serverUptimeSec > 0) compSec = serverUptimeSec
                        else if (compSec > serverUptimeSec) serverUptimeSec = compSec
                        val up = if (compSec > 0) formatShortTime(compSec) else "up"
                        details.add("● ${ms.displayName}:${ms.manifest.defaultPort} ($up)")
                    }
                }
            }

            val isStarting = jfState == JellyfinController.State.STARTING || jfState == JellyfinController.State.INITIALIZING
            val isStopping = jfState == JellyfinController.State.STOPPING

            val look = when {
                running.isNotEmpty() -> {
                    // two companions per line, each with its own runtime
                    val sb = StringBuilder()
                    for (i in details.indices) {
                        sb.append(details[i])
                        if (i < details.size - 1) sb.append(if (i % 2 == 1) "\n" else "   ")
                    }
                    Look(
                        R.drawable.widget_status_dot_green,
                        "RUNNING", "#10B981",
                        formatUptime(serverUptimeSec), "#34D399",
                        "http://${lanAddress()}", "#38BDF8",
                        "${running.size} / $totalInstalled Services Online", "#E4E4E7",
                        sb.toString(), "#A1A1AA",
                        MUTED, "#F59E0B", "#E11D48", "#38BDF8",
                    )
                }
                isStarting -> Look(
                    R.drawable.widget_status_dot_amber,
                    "STARTING...", "#F59E0B",
                    "BOOTING", "#F59E0B",
                    "Initializing media stack...", "#A1A1AA",
                    "Services starting up...", "#71717A",
                    "Binding ports & launching daemons", MUTED,
                    MUTED, "#F59E0B", "#E11D48", MUTED,
                )
                isStopping -> Look(
                    R.drawable.widget_status_dot_amber,
                    "STOPPING...", "#F97316",
                    "--:--:--", MUTED,
                    "Terminating services...", "#71717A",
                    "Flushing sessions & state", "#71717A",
                    "Releasing process locks and network sockets", MUTED,
                    MUTED, MUTED, MUTED, MUTED,
                )
                else -> Look(
                    R.drawable.widget_status_dot_red,
                    "STOPPED", "#71717A",
                    "--:--:--", MUTED,
                    "Server offline", "#71717A",
                    "All services offline (0/$totalInstalled Active)", MUTED,
                    "Tap START to boot Jellyfin & companion daemons", "#3F3F46",
                    "#FFFFFF", MUTED, MUTED, MUTED,
                )
            }
            views.setImageViewResource(R.id.widget_dot, look.dot)
            fun text(id: Int, s: String, color: String) {
                views.setTextViewText(id, s)
                views.setTextColor(id, Color.parseColor(color))
            }
            text(R.id.widget_status_text, look.status, look.statusColor)
            text(R.id.widget_uptime, look.uptime, look.uptimeColor)
            text(R.id.widget_text_endpoint, look.endpoint, look.endpointColor)
            text(R.id.widget_text_services, look.services, look.servicesColor)
            text(R.id.widget_text_services_detail, look.detail, look.detailColor)
            views.setTextColor(R.id.widget_btn_start, Color.parseColor(look.start))
            views.setTextColor(R.id.widget_btn_restart, Color.parseColor(look.restart))
            views.setTextColor(R.id.widget_btn_stop, Color.parseColor(look.stop))
            views.setTextColor(R.id.widget_btn_web, Color.parseColor(look.web))

            // Live download beacon (visible only while downloading)
            val dl = lastDownload
            if (dl != null && dl.isDownloading) {
                views.setViewVisibility(R.id.widget_download_container, View.VISIBLE)
                views.setTextViewText(R.id.widget_download_text, "${dl.dlCount} DL (${Math.round(dl.topPct * 100)}%) ${dl.topName ?: ""}")
                views.setTextViewText(R.id.widget_download_speed, formatSpeed(dl.totalRate))
            } else {
                views.setViewVisibility(R.id.widget_download_container, View.GONE)
            }

            // Background download polling while Transmission runs
            if (serviceManager != null) {
                val tr = serviceManager.getService("transmission")
                if (tr != null && tr.isRunning) startDownloadPollingIfRunning(context.applicationContext) else stopDownloadPolling()
            }

            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

            // Tap the card -> main dashboard
            val open = Intent(context, JellyarrActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 100, open, flags))

            fun foreground(code: Int, action: String): PendingIntent {
                val i = Intent(context, JellyfinServerService::class.java).setAction(action)
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) PendingIntent.getForegroundService(context, code, i, flags)
                else PendingIntent.getService(context, code, i, flags)
            }
            views.setOnClickPendingIntent(R.id.widget_btn_start, foreground(104, JellyfinServerService.ACTION_START_JELLYFIN))
            views.setOnClickPendingIntent(R.id.widget_btn_restart, foreground(105, JellyfinServerService.ACTION_RESTART_ALL))
            val stop = Intent(context, JellyfinServerService::class.java).setAction(JellyfinServerService.ACTION_STOP_ALL)
            views.setOnClickPendingIntent(R.id.widget_btn_stop, PendingIntent.getService(context, 106, stop, flags))

            val web = Intent(context, JellyfinWebActivity::class.java)
                .putExtra(JellyfinWebActivity.EXTRA_URL, "http://127.0.0.1:8096")
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(R.id.widget_btn_web, PendingIntent.getActivity(context, 101, web, flags))

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        @JvmStatic
        fun updateAllWidgets(context: Context?) {
            if (context == null) return
            try {
                refreshStatusWidgets(context)
                JellyarrServicesWidgetProvider.updateAllWidgets(context)
            } catch (t: Throwable) {
                Log.w(TAG, "updateAllWidgets failed: ${t.message}")
            }
        }

        private fun refreshStatusWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, JellyarrWidgetProvider::class.java))
            for (id in ids) updateAppWidget(context, mgr, id)
        }

        private fun formatUptime(sec: Long): String {
            if (sec <= 0) return "--:--:--"
            return String.format(Locale.ROOT, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
        }

        private fun formatShortTime(sec: Long): String {
            if (sec <= 0) return "<1m"
            val h = sec / 3600
            val m = (sec % 3600) / 60
            val s = sec % 60
            return if (h > 0) String.format(Locale.ROOT, "%dh %02dm", h, m) else String.format(Locale.ROOT, "%dm %02ds", m, s)
        }

        private fun lanAddress(): String = "${NetworkUtils.getRawLanIp() ?: "127.0.0.1"}:8096"

        @JvmStatic
        fun formatSpeed(bytesPerSec: Long): String = when {
            bytesPerSec <= 0 -> "0 B/s"
            bytesPerSec < 1024 -> "$bytesPerSec B/s"
            bytesPerSec < 1024 * 1024 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
            else -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
        }

        @JvmStatic
        @Synchronized
        fun startDownloadPollingIfRunning(appContext: Context) {
            if (polling) return
            polling = true
            scheduleNextDownloadPoll(appContext, 0)
        }

        @JvmStatic
        @Synchronized
        fun stopDownloadPolling() {
            polling = false
            pollRunnable?.let { handler.removeCallbacks(it) }
            pollRunnable = null
            if (lastDownload?.isDownloading == true) lastDownload = DownloadSnapshot(false, 0, 0, null, 0.0)
        }

        @JvmStatic
        fun scheduleDownloadAutoRefresh(context: Context?) {
            if (context != null) startDownloadPollingIfRunning(context.applicationContext)
        }

        private fun scheduleNextDownloadPoll(appContext: Context, delayMs: Long) {
            if (!polling) return
            pollRunnable?.let { handler.removeCallbacks(it) }
            val job = Runnable {
                if (!polling) return@Runnable
                async.execute {
                    try {
                        val tr = MediaServiceManager.getInstance(appContext)?.getService("transmission")
                        if (tr == null || !tr.isRunning) {
                            stopDownloadPolling()
                            handler.post { updateStatusWidgetsOnly(appContext) }
                            return@execute
                        }
                        val torrents = MediaStorageManager.getInstance(appContext)?.queryTransmissionTorrents()
                        var dlCount = 0
                        var totalRate = 0L
                        var topName: String? = null
                        var topPct = 0.0
                        for (t in torrents.orEmpty()) {
                            if (t.lifecycleState == MediaStorageManager.DownloadLifecycleState.DOWNLOADING ||
                                t.rateDownload > 0 || (t.status == 4 && t.percentDone < 1.0)
                            ) {
                                dlCount++
                                totalRate += t.rateDownload
                                if (topName == null) {
                                    topName = t.name ?: "Torrent #${t.id}"
                                    topPct = t.percentDone
                                }
                            }
                        }
                        val was = lastDownload?.isDownloading == true
                        val now = dlCount > 0
                        lastDownload = DownloadSnapshot(now, dlCount, totalRate, topName, topPct)
                        if (now || was) handler.post { updateStatusWidgetsOnly(appContext) }
                        // every second while downloading, every 4 seconds while Transmission is idle
                        val next = if (now) 1000L else 4000L
                        handler.post { scheduleNextDownloadPoll(appContext, next) }
                    } catch (t: Throwable) {
                        Log.d(TAG, "Download polling exception: ${t.message}")
                        handler.post { scheduleNextDownloadPoll(appContext, 5000) }
                    }
                }
            }
            pollRunnable = job
            handler.postDelayed(job, delayMs)
        }

        private fun updateStatusWidgetsOnly(context: Context) {
            try {
                refreshStatusWidgets(context)
            } catch (t: Throwable) {
                Log.w(TAG, "updateStatusWidgetsOnly failed: ${t.message}")
            }
        }
    }
}
