package com.jellyarr.app.settings

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.ThemedGradient
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiStyle
import com.jellyarr.app.ui.Widgets

/**
 * Settings > Appearance: language, style, theme mode, accent colour, corners and contrast. A colour change recolours
 * the visible views in place ([restartForTheme] -> Retheme); a corner change rebuilds the screen, since shapes are
 * drawn when views are made.
 */
class AppearanceSettings(private val kit: SettingsKit, private val restartForTheme: Runnable) {
    private val act = kit.act
    private val modeButtons = ArrayList<TextView>()
    private val swatches = ArrayList<Pair<Int, FrameLayout>>()
    private val styleButtons = ArrayList<TextView>()
    private val cornerButtons = ArrayList<TextView>()
    private val navButtons = ArrayList<TextView>()

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        modeButtons.clear()
        swatches.clear()
        styleButtons.clear()
        cornerButtons.clear()
        navButtons.clear()
        val section = UiKit.column(act)

        section.addView(kit.sectionHeader("LANGUAGE"))
        val langCard = kit.sectionCard()
        val langValues = arrayOf(I18n.LANG_SYSTEM, I18n.LANG_EN, I18n.LANG_AR)
        val langLabels = arrayOf("System", "English", "العربية")
        val langRow = UiKit.row(act)
        langLabels.forEachIndexed { i, label ->
            val chip = segment(label)
            chip.background = UiKit.shape(act, if (langValues[i] == I18n.getChoice()) AppTheme.accentContainer() else AppTheme.inner(), 0, 12)
            chip.setTextColor(if (langValues[i] == I18n.getChoice()) AppTheme.onAccentContainer() else AppTheme.textSecondary())
            chip.setOnClickListener {
                if (langValues[i] != I18n.getChoice()) {
                    I18n.setLanguage(act, langValues[i])
                    act.recreate()
                }
            }
            langRow.addView(chip, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        langCard.addView(langRow)
        section.addView(langCard)

        section.addView(kit.sectionHeader("STYLE"))
        val styleCard = kit.sectionCard()
        styleCard.addView(segmentRow(AppTheme.STYLE_NAMES, styleButtons) { i ->
            if (i != AppTheme.getStyle()) {
                AppTheme.setStyle(act, i)
                restartForTheme.run()
                paint()
            }
        })
        styleCard.addView(UiKit.caption(act, I18n.tr("Jellyarr: the logo's indigo and violet. Control room: graphite and hairlines. Navy: the earlier deep-blue look.")),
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
                    paint()
                }
            }
            modeButtons.add(b)
            modeRow.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        card.addView(modeRow)

        val ids = ArrayList<Int>()
        if (AppTheme.isDynamicAvailable()) ids.add(AppTheme.ACCENT_DYNAMIC)
        ids.addAll(AppTheme.ACCENT_NAMES.indices)
        val accentRow = UiKit.row(act)
        ids.forEach { id ->
            val dot = FrameLayout(act)
            dot.isClickable = true
            dot.isFocusable = true
            dot.contentDescription = if (id == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[id]
            dot.setOnClickListener {
                if (AppTheme.getAccentIndex() != id) {
                    AppTheme.setAccent(act, id)
                    restartForTheme.run()
                    paint()
                }
            }
            swatches.add(id to dot)
            accentRow.addView(dot, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
        }
        card.addView(accentRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        section.addView(card)

        section.addView(kit.sectionHeader("SHAPE & CONTRAST"))
        val shapeCard = kit.sectionCard()
        shapeCard.addView(UiKit.text(act, I18n.tr("Corners"), 13.5f, AppTheme.text(), UiKit.BOLD),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        shapeCard.addView(segmentRow(AppTheme.CORNER_NAMES, cornerButtons) { i ->
            if (i != AppTheme.getCorners()) {
                AppTheme.setCorners(act, i)
                act.recreate()
            }
        })
        shapeCard.addView(kit.switchRow("High contrast", "Brighter secondary text and stronger outlines", AppTheme.isHighContrast()) { _, on ->
            if (on != AppTheme.isHighContrast()) {
                AppTheme.setHighContrast(act, on)
                restartForTheme.run()
                paint()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        section.addView(shapeCard)

        section.addView(kit.sectionHeader("BOTTOM BAR"))
        val navCard = kit.sectionCard()
        navCard.addView(segmentRow(AppTheme.NAV_NAMES, navButtons) { i ->
            if (i != AppTheme.getNavStyle(act)) {
                AppTheme.setNavStyle(act, i)
                act.recreate()
            }
        })
        navCard.addView(UiKit.caption(act, I18n.tr("Floating: a rounded card above the screen. Line: flat along the bottom edge, with a small glowing mark on the open screen.")),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        section.addView(navCard)

        val reset = Widgets.button(act, "RESET TO DEFAULT", AppTheme.card(), AppTheme.textSecondary())
        reset.setOnClickListener {
            AppTheme.resetAll(act)
            act.recreate()
        }
        section.addView(reset, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        paint()
        return section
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
        isSingleLine = true
        isClickable = true
        isFocusable = true
    }

    /** Marks the chosen mode and accent with the current palette. */
    private fun paint() {
        val mode = AppTheme.getMode(act)
        modeButtons.forEachIndexed { i, b ->
            val sel = MODE_VALUES[i] == mode
            b.background = UiKit.shape(act, if (sel) AppTheme.accentContainer() else AppTheme.inner(), 0, 12)
            b.setTextColor(if (sel) AppTheme.onAccentContainer() else AppTheme.textSecondary())
        }
        fun mark(list: List<TextView>, chosen: Int) = list.forEachIndexed { i, b ->
            val sel = i == chosen
            b.background = UiKit.shape(act, if (sel) AppTheme.accentContainer() else AppTheme.inner(), 0, 12)
            b.setTextColor(if (sel) AppTheme.onAccentContainer() else AppTheme.textSecondary())
        }
        mark(styleButtons, AppTheme.getStyle())
        mark(cornerButtons, AppTheme.getCorners())
        mark(navButtons, AppTheme.getNavStyle(act))
        val current = AppTheme.getAccentIndex()
        swatches.forEach { (id, dot) ->
            val color = AppTheme.accentPreview(act, id)
            val sel = id == current
            dot.background = ThemedGradient().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (sel) setStroke(dp(3), AppTheme.text()) else setStroke(dp(1), AppTheme.outline())
            }
            dot.removeAllViews()
            if (sel) {
                dot.addView(TextView(act).apply {
                    text = "✓"
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(AppTheme.contrastOn(color))
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    companion object {
        private val MODE_LABELS = arrayOf("System", "Light", "Dark", "AMOLED")
        private val MODE_VALUES = intArrayOf(AppTheme.MODE_SYSTEM, AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)

        /** "Control room · Dark · Signal": the summary shown on the Appearance menu row. */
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
