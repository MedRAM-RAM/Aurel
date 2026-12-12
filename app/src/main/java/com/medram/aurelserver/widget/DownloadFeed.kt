package com.medram.aurelserver.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.services.MediaServiceManager
import java.util.concurrent.Executors

/**
 * What Transmission is downloading, for the status and downloads widgets. Polled only while Transmission runs and at least
 * one of those widgets is on a home screen: every second while something downloads, every 4 seconds while idle.
 */
internal object DownloadFeed {
    private const val TAG = "DownloadFeed"

    class Item(val name: String, val fraction: Double)

    class Snapshot(val active: Boolean, val count: Int, val totalRate: Long, val items: List<Item>)

    private val EMPTY = Snapshot(false, 0, 0, emptyList())

    @Volatile var snapshot: Snapshot = EMPTY
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var job: Runnable? = null
    @Volatile private var polling = false

    private fun hasWidgets(ctx: Context): Boolean {
        val m = AppWidgetManager.getInstance(ctx) ?: return false
        return m.getAppWidgetIds(ComponentName(ctx, JellyarrWidgetProvider::class.java)).isNotEmpty() ||
            m.getAppWidgetIds(ComponentName(ctx, JellyarrDownloadsWidgetProvider::class.java)).isNotEmpty()
    }

    /** Starts or stops the polling to match Transmission and the widgets that exist. Cheap; call it from every update. */
    @Synchronized
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        val tr = MediaServiceManager.getInstance(app)?.getService("transmission")
        if (tr != null && tr.isRunning && hasWidgets(app)) {
            if (!polling) {
                polling = true
                next(app, 0)
            }
        } else {
            stop()
        }
    }

    @Synchronized
    fun stop() {
        polling = false
        job?.let { handler.removeCallbacks(it) }
        job = null
        snapshot = EMPTY
    }

    private fun next(app: Context, delayMs: Long) {
        if (!polling) return
        job?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!polling) return@Runnable
            worker.execute {
                try {
                    val tr = MediaServiceManager.getInstance(app)?.getService("transmission")
                    if (tr == null || !tr.isRunning) {
                        stop()
                        handler.post { JellyarrWidgetProvider.refreshDownloadViews(app) }
                        return@execute
                    }
                    var rate = 0L
                    val items = ArrayList<Item>()
                    var count = 0
                    for (t in MediaStorageManager.getInstance(app)?.queryTransmissionTorrents().orEmpty()) {
                        if (t.lifecycleState == MediaStorageManager.DownloadLifecycleState.DOWNLOADING ||
                            t.rateDownload > 0 || (t.status == 4 && t.percentDone < 1.0)
                        ) {
                            count++
                            rate += t.rateDownload
                            if (items.size < 3) items.add(Item(t.name.ifBlank { "Torrent #${t.id}" }, t.percentDone))
                        }
                    }
                    val was = snapshot.active
                    snapshot = Snapshot(count > 0, count, rate, items)
                    if (count > 0 || was) handler.post { JellyarrWidgetProvider.refreshDownloadViews(app) }
                    handler.post { next(app, if (count > 0) 1000L else 4000L) }
                } catch (t: Throwable) {
                    Log.d(TAG, "poll failed: ${t.message}")
                    handler.post { next(app, 5000) }
                }
            }
        }
        job = r
        handler.postDelayed(r, delayMs)
    }
}
