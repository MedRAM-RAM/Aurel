package com.medram.aurelserver

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Switch
import kotlin.math.ceil

/**
 * The one on/off control used everywhere in the app.
 *
 * The framework Switch stretches a custom thumb drawable to the full track height and pins it to the track edges,
 * which is what made the old switches look squashed and off-centre. This one draws itself: a 52 x 32 dp pill track
 * and a round thumb that grows when on, with a small check mark, following the theme accent. It keeps the Switch API
 * (setChecked, listeners, accessibility role), so every call site stays the same.
 */
open class ToggleSwitch(c: Context) : Switch(c) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    private val inner = RectF()
    private val check = Path()
    private val d: Float = c.resources.displayMetrics.density
    private var pos = 0f
    private var anim: ValueAnimator? = null
    private var ready = false

    init {
        showText = false
        text = null
        textOn = null
        textOff = null
        background = null
        setPadding(0, 0, 0, 0)
        isClickable = true
        isFocusable = true
        pos = if (isChecked) 1f else 0f
        ready = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 48 dp tall touch target around the 32 dp track
        val w = ceil(TRACK_W * d).toInt() + paddingLeft + paddingRight
        val h = ceil(48f * d).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun setChecked(checked: Boolean) {
        val changed = checked != isChecked
        super.setChecked(checked)
        if (!ready) return
        val target = if (checked) 1f else 0f
        anim?.cancel()
        if (!changed || !isLaidOut || windowToken == null) {
            pos = target
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(pos, target).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                pos = a.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Tap to toggle. The framework drag logic is skipped: it moves a thumb this view does not draw.
        if (!isEnabled) return isClickable
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> isPressed = true
            MotionEvent.ACTION_UP -> {
                val inside = e.x >= 0 && e.x <= width && e.y >= 0 && e.y <= height
                isPressed = false
                if (inside) performClick()
            }
            MotionEvent.ACTION_CANCEL -> isPressed = false
        }
        return true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val tw = TRACK_W * d
        val th = TRACK_H * d
        val cx = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val cy = paddingTop + (height - paddingTop - paddingBottom) / 2f
        track.set(cx - tw / 2f, cy - th / 2f, cx + tw / 2f, cy + th / 2f)

        val enabled = isEnabled
        val accent = AppTheme.accent()
        val offTrack = AppTheme.inner()
        val offStroke = AppTheme.outlineStrong()
        val offThumb = AppTheme.textMuted()
        val onThumb = AppTheme.contrastOn(accent)
        val p = pos

        val trackFill = AppTheme.mix(offTrack, accent, p)
        val thumbFill = AppTheme.mix(offThumb, onThumb, p)
        val alpha = if (enabled) 255 else 97

        // track
        paint.style = Paint.Style.FILL
        paint.color = trackFill
        paint.alpha = alpha
        canvas.drawRoundRect(track, th / 2f, th / 2f, paint)
        if (p < 1f) {
            val sw = 2f * d
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = sw
            paint.color = AppTheme.mix(offStroke, accent, p)
            paint.alpha = alpha
            inner.set(track.left + sw / 2f, track.top + sw / 2f, track.right - sw / 2f, track.bottom - sw / 2f)
            canvas.drawRoundRect(inner, inner.height() / 2f, inner.height() / 2f, paint)
        }

        // thumb
        val size = if (isPressed && enabled) THUMB_PRESSED else THUMB_OFF + (THUMB_ON - THUMB_OFF) * p
        val r = size * d / 2f
        val startX = track.left + th / 2f
        val endX = track.right - th / 2f
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = if (rtl) endX - (endX - startX) * p else startX + (endX - startX) * p
        paint.style = Paint.Style.FILL
        paint.color = thumbFill
        paint.alpha = alpha
        canvas.drawCircle(x, cy, r, paint)

        // check mark on the "on" thumb
        if (p > 0.6f) {
            val a = (p - 0.6f) / 0.4f
            val s = 5.5f * d
            check.reset()
            check.moveTo(x - s, cy)
            check.lineTo(x - s * 0.3f, cy + s * 0.7f)
            check.lineTo(x + s, cy - s * 0.65f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = accent
            paint.alpha = (alpha * a).toInt()
            canvas.drawPath(check, paint)
        }
    }

    private companion object {
        const val TRACK_W = 52f
        const val TRACK_H = 32f
        const val THUMB_ON = 24f
        const val THUMB_OFF = 16f
        const val THUMB_PRESSED = 28f
    }
}
