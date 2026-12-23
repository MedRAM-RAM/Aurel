package com.medram.aurelserver.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.shell.ArcPlaces

/** A small drawing of the app, to pick a look by eye. Parts are placed from the reading edge, so it mirrors with the language. */
internal abstract class Picture(c: Context, private val sel: Boolean) : View(c) {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    protected val d = c.resources.displayMetrics.density
    /** Width of the drawing in its own units, for [part]. */
    protected abstract val across: Float
    protected val rtl get() = layoutDirection == LAYOUT_DIRECTION_RTL

    protected fun box(canvas: Canvas, l: Float, t: Float, right: Float, b: Float, radius: Float, fill: Int, stroke: Int = 0, line: Float = d) {
        r.set(l, t, right, b)
        if (fill != 0) {
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawRoundRect(r, radius, radius, paint)
        }
        if (stroke != 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = line
            paint.color = stroke
            canvas.drawRoundRect(r, radius, radius, paint)
        }
    }

    /** A box given from the reading edge. */
    protected fun part(canvas: Canvas, start: Float, t: Float, end: Float, b: Float, radius: Float, fill: Int, stroke: Int = 0, line: Float = d) =
        if (rtl) box(canvas, across - end, t, across - start, b, radius, fill, stroke, line) else box(canvas, start, t, end, b, radius, fill, stroke, line)

    protected fun dot(canvas: Canvas, x: Float, y: Float, radius: Float, fill: Int) {
        paint.style = Paint.Style.FILL
        paint.color = fill
        canvas.drawCircle(x, y, radius, paint)
    }

    /** The edge of the picture, thick when it is the chosen one. */
    protected fun frame(canvas: Canvas, radius: Float) {
        val line = (if (sel) 3f else 1f) * d
        box(canvas, line / 2, line / 2, width - line / 2, height - line / 2, radius, 0, if (sel) AppTheme.text() else AppTheme.outline(), line)
    }
}

/** Home in miniature: the sign, two services, the bottom bar, in the look's own colours. */
internal class LookPicture(c: Context, private val p: AppTheme.Preview, private val look: AppTheme.Look, sel: Boolean) : Picture(c, sel) {
    override val across get() = width.toFloat()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pageR = AppTheme.radius(16f).coerceAtLeast(6f) * d
        fun corner(v: Float) = v * p.radius * d
        box(canvas, d, d, w - d, h - d, pageR, p.bg)
        val m = 9 * d
        // the lit sign: a word and its row of bulbs
        part(canvas, m, m, w - m, m + 40 * d, corner(12f), p.fill)
        part(canvas, m + 8 * d, m + 9 * d, m + 40 * d, m + 17 * d, 3 * d, p.onFill)
        var x = m + 10 * d
        while (x < w - m - 8 * d) {
            dot(canvas, x, m + 30 * d, 1.5f * d, p.onFill)
            x += 7 * d
        }
        // two services
        var y = m + 48 * d
        if (look.surface == AppTheme.SURFACE_OPEN) {
            for (i in 0..1) {
                part(canvas, m, y + 4 * d, m + 9 * d, y + 13 * d, 2 * d, p.sections[i])
                part(canvas, m + 15 * d, y + 6 * d, w * 0.72f, y + 11 * d, 2 * d, p.text)
                box(canvas, m, y + 20 * d, w - m, y + 21 * d, 0f, p.line)
                y += 23 * d
            }
        } else {
            val half = (w - 2 * m - 6 * d) / 2
            for (i in 0..1) {
                val s = m + i * (half + 6 * d)
                val fill = if (look.surface == AppTheme.SURFACE_FILLED && look.icons == AppTheme.ICONS_SECTION)
                    AppTheme.mix(p.card, p.sections[i], 0.12f) else p.card
                part(canvas, s, y, s + half, y + 40 * d, corner(9f), fill, p.stroke)
                part(canvas, s + 6 * d, y + 7 * d, s + 15 * d, y + 16 * d, 2 * d, p.sections[i])
                part(canvas, s + 6 * d, y + 26 * d, s + half * 0.75f, y + 31 * d, 2 * d, p.text)
            }
        }
        // the bottom bar
        val bottom = h - m
        when (look.nav) {
            AppTheme.NAV_LINE -> {
                box(canvas, d, h - 21 * d, w - d, h - 20 * d, 0f, p.line)
                dots(canvas, m, w - m, h - 11 * d)
            }
            AppTheme.NAV_ISLAND -> {
                box(canvas, w * 0.18f, bottom - 17 * d, w * 0.82f, bottom, 9 * d, p.nav, p.line)
                dots(canvas, w * 0.18f, w * 0.82f, bottom - 8.5f * d)
            }
            else -> {
                box(canvas, m, bottom - 17 * d, w - m, bottom, corner(9f), p.nav, p.line)
                dots(canvas, m, w - m, bottom - 8.5f * d)
            }
        }
        frame(canvas, pageR)
    }

    private fun dots(canvas: Canvas, from: Float, to: Float, y: Float) {
        for (i in 0..3) dot(canvas, from + (to - from) * (i + 0.5f) / 4, y, (if (i == 1) 4f else 2.5f) * d, if (i == 1) p.fill else p.muted)
    }
}

