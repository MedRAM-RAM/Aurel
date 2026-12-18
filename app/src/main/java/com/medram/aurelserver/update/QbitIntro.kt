package com.medram.aurelserver.update

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.Widgets

/**
 * One message, once per install, right after the first "What's new" that follows the update that brought the new
 * qBittorrent: what it is and how to switch to it. Not shown when qBittorrent already runs or the phone is too old.
 */
object QbitIntro {
    private const val PREFS = "qbit_intro"
    private const val KEY = "shown"

    private fun wasShown(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Runs [then] when the message is closed, or at once when there is nothing to show. */
    fun showOnce(act: Activity, then: () -> Unit) {
        if (act.isFinishing || act.isDestroyed || wasShown(act)) return then()
        act.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
        if (Build.VERSION.SDK_INT < 26 || QBit.enabled(act)) return then()
        // A short pause after the "What's new" dialog closes, so the two do not flash over each other.
        Handler(Looper.getMainLooper()).postDelayed({
            if (act.isFinishing || act.isDestroyed) return@postDelayed then()
            Widgets.dialog(act, "qBittorrent is here", null, body(act), "OK", AppTheme.accent(), null, null, null)
                .setOnDismissListener { then() }
        }, 300)
    }

    private fun body(act: Activity): View {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        for (p in listOf(
            "Aurel Server can now download with qBittorrent as well as Transmission. This build of qBittorrent is tested to start and download, and has its own settings and log.",
            "To switch: open Settings > Companion services, install qBittorrent, then tap Use. You can also pick the client in Settings > General & Startup > Download client.",
            "Switch only when the current client has no downloads. A running download, or a finished one Radarr / Sonarr have not imported yet, would be lost. Wait until they finish and are imported, or remove them in Downloads first.",
            "Only the chosen client runs, and Radarr and Sonarr follow it by themselves. You can go back to Transmission the same way.",
        )) {
            col.addView(TextView(act).apply {
                text = I18n.tr(p)
                textSize = 13.5f
                setTextColor(AppTheme.textSecondary())
                setLineSpacing(act.resources.displayMetrics.density * 2, 1.15f)
                setPadding(0, 0, 0, (act.resources.displayMetrics.density * 10).toInt())
            })
        }
        return ScrollView(act).apply {
            addView(col)
            layoutParams = LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.density * 280).toInt())
        }
    }
}
