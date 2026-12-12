package com.medram.aurelserver.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.widget.RemoteViews
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyarrActivity
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.MediaServiceManager
import java.util.Locale

/** What the three home-screen widgets share: the app's colours, the size class, state lookups, intents and the progress bar. */
internal object WidgetKit {
    const val COMPACT = 0
    const val MEDIUM = 1
    const val LARGE = 2

    val SERVICE_IDS = listOf("jellyfin", "radarr", "sonarr", "prowlarr", "transmission")

    /** The theme the user picked in Settings > Appearance, read where the widget is built (the app process). */
    class Pal(
        val card: Int, val outline: Int, val inner: Int,
        val text: Int, val textSec: Int, val textMuted: Int,
        val accent: Int, val success: Int, val warning: Int, val danger: Int,
        val successBg: Int, val warningBg: Int, val dangerBg: Int,
    )

    fun palette(ctx: Context): Pal {
        AppTheme.init(ctx)
        return Pal(
            AppTheme.card(), AppTheme.outline(), AppTheme.inner(),
            AppTheme.text(), AppTheme.textSecondary(), AppTheme.textMuted(),
            AppTheme.accent(), AppTheme.success(), AppTheme.warning(), AppTheme.danger(),
            AppTheme.successContainer(), AppTheme.warningContainer(), AppTheme.dangerContainer(),
        )
    }

    fun tr(ar: String, en: String): String = if (I18n.isArabic()) ar else en

    /** Compact (one row), medium or large, from the size the launcher gives this widget. [widthDp] is the width too. */
    class Box(val size: Int, val widthDp: Int)

    fun box(mgr: AppWidgetManager, id: Int): Box {
        val o = try { mgr.getAppWidgetOptions(id) } catch (e: Throwable) { null }
        val w = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
        val h = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110) ?: 110
        return Box(sizeFor(w, h), w)
    }

    fun sizeFor(widthDp: Int, heightDp: Int): Int = when {
        heightDp < 95 -> COMPACT
        heightDp >= 170 -> LARGE
        else -> MEDIUM
    }

    fun tint(v: RemoteViews, id: Int, color: Int) = v.setInt(id, "setColorFilter", color)

    /** The card behind a widget: fill and outline in the app's card colours. */
    fun card(v: RemoteViews, p: Pal) {
        tint(v, com.termux.R.id.widget_bg_fill, p.card)
        tint(v, com.termux.R.id.widget_bg_ring, p.outline)
    }

    fun stateColor(p: Pal, cat: Int): Int = when (cat) {
        2 -> p.success
        1 -> p.warning
        3 -> p.danger
        else -> p.outline
    }

    /** 0 = off, 1 = starting, 2 = running, 3 = failed. A service that is not on this phone is [installed] = false. */
    class Svc(val id: String, val installed: Boolean, val cat: Int)

    fun svc(ctx: Context, id: String): Svc {
        if (id == "jellyfin") {
            val s = JellyfinController.getInstance()?.state
            val cat = when (s) {
                JellyfinController.State.RUNNING -> 2
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> 1
                JellyfinController.State.CRASHED, JellyfinController.State.FAILED, JellyfinController.State.CRASH_LOOP -> 3
                else -> 0
            }
            return Svc(id, true, cat)
        }
        val ms = MediaServiceManager.getInstance(ctx)?.getService(id) ?: return Svc(id, false, 0)
        val st = ms.state
        val cat = when {
            ms.isRunning -> 2
            ms.isStarting -> 1
            st == ServiceState.FAILED || st == ServiceState.ERROR || st == ServiceState.CRASH_LOOP_PROTECTION ||
                st == ServiceState.UNHEALTHY -> 3
            else -> 0
        }
        return Svc(id, ms.isInstalled, cat)
    }

    fun catLabel(cat: Int): String = when (cat) {
        2 -> tr("يعمل", "Running")
        1 -> tr("يبدأ", "Starting")
        3 -> tr("خطأ", "Error")
        else -> tr("متوقف", "Off")
    }

    private val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun openApp(ctx: Context): PendingIntent {
        val i = Intent(ctx, JellyarrActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(ctx, 100, i, flags)
    }

    /** Sends an action to the foreground service (never exported); [serviceId] is for the per-service toggle. */
    fun serviceAction(ctx: Context, code: Int, action: String, serviceId: String? = null, foreground: Boolean = true): PendingIntent {
        val i = Intent(ctx, JellyfinServerService::class.java).setAction(action)
        if (serviceId != null) i.putExtra(JellyfinServerService.EXTRA_SERVICE_ID, serviceId)
        return if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) PendingIntent.getForegroundService(ctx, code, i, flags)
        else PendingIntent.getService(ctx, code, i, flags)
    }

    fun toggle(ctx: Context, index: Int, serviceId: String): PendingIntent =
        serviceAction(ctx, 300 + index, JellyfinServerService.ACTION_TOGGLE_SERVICE, serviceId)

    /** A rounded progress bar as an image (RemoteViews cannot colour a ProgressBar before Android 12). */
    fun bar(fraction: Double, fill: Int, track: Int): Bitmap {
        val w = 360
        val h = 12
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = track
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), h / 2f, h / 2f, paint)
        val f = fraction.coerceIn(0.0, 1.0)
        if (f > 0.0) {
            paint.color = fill
            c.drawRoundRect(RectF(0f, 0f, maxOf(h.toFloat(), (w * f).toFloat()), h.toFloat()), h / 2f, h / 2f, paint)
        }
        return bmp
    }

    fun formatUptime(sec: Long): String =
        if (sec <= 0) "--:--:--" else String.format(Locale.ROOT, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)

    fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec <= 0 -> "0 B/s"
        bytesPerSec < 1024 -> "$bytesPerSec B/s"
        bytesPerSec < 1024 * 1024 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
        else -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
    }
}
