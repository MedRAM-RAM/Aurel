package com.jellyarr.app.ui.home

import com.jellyarr.app.ThemedGradient
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.termux.R

/**
 * The Jellyfin server's two round buttons in the bottom corner of Home: power (starts the server when it is
 * stopped, stops it when it runs) and restart (only while it runs).
 */
class ServerControls(
    private val ctx: Context,
    private val onStart: Runnable,
    private val onStop: Runnable,
    private val onRestart: Runnable,
) {
    private var state = STOPPED
    private val power = circle(R.drawable.ic_power)
    private val restart = circle(R.drawable.ic_restart)

    /** The row of the two circles; put it at the bottom end of the screen. */
    @JvmField
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val size = dp(56)
        addView(restart, LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(12) })
        addView(power, LinearLayout.LayoutParams(size, size))
    }

    init {
        power.setOnClickListener {
            when (state) {
                RUNNING -> onStop.run()
                STOPPED, FAILED -> onStart.run()
            }
        }
        restart.setOnClickListener { if (state == RUNNING) onRestart.run() }
        render(STOPPED)
    }

    private fun dp(v: Int) = UiKit.dp(ctx, v.toFloat())

    private fun circle(icon: Int) = ImageButton(ctx).apply {
        setImageResource(icon)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        setPadding(0, 0, 0, 0)
        elevation = dp(6).toFloat()
    }

    private fun paint(b: ImageButton, fill: Int, iconColor: Int, enabled: Boolean, label: String) {
        val shape = ThemedGradient().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(dp(1), AppTheme.outline())
        }
        b.background = RippleDrawable(ColorStateList.valueOf(AppTheme.withAlpha(iconColor, 60)), shape, null)
        b.imageTintList = ColorStateList.valueOf(iconColor)
        b.isEnabled = enabled
        b.alpha = if (enabled) 1f else 0.45f
        val text = I18n.tr(label)
        b.contentDescription = text
        if (Build.VERSION.SDK_INT >= 26) b.tooltipText = text
    }

    /** [s]: one of STOPPED, BUSY, RUNNING, FAILED, CRASH_LOOP. */
    fun render(s: Int) {
        state = s
        when (s) {
            RUNNING -> paint(power, AppTheme.danger(), 0xFFFFFFFF.toInt(), true, "Stop server")
            BUSY -> paint(power, AppTheme.card(), AppTheme.warning(), false, "Working...")
            CRASH_LOOP -> paint(power, AppTheme.card(), AppTheme.danger(), false, "Server crashed")
            else -> paint(power, AppTheme.accent(), AppTheme.onAccent(), true, "Start server")
        }
        val canRestart = s == RUNNING
        paint(restart, AppTheme.card(), if (canRestart) AppTheme.text() else AppTheme.textMuted(), canRestart, "Restart server")
    }

    companion object {
        const val STOPPED = 0
        const val BUSY = 1
        const val RUNNING = 2
        const val FAILED = 3
        const val CRASH_LOOP = 4
    }
}
