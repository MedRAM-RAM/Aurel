package com.medram.aurelserver.ui.shell

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.animation.PathInterpolator
import com.medram.aurelserver.AppTheme

/**
 * Three bars that turn into an X: at [progress] 0 a menu icon, at 1 a close icon. The outer bars slide onto the
 * middle one, then turn to ±45°; the colour moves from [from] to [to] on the way.
 */
class MenuMorphDrawable(private val strokePx: Float, var from: Int, var to: Int) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = strokePx
    }
    private var animator: ValueAnimator? = null

    var progress = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidateSelf()
        }

    /** Animates to the menu icon (false) or the X (true). */
    fun animateTo(close: Boolean, durationMs: Long = 300L) {
        animator?.cancel()
        val target = if (close) 1f else 0f
        if (progress == target) return
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { progress = it.animatedValue as Float }
            start()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = minOf(b.width(), b.height()).toFloat()
        if (size <= 0f) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val p = progress
        paint.color = AppTheme.mix(from, to, p)
        val half = size * 0.36f
        val gap = size * 0.25f
        // First half: the outer bars slide onto the middle one, which fades; second half: they turn into the X.
        val slide = minOf(1f, p * 2f)
        val turn = maxOf(0f, p * 2f - 1f)
        if (slide < 1f) {
            paint.alpha = (255 * (1f - slide)).toInt().coerceIn(0, 255)
            canvas.drawLine(cx - half, cy, cx + half, cy, paint)
            paint.alpha = 255
        }
        // Slightly shorter as an X so it fits the circle.
        val len = half * (1f - 0.12f * turn)
        for (sign in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.translate(cx, cy + sign * gap * (1f - slide))
            canvas.rotate(sign * 45f * turn)
            canvas.drawLine(-len, 0f, len, 0f, paint)
            canvas.restore()
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
