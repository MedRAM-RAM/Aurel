package com.medram.aurelserver.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.home.ServiceTiles
import com.termux.R

/**
 * Settings > Appearance & language, in three tabs: a ready-made look with the mode and the accent, the finer choices
 * (surface, ground, icon colours, corners, bottom bar, contrast), and the services on Home. Every change that alters
 * colours or shapes rebuilds the screen behind a cross-fade ([restartForTheme] -> ThemeSwitch), so all of the app takes
 * it, including screens that are not on screen.
 */
class AppearanceSettings(private val kit: SettingsKit, private val restartForTheme: Runnable) {
    private val act = kit.act
    private var customBox: LinearLayout? = null

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View = kit.pages(PAGE, "Look" to ::lookPage, "Details" to ::detailsPage, "Home" to ::homePage)

    // ---- look: language, ready-made looks, mode, accent ----

    private fun lookPage(): View {
        val page = UiKit.column(act)
        page.addView(languageRow())

        page.addView(kit.sectionHeader("Ready-made looks"))
        val chosen = AppTheme.getLook(act)
        AppTheme.LOOKS.indices.chunked(LOOKS_PER_ROW).forEach { ids ->
            val row = UiKit.row(act)
            row.gravity = Gravity.TOP
            ids.forEachIndexed { i, id ->
                row.addView(lookOption(id, id == chosen), LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(10) })
            }
            page.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        page.addView(kit.caption(I18n.tr(if (chosen < 0) "Your own mix. Pick a look to start again from it." else AppTheme.LOOKS[chosen].hint)))

        page.addView(kit.sectionHeader("Mode"))
        page.addView(choices(MODE_LABELS, MODE_VALUES.indexOf(AppTheme.getMode(act))) { i ->
            change(MODE_VALUES[i] != AppTheme.getMode(act)) { AppTheme.setMode(act, MODE_VALUES[i]) }
        })

        page.addView(kit.sectionHeader("Accent colour"))
        val current = AppTheme.getAccentIndex()
        AppTheme.accentChoices().chunked(SWATCHES_PER_ROW).forEach { ids ->
            val row = UiKit.row(act)
            ids.forEach { id -> row.addView(swatch(id, id == current), LinearLayout.LayoutParams(0, dp(52), 1f)) }
            repeat(SWATCHES_PER_ROW - ids.size) { row.addView(View(act), LinearLayout.LayoutParams(0, dp(52), 1f)) }
            page.addView(row)
        }
        page.addView(kit.caption(I18n.tr(accentName()), top = 4).apply { gravity = Gravity.CENTER })
        return page
    }

