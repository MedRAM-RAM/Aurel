package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewOutlineProvider
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.UiKit

/**
 * The shape of the bottom bar (`AppTheme.getNavStyle`): its ground, and the form of what stands on it. The bar and the
 * services menu both draw with it, so the menu always looks like a part of the bar it opens from.
 */
internal class BarShape(private val act: Activity, val nav: Int = AppTheme.getNavStyle(act)) {
    /** Flat along the bottom edge, with a hairline on top. */
    val line = nav == AppTheme.NAV_LINE
    /** A compact pill in the middle. */
    val island = nav == AppTheme.NAV_ISLAND

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    /** Between the bar and what opens over it; what opens from the line is joined to it. */
    val gap = if (line) 0 else dp(8)

    /** The colour of the ground. */
    val ground = if (line) AppTheme.bg() else AppTheme.card()

    /** Puts [v] on the ground of the bar. A flat sheet that ends before the screen's edge has a hairline there ([left], [right]). */
    fun dress(v: View, left: Boolean = false, right: Boolean = false) {
        if (line) {
            v.background = LayerDrawable(arrayOf(ColorDrawable(AppTheme.outline()), ColorDrawable(ground))).apply {
                setLayerInset(1, if (left) dp(1) else 0, dp(1), if (right) dp(1) else 0, 0)
            }
            return
        }
        v.background = UiKit.shape(act, ground, AppTheme.outline(), if (island) 30 else 24)
        v.elevation = dp(if (island) 10 else 8).toFloat()
        v.clipToOutline = true
        v.outlineProvider = ViewOutlineProvider.BACKGROUND
    }

    /** The ground of one icon: rounded on the floating card, round on the island, none on the line. */
    fun tile(fill: Int, stroke: Int, strokeDp: Int = 1): Drawable? {
        if (line) return null
        val g = if (island) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) } else UiKit.shape(act, fill, 0, 18)
        if (stroke != 0) g.setStroke(dp(strokeDp), stroke)
        return g
    }
}
