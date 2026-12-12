package com.medram.aurelserver

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import androidx.compose.runtime.mutableIntStateOf
import com.termux.R

/** A rounded shape that remembers its colours, so [Retheme] can swap them without rebuilding the view. */
class ThemedGradient : GradientDrawable() {
    private var fill = 0
    private var hasFill = false
    private var strokeColor = 0
    private var strokePx = 0

    override fun setColor(argb: Int) {
        fill = argb
        hasFill = true
        super.setColor(argb)
    }

    override fun setStroke(width: Int, color: Int) {
        strokePx = width
        strokeColor = color
        super.setStroke(width, color)
    }

    fun remap(f: (Int) -> Int) {
        if (hasFill) setColor(f(fill))
        if (strokePx > 0 && strokeColor != 0) setStroke(strokePx, f(strokeColor))
    }
}

/**
 * Instant theme change: instead of rebuilding the activity, the colours of the views already on screen are swapped
 * (old palette -> new palette). Compose screens recompose through [version].
 */
object Retheme {
    /** Read by the Compose theme wrappers; bumping it recomposes them with the new colours. */
    val version = mutableIntStateOf(0)

    private var shown: IntArray? = null

    /** Every colour role the programmatic views can hold, in a fixed order. */
    @JvmStatic
    fun palette(): IntArray = intArrayOf(
        AppTheme.bg(), AppTheme.card(), AppTheme.inner(), AppTheme.outline(), AppTheme.outlineStrong(),
        AppTheme.text(), AppTheme.textSecondary(), AppTheme.textMuted(),
        AppTheme.accent(), AppTheme.onAccent(), AppTheme.accentContainer(), AppTheme.onAccentContainer(),
        AppTheme.success(), AppTheme.warning(), AppTheme.danger(),
        AppTheme.dangerContainer(), AppTheme.successContainer(), AppTheme.warningContainer(),
    )

    /** Call once when the screen is built: the palette the views carry now. */
    @JvmStatic
    fun markShown() {
        shown = palette()
    }

    /** Tints [iv] with a theme colour and remembers how, so it follows later theme changes. */
    @JvmStatic
    fun tint(iv: ImageView, role: () -> Int) {
        iv.setTag(R.id.themed_tint, role)
        iv.setColorFilter(role())
    }

    /**
     * Recolours [root] to the current palette. Returns false when it cannot be done safely (two colours that were
     * equal now differ), and the caller should rebuild instead.
     */
    @JvmStatic
    fun applyTo(root: View): Boolean {
        val old = shown ?: return false
        val now = palette()
        val map = HashMap<Int, Int>()
        val same = HashSet<Int>()
        for (i in old.indices) {
            val k = old[i] and 0xFFFFFF
            val v = now[i] and 0xFFFFFF
            if (k == v) { same.add(k); continue }
            val p = map[k]
            if (p != null && p != v) return false
            map[k] = v
        }
        if (map.keys.any { it in same }) return false
        if (map.isEmpty()) { shown = now; version.intValue++; return true }
        val f = { c: Int -> map[c and 0xFFFFFF]?.let { (c and -0x1000000) or it } ?: c }
        walk(root, f)
        shown = now
        version.intValue++
        return true
    }

    private fun walk(v: View, f: (Int) -> Int) {
        remap(v.background, f)
        when (v) {
            is Switch -> if (v !is ToggleSwitch) UiStyle.styleSwitch(v.context, v)
            is TextView -> {
                if (!v.textColors.isStateful) v.setTextColor(f(v.currentTextColor))
                val hint = v.hintTextColors
                if (hint != null && !hint.isStateful) v.setHintTextColor(f(hint.defaultColor))
            }
            is ImageView -> {
                @Suppress("UNCHECKED_CAST")
                val role = v.getTag(R.id.themed_tint) as? (() -> Int)
                val tl = v.imageTintList
                if (role != null) v.setColorFilter(role())
                else if (tl != null && !tl.isStateful) v.imageTintList = ColorStateList.valueOf(f(tl.defaultColor))
            }
        }
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f)
    }

    private fun remap(d: Drawable?, f: (Int) -> Int) {
        when (d) {
            null -> {}
            is ThemedGradient -> d.remap(f)
            is ColorDrawable -> d.color = f(d.color)
            is RippleDrawable -> {
                d.setColor(ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.text(), 0x20)))
                for (i in 0 until d.numberOfLayers) remap(d.getDrawable(i), f)
            }
            is LayerDrawable -> for (i in 0 until d.numberOfLayers) remap(d.getDrawable(i), f)
            is DrawableContainer -> {
                val st = d.constantState as? DrawableContainer.DrawableContainerState
                st?.children?.forEach { remap(it, f) }
            }
        }
    }
}
