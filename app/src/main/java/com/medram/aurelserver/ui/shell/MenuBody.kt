package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks

/**
 * What is inside the open services menu: the entries as an arc, rows, a grid or a list, put into [o] around the bottom
 * [bar]. Everything stands at its final place; [moves] says where each part comes from. [ServicesMenu] opens and closes it.
 */
internal class MenuBody(
    private val act: Activity, private val o: FrameLayout, bar: BottomNav, button: View,
    private val services: List<MenuItem>, private val screens: List<MenuItem>, private val active: Int, private val pick: (Int) -> Unit,
) {
    /** A part that comes in from an offset of its place, smaller at first. */
    class Move(val view: View, val dx: Float, val dy: Float, val scale: Float)

    val moves = ArrayList<Move>()

    /** The entries stand on a ground of their own, so the screen behind needs less dimming. */
    var hasGround = true
        private set

    private val shape = bar.shape
    private val screen = o.parent as View
    private val left = bar.view.left
    private val right = bar.view.right
    private val top = bar.view.top
    private val menuX = left + (button.left + button.right) / 2f
    private val menuY = top + (button.top + button.bottom) / 2f
    /** The bar starts at the right, as in Arabic. */
    private val fromRight = menuX > (left + right) / 2f

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    fun build(style: Int) = when (style) {
        AppTheme.MENU_ROW -> rows()
        AppTheme.MENU_GRID -> grid()
        AppTheme.MENU_LIST -> list()
        // A low window (a phone on its side with the keyboard, half a screen) has no room for an arc.
        else -> if (top < dp(ARC_NEEDS)) rows() else arc()
    }

    // ---- an arc of icons: a fan, a quarter wheel or an arch (ArcPlaces) ----

    private fun arc() {
        hasGround = shape.line
        val d = act.resources.displayMetrics.density
        val places = ArcPlaces.of(shape.nav, screen.width / d,
            ArcPlaces.Bar(left / d, right / d, top / d, menuX / d, menuY / d), services.size, screens.size)
        if (shape.line) {
            wheel(ArcPlaces.WHEEL, shape.ground)
            if (services.size > 1) wheel(ArcPlaces.WHEEL_INNER, 0)
        }
        val size = dp(ArcPlaces.ITEM.toInt())
        (services + screens).zip(places).forEach { (item, at) ->
            val x = at.x * d
            val y = at.y * d
            val icon = icon(item, ArcPlaces.ITEM.toInt(), 26, if (shape.line) shape.ground else AppTheme.bg(),
                tile(item, AppTheme.card(), AppTheme.outlineStrong()))
            button(icon, item, false)
            put(icon, (x - size / 2f).toInt(), (y - size / 2f).toInt(), size, size)
            moves.add(Move(icon, menuX - x, menuY - y, 0.3f))
        }
    }

    /** A quarter circle in the corner where the bar starts. Its straight sides run out of the screen and under the bar. */
    private fun wheel(radius: Float, fill: Int) {
        val r = UiKit.dp(act, radius)
        val round = r.toFloat()
        val v = View(act)
        v.background = GradientDrawable().apply {
            cornerRadii = if (fromRight) floatArrayOf(round, round, 0f, 0f, 0f, 0f, 0f, 0f) else floatArrayOf(0f, 0f, round, round, 0f, 0f, 0f, 0f)
            setColor(fill)
            setStroke(dp(1), AppTheme.outline())
        }
        put(v, if (fromRight) screen.width - r + dp(1) else -dp(1), top - r + dp(1), r, r)
        v.pivotX = if (fromRight) round else 0f
        v.pivotY = round
        moves.add(Move(v, 0f, 0f, 0.6f))
    }

    // ---- rows: more bars like the one below ----

    private fun rows() {
        var bottom = top - shape.gap
        for (part in listOf(services, screens)) {
            if (part.isEmpty()) continue
            val row = UiKit.row(act)
            row.gravity = Gravity.CENTER
            row.setPadding(dp(if (shape.line) 4 else 6), dp(if (shape.line) 2 else 5), dp(if (shape.line) 4 else 6), dp(if (shape.line) 2 else 5))
            shape.dress(row)
            for (item in part) {
                val cell = if (item.service != null) FrameLayout(act).apply {
                    addView(icon(item, 46, 28, shape.ground, if (item.tab == active) tile(item, 0, 0) else null),
                        FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER))
                } else named(item)
                button(cell, item, item.service == null)
                val lp = if (!shape.island) LinearLayout.LayoutParams(0, -1, 1f)
                else LinearLayout.LayoutParams(if (item.service != null) dp(56) else -2, -1)
                row.addView(cell, lp)
            }
            o.addView(row)
            val height = dp(if (shape.line || shape.island) 56 else 60)
            row.measure(0, 0)
            val width = if (shape.island) minOf(row.measuredWidth, screen.width - 2 * dp(14)) else right - left
            stand(row, width, height, bottom)
            bottom -= height + shape.gap
        }
    }

    /** Media and Activity in the rows: their icons say less than a logo, so the name is beside them. */
    private fun named(item: MenuItem): View {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER
        row.setPadding(dp(14), 0, dp(14), 0)
        row.addView(picture(item), LinearLayout.LayoutParams(dp(24), dp(24)))
        row.addView(name(item, 14f), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        return row
    }

    // ---- a grid: icons with their names, four over three ----

    private fun grid() {
        val pad = dp(4)
        val room = (if (shape.island) screen.width - 2 * dp(14) else minOf(right - left, dp(SHEET_MAX))) - 2 * pad
        val word = longestWord()
        if (2 * word > room) return list()   // very large letters
        // Long words or large letters get three or two in a row, and Media and Activity a row of their own.
        val fit = (room / word).coerceIn(2, 4)
        val rows = if (fit == 4) (services + screens).chunked(4) else services.chunked(fit) + screens.chunked(fit)
        val perRow = rows.maxOf { it.size }
        // The island's grid is as wide as the island, or wider when the words need it.
        val width = if (shape.island) (perRow * word).coerceIn(right - left - 2 * pad, room) + 2 * pad else room + 2 * pad
        val col = UiKit.column(act)
        col.setPadding(pad, dp(12), pad, dp(8))
        for (part in rows) {
            val row = LinearLayout(act)
            row.gravity = Gravity.CENTER_HORIZONTAL
            for (item in part) {
                val cell = UiKit.column(act)
                cell.gravity = Gravity.CENTER_HORIZONTAL
                cell.setPadding(0, dp(6), 0, dp(8))
                cell.addView(icon(item, 52, 28, shape.ground, tile(item, AppTheme.inner(), 0)), LinearLayout.LayoutParams(dp(52), dp(52)))
                cell.addView(name(item, GRID_TEXT).apply { gravity = Gravity.CENTER; maxLines = 2 },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (shape.line) 0 else 6) })
                button(cell, item, true)
                row.addView(cell, LinearLayout.LayoutParams((width - 2 * pad) / perRow, -1))
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        sheet(scrolling(col), width)
    }

    /** The room the longest word of the names needs, in px. */
    private fun longestWord(): Int {
        val paint = name(services[0], GRID_TEXT).paint
        return (services + screens).flatMap { I18n.tr(it.title).split(' ') }.maxOf { paint.measureText(it) }.toInt() + dp(3)
    }

    // ---- a list: name, program and state ----

    private fun list() {
        // Wider with larger letters, so the names stay whole.
        val want = (dp(LIST_WIDTH) * act.resources.configuration.fontScale.coerceAtLeast(1f)).toInt()
        val width = when {
            shape.island -> want.coerceIn(right - left, screen.width - 2 * dp(14))
            right - left - want < dp(40) -> right - left   // no thin strip left beside it
            else -> want
        }
        val col = UiKit.column(act)
        col.setPadding(0, dp(8), 0, dp(8))
        for (item in services + screens) {
            if (item === screens.firstOrNull() && services.isNotEmpty()) {
                col.addView(UiKit.divider(act), LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) })
            }
            val row = UiKit.row(act)
            row.setPaddingRelative(dp(12), 0, dp(16), 0)
            row.addView(icon(item, 40, 24, shape.ground, tile(item, AppTheme.inner(), 0)), LinearLayout.LayoutParams(dp(40), dp(40)))
            val texts = UiKit.column(act)
            texts.addView(name(item, 15f).apply { maxLines = 2 })
            if (item.service != null) {
                texts.addView(UiKit.text(act, F.joinDot(ServiceLooks.program(item.service), I18n.tr(if (item.running) "On" else "Off")),
                    12f, AppTheme.textMuted(), UiKit.REGULAR).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            }
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            button(row, item, true)
            row.minimumHeight = dp(if (item.service != null) 56 else 48)
            col.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        sheet(scrolling(col), width)
    }

    /** A phone on its side is lower than the sheet: it scrolls then, and fades out where there is more. */
    private fun scrolling(content: View) = ScrollView(act).apply {
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(32))
        addView(content)
    }

    // ---- parts ----

    /** The icon of [item] on its [tile], a square of [size] dp, with the state at the corner; [behind] is the colour around the dot. */
    private fun icon(item: MenuItem, size: Int, glyph: Int, behind: Int, tile: Drawable?): FrameLayout {
        val f = FrameLayout(act)
        f.background = tile
        f.addView(picture(item), FrameLayout.LayoutParams(dp(glyph), dp(glyph), Gravity.CENTER))
        if (item.service != null) {
            val dot = View(act)
            // Filled while the service runs, a ring while it is off.
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (item.running) AppTheme.success() else behind)
                setStroke(dp(2), if (item.running) behind else AppTheme.textMuted())
            }
            val s = dp(if (item.running) 13 else 10)
            val corner = if (tile == null) (size - glyph) / 2 - 5 else 1
            f.addView(dot, FrameLayout.LayoutParams(s, s, Gravity.TOP or Gravity.END).apply {
                topMargin = dp(corner)
                marginEnd = dp(corner)
            })
        }
        if (shape.line && item.tab == active) {
            // The line bar's own sign for the open screen.
            f.addView(View(act).apply { background = UiKit.shape(act, AppTheme.accent(), 0, UiKit.R_PILL) },
                FrameLayout.LayoutParams(dp(20), dp(3), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        return f
    }

    private fun picture(item: MenuItem) = ImageView(act).apply {
        setImageResource(item.icon)
        if (item.service == null) setColorFilter(if (item.tab == active) AppTheme.accent() else AppTheme.textSecondary())
    }

    private fun name(item: MenuItem, sp: Float): TextView =
        UiKit.text(act, I18n.tr(item.title), sp, if (item.tab == active) AppTheme.accent() else AppTheme.text(), UiKit.MEDIUM).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    /** The ground of an icon; the open screen's has a ring. */
    private fun tile(item: MenuItem, fill: Int, stroke: Int): Drawable? =
        if (item.tab == active) shape.tile(fill, AppTheme.accent(), 2) else shape.tile(fill, stroke)

    /** Makes [v] the button of [item]. When its name is not written on it ([named]), a long press shows it. */
    private fun button(v: View, item: MenuItem, named: Boolean) {
        val ground = v.background
        v.isClickable = true
        v.isFocusable = true
        v.isSelected = item.tab == active
        v.contentDescription = item.spoken
        if (!named) TooltipCompat.setTooltipText(v, item.spoken)
        v.background = RippleDrawable(ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.accent(), 0x30)), ground,
            if (ground == null) UiKit.shape(act, -0x1, 0, 18) else null)
        v.setOnClickListener { pick(item.tab) }
    }

    /** Stands [v] on the bar, [width] wide and no higher than the screen has room for. */
    private fun sheet(v: View, width: Int) {
        val partial = shape.line && width < screen.width
        shape.dress(v, left = partial && fromRight, right = partial && !fromRight)
        o.addView(v)
        val bottom = top - shape.gap
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((bottom - dp(48)).coerceAtLeast(dp(48)), View.MeasureSpec.AT_MOST))
        stand(v, width, v.measuredHeight, bottom)
    }

    /** From the side where the bar starts, or over the middle of the island. */
    private fun stand(v: View, width: Int, height: Int, bottom: Int) {
        val x = when {
            shape.island -> (left + right - width) / 2
            fromRight -> right - width
            else -> left
        }
        put(v, x, bottom - height, width, height)
        v.isClickable = true   // a tap between two entries is not a tap outside
        v.pivotX = menuX - x
        v.pivotY = height.toFloat()
        // The bar covers what is still behind it, so a joined sheet slides out of the bar; a card grows from the Menu item.
        moves.add(if (shape.line) Move(v, 0f, dp(32).toFloat(), 1f) else Move(v, 0f, dp(12).toFloat(), 0.92f))
    }

    /** Places are counted from the left of the screen in both directions. */
    @Suppress("RtlHardcoded")
    private fun put(v: View, x: Int, y: Int, width: Int, height: Int) {
        val lp = FrameLayout.LayoutParams(width, height, Gravity.LEFT or Gravity.TOP)
        lp.leftMargin = x
        lp.topMargin = y
        if (v.parent == null) o.addView(v, lp) else v.layoutParams = lp
    }

    private companion object {
        const val GRID_TEXT = 12.5f
        /** Height above the bar for the tallest arc, the wheel (dp). */
        const val ARC_NEEDS = 252
        /** A grid on a wide screen does not grow beyond this (dp), and stays on the side of the Menu item. */
        const val SHEET_MAX = 420
        const val LIST_WIDTH = 272
    }
}
