package com.medram.aurelserver.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.InsetDrawable
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.UiKit

/**
 * AlertDialog.Builder whose dialogs take the app theme (card colour, outline, corners, accent buttons) instead of
 * the platform's grey, so AMOLED and every accent reach the confirmations too.
 */
class ThemedAlert(ctx: Context) : AlertDialog.Builder(ctx) {
    override fun create(): AlertDialog {
        val d = super.create()
        style(d)
        return d
    }

    companion object {
        @JvmStatic
        fun style(d: AlertDialog) {
            val c = d.context
            val inset = UiKit.dp(c, 16f)
            d.window?.setBackgroundDrawable(
                InsetDrawable(UiKit.shape(c, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD), inset, inset, inset, inset),
            )
            d.setOnShowListener { paint(d) }
        }

        /** Colours the title, message and buttons; call again if a caller sets its own OnShowListener. */
        @JvmStatic
        fun paint(d: AlertDialog) {
            try {
                d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(AppTheme.text())
                d.findViewById<TextView>(android.R.id.message)?.setTextColor(AppTheme.textSecondary())
                d.listView?.let { lv -> lv.selector = UiKit.rowRipple(d.context) }
                val accent = ColorStateList.valueOf(AppTheme.accent())
                d.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
                d.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(ColorStateList.valueOf(AppTheme.textSecondary()))
                d.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ColorStateList.valueOf(AppTheme.textSecondary()))
            } catch (_: Throwable) {
            }
        }
    }
}