    private fun languageRow(): View {
        val codes = I18n.languages.keys.toList()
        val labels = I18n.languages.values.toTypedArray()
        labels[0] = I18n.tr("System")
        val selected = codes.indexOf(I18n.getChoice())
        val picker = UiKit.button(act, labels[selected], AppTheme.card(), AppTheme.text(), AppTheme.cardStroke()) {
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
        val arrow = act.getDrawable(R.drawable.ic_chevron_down)?.mutate()
        arrow?.setTint(AppTheme.textMuted())
        picker.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
        val col = UiKit.column(act)
        col.addView(kit.sectionHeader("Language"))
        col.addView(picker, LinearLayout.LayoutParams(-1, dp(52)))
        return col
    }

    /** A small picture of Home in a look, with its name under it. */
    private fun lookOption(id: Int, sel: Boolean): View {
        val look = AppTheme.LOOKS[id]
        val col = UiKit.column(act)
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.isClickable = true
        col.isFocusable = true
        col.isSelected = sel
        col.contentDescription = I18n.tr(look.name) + ". " + I18n.tr(look.hint)
        col.addView(LookPicture(act, AppTheme.lookPreview(act, id), look, sel), LinearLayout.LayoutParams(-1, dp(148)))
        col.addView(UiKit.text(act, I18n.tr(look.name), 13f, if (sel) AppTheme.text() else AppTheme.textSecondary(),
            if (sel) UiKit.BOLD else UiKit.MEDIUM).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        col.setOnClickListener { change(!sel) { AppTheme.setLook(act, id) } }
        return col
    }

    private fun swatch(id: Int, sel: Boolean): View {
        val color = AppTheme.accentPreview(act, id)
        val dot = FrameLayout(act)
        dot.isClickable = true
        dot.isFocusable = true
        dot.isSelected = sel
        dot.contentDescription = I18n.tr(if (id == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[id])
        androidx.core.view.ViewCompat.setTooltipText(dot, dot.contentDescription)
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (sel) setStroke(dp(3), AppTheme.text())
        }
        if (sel) {
            dot.addView(ImageView(act).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(AppTheme.contrastOn(color))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        dot.setOnClickListener { change(!sel) { AppTheme.setAccent(act, id) } }
        return FrameLayout(act).apply { addView(dot, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)) }
    }

    // ---- details ----

    private fun detailsPage(): View {
        val page = UiKit.column(act)
        page.addView(kit.sectionHeader("Cards"))
        page.addView(choices(AppTheme.SURFACE_NAMES, AppTheme.getSurface()) { i ->
            change(i != AppTheme.getSurface()) { AppTheme.setSurface(act, i) }
        })
        page.addView(kit.sectionHeader("Background colour"))
        page.addView(choices(AppTheme.GROUND_NAMES, AppTheme.getGround()) { i ->
            change(i != AppTheme.getGround()) { AppTheme.setGround(act, i) }
        })
        page.addView(kit.sectionHeader("Icon colours"))
        page.addView(choices(AppTheme.ICON_NAMES, AppTheme.getIcons()) { i ->
            change(i != AppTheme.getIcons()) { AppTheme.setIcons(act, i) }
        })
        page.addView(kit.sectionHeader("Corners"))
        page.addView(choices(AppTheme.CORNER_NAMES, AppTheme.getCorners()) { i ->
            change(i != AppTheme.getCorners()) { AppTheme.setCorners(act, i) }
        })
        page.addView(kit.sectionHeader("Bottom bar"))
        page.addView(choices(AppTheme.NAV_NAMES, AppTheme.getNavStyle(act)) { i ->
            change(i != AppTheme.getNavStyle(act)) { AppTheme.setNavStyle(act, i) }
        })
        val card = kit.sectionCard()
        card.addView(kit.switchRow("High contrast", "Brighter secondary text and stronger outlines", AppTheme.isHighContrast()) { _, on ->
            change(on != AppTheme.isHighContrast()) { AppTheme.setHighContrast(act, on) }
        })
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20); bottomMargin = dp(12) })
        page.addView(Widgets.button(act, "RESET TO DEFAULT", AppTheme.card(), AppTheme.text()).apply {
            setOnClickListener {
                AppTheme.resetAll(act)
                ServiceTiles.reset(act)
                restartForTheme.run()
            }
        })
        return page
    }

    // ---- the services on Home ----

    private fun homePage(): View {
        val page = UiKit.column(act)
        page.addView(kit.sectionHeader("Layout"))
        page.addView(choices(ServiceTiles.LAYOUT_NAMES, ServiceTiles.layout(act)) { i -> ServiceTiles.setLayout(act, i) })
        page.addView(kit.sectionHeader("Order"))
        page.addView(choices(ServiceTiles.ORDER_NAMES, ServiceTiles.orderMode(act)) { i ->
            ServiceTiles.setOrderMode(act, i)
            fillCustom()
        })
        val box = UiKit.column(act).also { customBox = it }
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        fillCustom()
        return page
    }

