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
 * Transmission at a glance: total speed and progress of what is downloading. One line when small, the top download when
 * medium, the top three when tall. Follows the app's theme.
 */
class AurelDownloadsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) update(context, appWidgetManager, id)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        if (intent != null && AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED == intent.action) updateAll(context)
    }

    companion object {
        private const val TAG = "AurelDownloadsWidget"

        private val NAMES = intArrayOf(R.id.dl_name_0, R.id.dl_name_1, R.id.dl_name_2)
        private val PCTS = intArrayOf(R.id.dl_pct_0, R.id.dl_pct_1, R.id.dl_pct_2)
        private val BARS = intArrayOf(R.id.dl_bar_0, R.id.dl_bar_1, R.id.dl_bar_2)
        private val ROWS = intArrayOf(R.id.dl_row_0, R.id.dl_row_1, R.id.dl_row_2)

        @JvmStatic
        fun update(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val kit = WidgetKit
            val size = kit.box(mgr, appWidgetId).size
            val v = RemoteViews(
                context.packageName,
                when (size) {
                    kit.COMPACT -> R.layout.widget_downloads_s
                    kit.LARGE -> R.layout.widget_downloads_l
                    else -> R.layout.widget_downloads_m
                },
            )
            val p = kit.palette(context)
            kit.card(v, p)
            v.setOnClickPendingIntent(R.id.dl_root, kit.openApp(context))

            val tr = kit.svc(context, "transmission")
            val snap = DownloadFeed.snapshot
            val active = tr.cat == 2 && snap.active
            val client = com.medram.aurelserver.services.QBit.name(context)
            val sub = when {
                !tr.installed -> kit.tr("$client غير مثبّت", "$client is not installed")
                tr.cat != 2 -> kit.tr("$client متوقف", "$client is off")
                snap.active -> kit.tr("${snap.count} قيد التنزيل", "${snap.count} downloading")
                else -> kit.tr("لا تنزيلات الآن", "Nothing downloading")
            }
            kit.tint(v, R.id.dl_icon, if (active) p.accent else p.textMuted)
            v.setTextViewText(R.id.dl_title, kit.tr("التنزيلات", "Downloads"))
            v.setTextColor(R.id.dl_title, p.text)
            v.setTextViewText(R.id.dl_sub, sub)
            v.setTextColor(R.id.dl_sub, p.textSec)
            v.setTextViewText(R.id.dl_speed, if (active) kit.formatSpeed(snap.totalRate) else "—")
            v.setTextColor(R.id.dl_speed, if (active) p.text else p.textMuted)

            if (size != kit.COMPACT) {
                val rows = if (size == kit.LARGE) 3 else 1
                for (i in 0 until 3) {
                    if (i >= rows) {
                        if (size == kit.MEDIUM && i > 0) continue // the medium layout has only the first row
                        v.setViewVisibility(ROWS[i], View.GONE)
                        continue
                    }
                    val item = if (active) snap.items.getOrNull(i) else null
                    if (item == null) {
                        v.setViewVisibility(ROWS[i], View.GONE)
                    } else {
                        v.setViewVisibility(ROWS[i], View.VISIBLE)
                        v.setTextViewText(NAMES[i], item.name)
                        v.setTextColor(NAMES[i], p.text)
                        v.setTextViewText(PCTS[i], "${Math.round(item.fraction * 100)}%")
                        v.setTextColor(PCTS[i], p.accent)
                        v.setImageViewBitmap(BARS[i], kit.bar(item.fraction, p.accent, p.inner))
                    }
                }
                v.setViewVisibility(R.id.dl_empty, if (active) View.GONE else View.VISIBLE)
                v.setTextViewText(R.id.dl_empty, if (tr.cat == 2) kit.tr("لا تنزيلات نشطة", "No active downloads") else sub)
                v.setTextColor(R.id.dl_empty, p.textSec)
                if (size == kit.LARGE) {
                    val more = snap.count - snap.items.size
                    v.setTextViewText(
                        R.id.dl_footer,
                        if (active && more > 0) kit.tr("و$more أخرى", "+$more more") else client,
                    )
                    v.setTextColor(R.id.dl_footer, p.textMuted)
                }
            }

            DownloadFeed.sync(context)
            try { mgr.updateAppWidget(appWidgetId, v) } catch (t: Throwable) { Log.w(TAG, "updateAppWidget failed: ${t.message}") }
        }

        @JvmStatic
        fun updateAll(context: Context?) {
            if (context == null) return
            val mgr = AppWidgetManager.getInstance(context) ?: return
            for (id in mgr.getAppWidgetIds(ComponentName(context, AurelDownloadsWidgetProvider::class.java))) update(context, mgr, id)
        }
    }
}
