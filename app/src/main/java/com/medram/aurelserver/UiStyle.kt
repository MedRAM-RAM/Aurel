package com.medram.aurelserver

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Switch

/** Theme-aware ON colour for switches and dirty-aware SAVE buttons. */
object UiStyle {

    fun interface StringSource {
        fun get(): String?
    }

    private fun states(checked: Int, unchecked: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(checked, unchecked)
    )

    private fun pill(fill: Int, stroke: Int, widthPx: Int, heightPx: Int, strokePx: Int) = ThemedGradient().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = heightPx.toFloat()
        setColor(fill)
        if (stroke != 0) setStroke(strokePx, stroke)
        setSize(widthPx, heightPx)
    }

    private fun circle(fill: Int, sizePx: Int) = ThemedGradient().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setSize(sizePx, sizePx)
    }

    /**
     * Clear ON / OFF look that follows the theme accent (explicit drawables, so it does not depend on tint support):
     *  ON  = accent track, high-contrast thumb;  OFF = dim outlined track, small muted thumb;
     *  disabled = same shapes at low contrast.
     */
    @JvmStatic
    fun styleSwitch(c: Context, s: Switch) {
        if (s is ToggleSwitch) {
            s.invalidate()
            return
        }
        try {
            val d = c.resources.displayMetrics.density
            val trackW = (46 * d).toInt()
            val trackH = (26 * d).toInt()
            val stroke = maxOf(1, (1.5f * d).toInt())
            val thumbOn = (20 * d).toInt()
            val thumbOff = (14 * d).toInt()

            val accent = AppTheme.accent()
            val onThumb = AppTheme.contrastOn(accent)
            val offTrack = AppTheme.inner()
            val offStroke = AppTheme.outlineStrong()
            val offThumb = AppTheme.textMuted()

            val enabled = android.R.attr.state_enabled
            val checked = android.R.attr.state_checked

            val track = StateListDrawable()
            track.addState(intArrayOf(-enabled, checked), pill(AppTheme.withAlpha(accent, 0x55), 0, trackW, trackH, stroke))
            track.addState(intArrayOf(-enabled), pill(offTrack, AppTheme.withAlpha(offStroke, 0x55), trackW, trackH, stroke))
            track.addState(intArrayOf(checked), pill(accent, accent, trackW, trackH, stroke))
            track.addState(intArrayOf(), pill(offTrack, offStroke, trackW, trackH, stroke))

            val thumb = StateListDrawable()
            thumb.addState(intArrayOf(-enabled, checked), circle(AppTheme.withAlpha(onThumb, 0x99), thumbOn))
            thumb.addState(intArrayOf(-enabled), circle(AppTheme.withAlpha(offThumb, 0x66), thumbOff))
            thumb.addState(intArrayOf(checked), circle(onThumb, thumbOn))
            thumb.addState(intArrayOf(), circle(offThumb, thumbOff))

            s.trackDrawable = track
            s.thumbDrawable = thumb
            s.switchMinWidth = trackW
            s.thumbTextPadding = 0
            s.showText = false
        } catch (ignored: Throwable) {
            // keep the platform look if anything is unsupported
        }
    }

    /** A Switch that already has the themed look. */
    @JvmStatic
    fun newSwitch(c: Context): Switch = ToggleSwitch(c)

    /** Check box with the accent colour when checked. */
    @JvmStatic
    fun newCheckBox(c: Context): CheckBox {
        val cb = CheckBox(c)
        try {
            cb.buttonTintList = states(AppTheme.accent(), AppTheme.textMuted())
        } catch (ignored: Throwable) {}
        return cb
    }

    @JvmStatic
    fun styleAllSwitches(c: Context, root: View) {
        if (root is Switch) {
            styleSwitch(c, root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) styleAllSwitches(c, root.getChildAt(i))
        }
    }

    /** SAVE is dimmed/disabled while the field equals the stored value. Returns a re-evaluate Runnable. */
    @JvmStatic
    fun bindDirty(save: Button, input: EditText, saved: StringSource): Runnable {
        val update = Runnable {
            val dirty = try {
                input.text.toString().trim() != saved.get().toString().trim()
            } catch (t: Throwable) {
                true
            }
            save.isEnabled = dirty
            save.alpha = if (dirty) 1f else 0.38f
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { update.run() }
        })
        update.run()
        return update
    }
}