    /** The user's own order of the services, with up / down buttons; shown when the order is Custom. */
    private fun fillCustom() {
        val box = customBox ?: return
        box.removeAllViews()
        val custom = ServiceTiles.orderMode(act) == ServiceTiles.ORDER_CUSTOM
        box.visibility = if (custom) View.VISIBLE else View.GONE
        if (!custom) return
        val ids = ServiceTiles.custom(act)
        ids.forEachIndexed { pos, id ->
            val name = I18n.tr(ServiceLooks.title(id))
            val row = UiKit.row(act)
            row.setPaddingRelative(dp(16), 0, dp(4), 0)
            row.background = UiKit.shape(act, AppTheme.card(), AppTheme.cardStroke(), UiKit.R_INNER)
            row.addView(UiKit.text(act, name, 15f, AppTheme.text(), UiKit.MEDIUM), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(arrow(0f, I18n.tr("Move up") + ", " + name, pos > 0) { ServiceTiles.setCustom(act, ServiceTiles.move(ids, id, -1)); fillCustom() })
            row.addView(arrow(180f, I18n.tr("Move down") + ", " + name, pos < ids.size - 1) { ServiceTiles.setCustom(act, ServiceTiles.move(ids, id, 1)); fillCustom() })
            box.addView(row, LinearLayout.LayoutParams(-1, dp(56)).apply { if (pos > 0) topMargin = dp(6) })
        }
    }

    private fun arrow(turn: Float, label: String, enabled: Boolean, onClick: () -> Unit) = ImageView(act).apply {
        setImageResource(R.drawable.ic_arrow_up)
        rotation = turn
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        setColorFilter(if (enabled) AppTheme.text() else AppTheme.withAlpha(AppTheme.textMuted(), 0x60))
        isEnabled = enabled
        isClickable = enabled
        background = UiKit.rowRipple(act)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
    }

    // ---- helpers ----

    /** One choice out of a few, as a bar of equal cells; two rows when four names would not fit side by side. */
    private fun choices(names: Array<String>, selected: Int, pick: (Int) -> Unit): View {
        val cells = ArrayList<TextView>()
        val col = UiKit.column(act)
        val perRow = if (names.size > 3) 2 else names.size
        names.indices.chunked(perRow).forEachIndexed { r, ids ->
            val row = UiKit.row(act)
            ids.forEachIndexed { k, i ->
                val b = UiKit.segment(act, I18n.tr(names[i]), i == selected)
                b.isClickable = true
                b.isFocusable = true
                b.setOnClickListener {
                    cells.forEachIndexed { n, t -> UiKit.styleSegment(act, t, n == i) }
                    pick(i)
                }
                cells.add(b)
                row.addView(b, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { if (k > 0) marginStart = dp(8) })
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = dp(8) })
        }
        return col
    }

    private fun change(differs: Boolean, apply: () -> Unit) {
        if (!differs) return
        apply()
        restartForTheme.run()
    }

    /** Home in miniature: the sign, two services, the bottom bar, in the look's own colours. */
    private class LookPicture(c: Context, private val p: AppTheme.Preview, private val look: AppTheme.Look, private val sel: Boolean) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private val d = c.resources.displayMetrics.density

