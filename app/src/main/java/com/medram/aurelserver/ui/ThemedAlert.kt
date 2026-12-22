package com.medram.aurelserver.ui

import com.medram.aurelserver.AppFonts
import android.widget.ListView
import android.widget.Button
import android.view.ViewGroup
import android.view.View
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
                d.window?.decorView?.let { face(it) }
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

        /** The app's face instead of the platform's; rows a list makes later get it as they are added. */
        private fun face(v: View) {
            if (v is TextView) {
                if (v is Button) v.isAllCaps = false
                v.typeface = if (v.id == androidx.appcompat.R.id.alertTitle || v is Button) AppFonts.bold else AppFonts.regular
            }
            if (v !is ViewGroup) return
            for (i in 0 until v.childCount) face(v.getChildAt(i))
            if (v is ListView) v.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) = face(child)
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            })
        }
    }
}
