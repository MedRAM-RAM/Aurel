package com.medram.aurelserver.update

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.settings.FeedbackSettings
import com.medram.aurelserver.ui.Widgets

/**
 * One message, once per install, right after the first "What's new" (or on the first start when that was not shown):
 * suggestions and problems are welcome, with a button that opens the feedback window.
 */
object ContactPrompt {
    private const val PREFS = "contact_prompt"
    private const val KEY = "shown"

    fun wasShown(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Shows the message after [delayMs] unless it was shown before or the screen is gone. */
    fun showOnce(act: Activity, delayMs: Long) {
        if (wasShown(act)) return
        Handler(Looper.getMainLooper()).postDelayed({
            if (act.isFinishing || act.isDestroyed || wasShown(act)) return@postDelayed
            act.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
            show(act)
        }, delayMs)
    }

    fun show(act: Activity) {
        val body = TextView(act).apply {
            text = I18n.tr("Your opinion helps Aurel Server get better. If you have a suggestion or ran into a problem, write to us: your message reaches the developer directly. You can do it at any time with the feedback button at the top of Settings.")
            textSize = 13.5f
            setTextColor(AppTheme.textSecondary())
            setLineSpacing(act.resources.displayMetrics.density * 2, 1.15f)
        }
        Widgets.dialog(
            act, "Suggestions and problems", null, body,
            "Share feedback", AppTheme.accent(), Runnable { FeedbackSettings.show(act) },
            "Not now", null,
        )
    }
}