        private fun box(canvas: Canvas, l: Float, t: Float, right: Float, b: Float, radius: Float, fill: Int, stroke: Int = 0) {
            r.set(l, t, right, b)
            if (fill != 0) {
                paint.style = Paint.Style.FILL
                paint.color = fill
                canvas.drawRoundRect(r, radius, radius, paint)
            }
            if (stroke != 0) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = d
                paint.color = stroke
                canvas.drawRoundRect(r, radius, radius, paint)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val pageR = AppTheme.radius(16f).coerceAtLeast(6f) * d
            fun corner(v: Float) = v * p.radius * d
            /** A box given from the reading edge, so the picture mirrors with the language. */
            fun part(start: Float, t: Float, end: Float, b: Float, radius: Float, fill: Int, stroke: Int = 0) =
                if (rtl) box(canvas, w - end, t, w - start, b, radius, fill, stroke) else box(canvas, start, t, end, b, radius, fill, stroke)
            box(canvas, d, d, w - d, h - d, pageR, p.bg)
            val m = 9 * d
            // the lit sign: a word and its row of bulbs
            part(m, m, w - m, m + 40 * d, corner(12f), p.fill)
            part(m + 8 * d, m + 9 * d, m + 40 * d, m + 17 * d, 3 * d, p.onFill)
            paint.style = Paint.Style.FILL
            paint.color = p.onFill
            var x = m + 10 * d
            while (x < w - m - 8 * d) {
                canvas.drawCircle(x, m + 30 * d, 1.5f * d, paint)
                x += 7 * d
            }
            // two services
            var y = m + 48 * d
            if (look.surface == AppTheme.SURFACE_OPEN) {
                for (i in 0..1) {
                    part(m, y + 4 * d, m + 9 * d, y + 13 * d, 2 * d, p.sections[i])
                    part(m + 15 * d, y + 6 * d, w * 0.72f, y + 11 * d, 2 * d, p.text)
                    box(canvas, m, y + 20 * d, w - m, y + 21 * d, 0f, p.line)
                    y += 23 * d
                }
            } else {
                val half = (w - 2 * m - 6 * d) / 2
                for (i in 0..1) {
                    val s = m + i * (half + 6 * d)
                    val fill = if (look.surface == AppTheme.SURFACE_FILLED && look.icons == AppTheme.ICONS_SECTION)
                        AppTheme.mix(p.card, p.sections[i], 0.12f) else p.card
                    part(s, y, s + half, y + 40 * d, corner(9f), fill, p.stroke)
                    part(s + 6 * d, y + 7 * d, s + 15 * d, y + 16 * d, 2 * d, p.sections[i])
                    part(s + 6 * d, y + 26 * d, s + half * 0.75f, y + 31 * d, 2 * d, p.text)
                }
            }
            // the bottom bar
            val bottom = h - m
            when (look.nav) {
                AppTheme.NAV_LINE -> {
                    box(canvas, d, h - 21 * d, w - d, h - 20 * d, 0f, p.line)
                    dots(canvas, m, w - m, h - 11 * d, p.fill)
                }
                AppTheme.NAV_ISLAND -> {
                    box(canvas, w * 0.18f, bottom - 17 * d, w * 0.82f, bottom, 9 * d, p.nav, p.line)
                    dots(canvas, w * 0.18f, w * 0.82f, bottom - 8.5f * d, p.fill)
                }
                else -> {
                    box(canvas, m, bottom - 17 * d, w - m, bottom, corner(9f), p.nav, p.line)
                    dots(canvas, m, w - m, bottom - 8.5f * d, p.fill)
                }
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (if (sel) 3f else 1f) * d
            paint.color = if (sel) AppTheme.text() else AppTheme.outline()
            val e = paint.strokeWidth / 2
            r.set(e, e, w - e, h - e)
            canvas.drawRoundRect(r, pageR, pageR, paint)
        }

        private fun dots(canvas: Canvas, from: Float, to: Float, y: Float, on: Int) {
            paint.style = Paint.Style.FILL
            for (i in 0..3) {
                paint.color = if (i == 1) on else p.muted
                canvas.drawCircle(from + (to - from) * (i + 0.5f) / 4, y, (if (i == 1) 4f else 2.5f) * d, paint)
            }
        }
    }

    companion object {
        /** Key of the section's tabs in [SettingsKit.openPage]. */
        const val PAGE = SettingsPages.APPEARANCE
        private const val SWATCHES_PER_ROW = 6
        private const val LOOKS_PER_ROW = 3
        private val MODE_LABELS = arrayOf("System", "Light", "Dark", "AMOLED")
        private val MODE_VALUES = intArrayOf(AppTheme.MODE_SYSTEM, AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)

        private fun accentName(): String {
            val a = AppTheme.getAccentIndex()
            return if (a == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[a]
        }

        /** "Aurel · Dark · العربية": what the Settings row shows under its name. */
        @JvmStatic
        fun summary(c: Context): String {
            val look = AppTheme.getLook(c)
            val first = if (look >= 0) I18n.tr(AppTheme.LOOKS[look].name)
            else I18n.tr(MODE_LABELS[MODE_VALUES.indexOf(AppTheme.getMode(c)).coerceAtLeast(0)]) + " · " + I18n.tr(accentName())
            val lang = I18n.languages[I18n.currentLanguage()] ?: "English"
            return "$first · $lang"
        }
    }
}