/**
 * The lower part of the screen with the services menu open: way [style] of showing it, beside the bar [nav]. Drawn in the
 * dp of a phone 360 wide and scaled down, with the places of the menu itself.
 */
internal class MenuPicture(c: Context, private val style: Int, private val nav: Int, sel: Boolean) : Picture(c, sel) {
    override val across = 360f
    private val island = nav == AppTheme.NAV_ISLAND
    private val line = nav == AppTheme.NAV_LINE
    private val ground = if (line) AppTheme.bg() else AppTheme.card()
    private val edge = AppTheme.outlineStrong()
    private val hair = 4f

    override fun onDraw(canvas: Canvas) {
        val pageR = AppTheme.radius(14f).coerceAtLeast(5f) * d
        box(canvas, d, d, width - d, height - d, pageR, AppTheme.bg())
        val s = width / across
        canvas.save()
        canvas.scale(s, s)
        val h = height / s
        val left = if (line) 0f else if (island) 34f else 14f
        val top = if (line) h - 66f else h - 76f
        val bar = across - 2 * left
        surface(canvas, left, top, across - left, if (line) h else top + 58f)
        for (i in 0..4) {
            val x = left + bar * (i + 0.5f) / 5
            dot(canvas, if (rtl) across - x else x, top + 29f, 13f, if (i == 0) AppTheme.accent() else AppTheme.textMuted())
        }
        val base = top - if (line) 0f else 10f
        when (style) {
            AppTheme.MENU_ROW -> {
                surface(canvas, left, base - 58f, across - left, base)
                repeat(5) { entry(canvas, left + bar * (it + 0.5f) / 5, base - 29f, 17f) }
                val up = base - 58f - if (line) 0f else 10f
                val side = if (island) 56f else 0f
                surface(canvas, left + side, up - 58f, across - left - side, up)
                for (i in 0..1) entry(canvas, across / 2 + (i - 0.5f) * (bar - 2 * side) / 2, up - 29f, 13f)
            }
            AppTheme.MENU_GRID -> {
                surface(canvas, left, base - 196f, across - left, base)
                for (i in 0..6) {
                    val row = i / 4
                    val x = across / 2 + (i % 4 - if (row == 0) 1.5f else 1f) * (bar - 16f) / 4
                    val y = base - 152f + row * 92f
                    entry(canvas, x, y, 22f)
                    part(canvas, x - 17f, y + 30f, x + 17f, y + 38f, 4f, AppTheme.textMuted())
                }
            }
            AppTheme.MENU_LIST -> {
                val end = if (island) across - left else left + 236f
                surface(canvas, left, base - 262f, end, base)
                for (i in 0..4) {
                    val y = base - 231f + i * 50f
                    entry(canvas, left + 38f, y, 17f)
                    part(canvas, left + 70f, y - 5f, left + (if (i % 2 == 0) 176f else 150f), y + 5f, 5f, AppTheme.textMuted())
                }
            }
            else -> {
                if (line) {
                    canvas.save()
                    canvas.clipRect(0f, 0f, across, top)
                    val r = ArcPlaces.WHEEL
                    part(canvas, -r, top - r, r, top + r, r, ground, edge, hair)
                    canvas.restore()
                }
                // The places as in Arabic or as in English, whichever this picture is: counted from its own reading edge.
                val at = ArcPlaces.Bar(left, across - left, top, left + bar / 10, top + 29f)
                for (p in ArcPlaces.of(nav, across, at, 5, 2)) entry(canvas, p.x, p.y, 21f)
            }
        }
        canvas.restore()
        frame(canvas, pageR)
    }

    /** A ground in the shape of the bar. */
    private fun surface(canvas: Canvas, start: Float, t: Float, end: Float, b: Float) {
        if (!line) return part(canvas, start, t, end, b, if (island) 29f else AppTheme.radius(24f), ground, edge, hair)
        part(canvas, start, t, end, t + hair, 0f, edge)
        if (end < across) part(canvas, end - hair, t, end, b, 0f, edge)
    }

    private fun entry(canvas: Canvas, start: Float, y: Float, radius: Float) =
        dot(canvas, if (rtl) across - start else start, y, radius, AppTheme.accent())
}
