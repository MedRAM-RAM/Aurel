package com.medram.aurelserver.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ThemedGradient
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.home.ServiceTiles

/**
 * Settings > Appearance: language, style, theme mode, accent colour, corners, contrast, the bottom bar and the Home
 * service tiles. Every change that alters colours or shapes rebuilds the screen behind a cross-fade
 * ([restartForTheme] -> ThemeSwitch), so all of the app takes it, including screens that are not on screen.
 */
class AppearanceSettings(private val kit: SettingsKit, private val restartForTheme: Runnable) {
    private val act = kit.act
    private val modeButtons = ArrayList<TextView>()
    private val swatches = ArrayList<Pair<Int, FrameLayout>>()
    private val cornerButtons = ArrayList<TextView>()
    private val navButtons = ArrayList<TextView>()
    private val layoutButtons = ArrayList<TextView>()
    private val orderButtons = ArrayList<TextView>()
    private var customBox: LinearLayout? = null

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        modeButtons.clear()
        swatches.clear()
        cornerButtons.clear()
        navButtons.clear()
        layoutButtons.clear()
        orderButtons.clear()
        val section = UiKit.column(act)

        section.addView(kit.sectionHeader("LANGUAGE"))
        val codes = I18n.languages.keys.toList()
        val labels = I18n.languages.values.toTypedArray()
        labels[0] = I18n.tr("System")
        val selected = codes.indexOf(I18n.getChoice())
        val picker = UiKit.outline(act, labels[selected]) {
            ThemedAlert(act)
                .setTitle(I18n.tr("Language"))
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (index != selected) {
                        I18n.setLanguage(act, codes[index])
                        restartForTheme.run()
                    }
                }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }
        picker.contentDescription = I18n.tr("Language") + ", " + labels[selected]
        picker.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        val arrow = act.getDrawable(com.termux.R.drawable.ic_chevron_down)?.mutate()
        arrow?.setTint(AppTheme.textSecondary())
        picker.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
        section.addView(picker, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(12) })

        section.addView(kit.sectionHeader("STYLE"))
        val styleCard = kit.sectionCard()
        val styleRow = UiKit.row(act)
        AppTheme.STYLE_NAMES.forEachIndexed { i, name ->
            styleRow.addView(styleOption(i, name), LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
        styleCard.addView(styleRow)
        styleCard.addView(UiKit.caption(act, I18n.tr(STYLE_HINTS[AppTheme.getStyle()])),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        section.addView(styleCard)

        section.addView(kit.sectionHeader("THEME"))
        val card = kit.sectionCard()
        val modeRow = UiKit.row(act)
        MODE_LABELS.forEachIndexed { i, label ->
            val b = segment(label)
            b.setOnClickListener {
                if (MODE_VALUES[i] != AppTheme.getMode(act)) {
                    AppTheme.setMode(act, MODE_VALUES[i])
                    restartForTheme.run()
                }
            }
            modeButtons.add(b)
            modeRow.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        card.addView(modeRow)
        if (AppTheme.getMode(act) == AppTheme.MODE_AMOLED) {
            card.addView(UiKit.caption(act, I18n.tr("AMOLED: pure black background, cards and bars; only lines and inner boxes keep a trace of colour.")),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        card.addView(UiKit.text(act, I18n.tr("Accent colour"), 13.5f, AppTheme.text(), UiKit.BOLD),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16); bottomMargin = dp(6) })
        val ids = ArrayList<Int>()
        if (AppTheme.isDynamicAvailable()) ids.add(AppTheme.ACCENT_DYNAMIC)
        ids.addAll(AppTheme.ACCENT_NAMES.indices)
        // Circles in a grid: every swatch keeps the same round size whatever the screen width.
        ids.chunked(SWATCHES_PER_ROW).forEach { chunk ->
            val row = UiKit.row(act)
            chunk.forEach { id -> row.addView(swatch(id), LinearLayout.LayoutParams(0, dp(50), 1f)) }
            repeat(SWATCHES_PER_ROW - chunk.size) { row.addView(View(act), LinearLayout.LayoutParams(0, dp(50), 1f)) }
            card.addView(row)
        }
        val a = AppTheme.getAccentIndex()
        card.addView(UiKit.caption(act, I18n.tr(if (a == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[a])).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        section.addView(card)

        section.addView(kit.sectionHeader("SHAPE & CONTRAST"))
        val shapeCard = kit.sectionCard()
        shapeCard.addView(UiKit.text(act, I18n.tr("Corners"), 13.5f, AppTheme.text(), UiKit.BOLD),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        shapeCard.addView(segmentRow(AppTheme.CORNER_NAMES, cornerButtons) { i ->
            if (i != AppTheme.getCorners()) {
                AppTheme.setCorners(act, i)
                restartForTheme.run()
            }
        })
        shapeCard.addView(kit.switchRow("High contrast", "Brighter secondary text and stronger outlines", AppTheme.isHighContrast()) { _, on ->
            if (on != AppTheme.isHighContrast()) {
                AppTheme.setHighContrast(act, on)
                restartForTheme.run()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        section.addView(shapeCard)

        section.addView(kit.sectionHeader("BOTTOM BAR"))
        val navCard = kit.sectionCard()
        navCard.addView(segmentRow(AppTheme.NAV_NAMES, navButtons) { i ->
            if (i != AppTheme.getNavStyle(act)) {
                AppTheme.setNavStyle(act, i)
                restartForTheme.run()
            }
        })
        navCard.addView(UiKit.caption(act, I18n.tr("Icons only; a long press shows the name. Floating: a card across the width. Line: flat along the bottom edge with a glowing mark. Island: a compact bar in the middle.")),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        section.addView(navCard)

        section.addView(kit.sectionHeader("HOME SERVICES"))
        val homeCard = kit.sectionCard()
        homeCard.addView(UiKit.text(act, I18n.tr("Layout"), 13.5f, AppTheme.text(), UiKit.BOLD),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        homeCard.addView(segmentRow(ServiceTiles.LAYOUT_NAMES, layoutButtons) { i ->
            ServiceTiles.setLayout(act, i)
            paint()
        })
        homeCard.addView(UiKit.caption(act, I18n.tr("Balanced: rows that always fill the width (5 services = 3 + 2). Grid: three fixed columns. Compact: two columns of short tiles. List: one per row with its uptime.")),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        homeCard.addView(UiKit.text(act, I18n.tr("Order"), 13.5f, AppTheme.text(), UiKit.BOLD),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16); bottomMargin = dp(8) })
        homeCard.addView(segmentRow(ServiceTiles.ORDER_NAMES, orderButtons) { i ->
            ServiceTiles.setOrderMode(act, i)
            paint()
            fillCustom()
        })
        val box = UiKit.column(act).also { customBox = it }
        homeCard.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        fillCustom()
        section.addView(homeCard)

        val reset = Widgets.button(act, "RESET TO DEFAULT", AppTheme.card(), AppTheme.textSecondary())
        reset.setOnClickListener {
            AppTheme.resetAll(act)
            ServiceTiles.reset(act)
            restartForTheme.run()
        }
        section.addView(reset, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        paint()
        return section
    }

    /** A small picture of a style in the current mode and accent, with its name under it. */
    private fun styleOption(i: Int, name: String): View {
        val col = UiKit.column(act)
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.isClickable = true
        col.isFocusable = true
        col.contentDescription = I18n.tr(name)
        val sel = i == AppTheme.getStyle()
        col.addView(StylePreview(act, AppTheme.stylePreview(act, i), sel, i == AppTheme.STYLE_TONAL), LinearLayout.LayoutParams(-1, dp(74)))
        col.addView(UiKit.text(act, I18n.tr(name), 12f, if (sel) AppTheme.accent() else AppTheme.textSecondary(),
            if (sel) UiKit.BOLD else UiKit.MEDIUM).apply {
            gravity = Gravity.CENTER
            isSingleLine = true
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        col.setOnClickListener {
            if (i != AppTheme.getStyle()) {
                AppTheme.setStyle(act, i)
                restartForTheme.run()
            }
        }
        return col
    }

    private fun swatch(id: Int): View {
        val cell = FrameLayout(act)
        val dot = FrameLayout(act)
        dot.isClickable = true
        dot.isFocusable = true
        dot.contentDescription = I18n.tr(if (id == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[id])
        androidx.core.view.ViewCompat.setTooltipText(dot, dot.contentDescription)
        dot.setOnClickListener {
            if (AppTheme.getAccentIndex() != id) {
                AppTheme.setAccent(act, id)
                restartForTheme.run()
            }
        }
        swatches.add(id to dot)
        cell.addView(dot, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
        return cell
    }

    /** The user's own order of the tiles, with up / down buttons; shown when the order is Custom. */
    private fun fillCustom() {
        val box = customBox ?: return
        box.removeAllViews()
        if (ServiceTiles.orderMode(act) != ServiceTiles.ORDER_CUSTOM) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val ids = ServiceTiles.custom(act)
        val names = ServiceTiles.KNOWN.toMap() + ("transmission" to com.medram.aurelserver.services.QBit.name(act))
        ids.forEachIndexed { pos, id ->
            val row = UiKit.row(act)
            row.setPadding(dp(12), 0, dp(4), 0)
            row.background = UiKit.shape(act, AppTheme.inner(), 0, UiKit.R_INNER)
            row.addView(UiKit.text(act, (pos + 1).toString(), 12f, AppTheme.textMuted(), UiKit.BOLD),
                LinearLayout.LayoutParams(dp(22), -2))
            row.addView(UiKit.text(act, names[id] ?: id, 14f, AppTheme.text(), UiKit.MEDIUM), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(arrow("↑", "Move up", pos > 0) { ServiceTiles.setCustom(act, ServiceTiles.move(ids, id, -1)); fillCustom() })
            row.addView(arrow("↓", "Move down", pos < ids.size - 1) { ServiceTiles.setCustom(act, ServiceTiles.move(ids, id, 1)); fillCustom() })
            box.addView(row, LinearLayout.LayoutParams(-1, dp(48)).apply { if (pos > 0) topMargin = dp(6) })
        }
    }

    private fun arrow(glyph: String, label: String, enabled: Boolean, onClick: () -> Unit) = TextView(act).apply {
        text = glyph
        textSize = 18f
        typeface = UiKit.BOLD
        gravity = Gravity.CENTER
        contentDescription = I18n.tr(label)
        setTextColor(if (enabled) AppTheme.text() else AppTheme.withAlpha(AppTheme.textMuted(), 0x60))
        isEnabled = enabled
        isClickable = enabled
        background = UiKit.rowRipple(act)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick() }
    }

    private fun segmentRow(labels: Array<String>, into: MutableList<TextView>, pick: (Int) -> Unit): View {
        val row = UiKit.row(act)
        labels.forEachIndexed { i, label ->
            val b = segment(label)
            b.setOnClickListener { pick(i) }
            into.add(b)
            row.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        return row
    }

    private fun segment(label: String) = TextView(act).apply {
        text = I18n.tr(label)
        textSize = 12f
        typeface = UiKit.BOLD
        gravity = Gravity.CENTER
        maxLines = 2
        setPadding(dp(4), 0, dp(4), 0)
        isClickable = true
        isFocusable = true
    }

    private fun mark(b: TextView, sel: Boolean) {
        b.background = UiKit.shape(act, if (sel) AppTheme.accentContainer() else AppTheme.inner(), if (sel) AppTheme.accent() else 0, 12)
        b.setTextColor(if (sel) AppTheme.onAccentContainer() else AppTheme.textSecondary())
    }

    /** Marks every chosen option with the current palette. */
    private fun paint() {
        val mode = AppTheme.getMode(act)
        modeButtons.forEachIndexed { i, b -> mark(b, MODE_VALUES[i] == mode) }
        fun markAll(list: List<TextView>, chosen: Int) = list.forEachIndexed { i, b -> mark(b, i == chosen) }
        markAll(cornerButtons, AppTheme.getCorners())
        markAll(navButtons, AppTheme.getNavStyle(act))
        markAll(layoutButtons, ServiceTiles.layout(act))
        markAll(orderButtons, ServiceTiles.orderMode(act))
        val current = AppTheme.getAccentIndex()
        swatches.forEach { (id, dot) ->
            val color = AppTheme.accentPreview(act, id)
            val sel = id == current
            dot.background = ThemedGradient().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                // The chosen one gets a thick ring in the text colour and a check mark.
                if (sel) setStroke(dp(3), AppTheme.text()) else setStroke(dp(1), AppTheme.withAlpha(AppTheme.text(), 0x30))
            }
            dot.scaleX = if (sel) 1.08f else 1f
            dot.scaleY = dot.scaleX
            dot.removeAllViews()
            if (sel) {
                dot.addView(TextView(act).apply {
                    text = "✓"
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(AppTheme.contrastOn(color))
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    /** A miniature screen in a style's colours: page, a card with two text lines, an accent button. */
    private class StylePreview(c: Context, private val p: IntArray, private val selected: Boolean, private val tonal: Boolean) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private val d = c.resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val rad = AppTheme.radius(14f) * d
            // page
            paint.style = Paint.Style.FILL
            paint.color = p[0]
            r.set(d, d, w - d, h - d)
            canvas.drawRoundRect(r, rad, rad, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (selected) 2.5f * d else d
            paint.color = if (selected) p[3] else p[2]
            canvas.drawRoundRect(r, rad, rad, paint)
            // card
            val m = 9 * d
            r.set(m, m, w - m, h - m - 12 * d)
            paint.style = Paint.Style.FILL
            paint.color = p[1]
            val cr = AppTheme.radius(8f) * d
            canvas.drawRoundRect(r, cr, cr, paint)
            if (!tonal || p[1] == p[0]) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = d
                paint.color = p[2]
                canvas.drawRoundRect(r, cr, cr, paint)
            }
            // text lines
            paint.style = Paint.Style.FILL
            paint.color = p[4]
            val lx = r.left + 7 * d
            r.set(lx, r.top + 7 * d, lx + (w - 2 * m) * 0.55f, r.top + 11 * d)
            canvas.drawRoundRect(r, 2 * d, 2 * d, paint)
            paint.color = p[5]
            r.set(lx, r.bottom + 5 * d, lx + (w - 2 * m) * 0.35f, r.bottom + 8 * d)
            canvas.drawRoundRect(r, 2 * d, 2 * d, paint)
            // accent button
            paint.color = p[3]
            r.set(w - m - 26 * d, h - m - 8 * d, w - m, h - m)
            canvas.drawRoundRect(r, 4 * d, 4 * d, paint)
            paint.color = p[6]
            r.set(m, h - m - 8 * d, m + 18 * d, h - m)
            canvas.drawRoundRect(r, 4 * d, 4 * d, paint)
        }
    }

    companion object {
        private const val SWATCHES_PER_ROW = 6
        private val MODE_LABELS = arrayOf("System", "Light", "Dark", "AMOLED")
        private val MODE_VALUES = intArrayOf(AppTheme.MODE_SYSTEM, AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)
        private val STYLE_HINTS = arrayOf(
            "Control room: neutral graphite and hairlines; only buttons and highlights take the accent.",
            "Tonal: filled cards tinted with the accent and almost no borders.",
            "Aurel Server: a deep ground tinted with the accent and outlined cards (the logo's indigo with violet).",
        )

        /** "Aurel Server · Dark · Violet": the summary shown on the Appearance menu row. */
        @JvmStatic
        fun summary(c: Context): String {
            val m = AppTheme.getMode(c)
            val i = MODE_VALUES.indexOf(m)
            val mode = if (i >= 0) MODE_LABELS[i] else "AMOLED"
            val a = AppTheme.getAccentIndex()
            val accent = if (a == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[a]
            return I18n.tr(AppTheme.STYLE_NAMES[AppTheme.getStyle()]) + " · " + I18n.tr(mode) + " · " + I18n.tr(accent)
        }
    }
}
