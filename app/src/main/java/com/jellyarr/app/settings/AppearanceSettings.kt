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
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiStyle
import com.jellyarr.app.ui.Widgets

/**
 * Settings > Appearance: language, theme mode, accent colour (Material You when available) and a live preview.
 * Colours are baked into the views, so a change calls [restartForTheme], which rebuilds the activity.
 */
class AppearanceSettings(private val kit: SettingsKit, private val restartForTheme: Runnable) {
    private val act = kit.act

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val section = UiKit.column(act)

        section.addView(kit.sectionHeader("LANGUAGE"))
        val langCard = kit.sectionCard()
        langCard.addView(title("Language"))
        langCard.addView(hint("Choose the app language. The app restarts its screens to apply it."))
        val langValues = arrayOf(I18n.LANG_SYSTEM, I18n.LANG_EN, I18n.LANG_AR)
        val langLabels = arrayOf("System", "English", "العربية")
        val current = I18n.getChoice()
        langCard.addView(chips(langLabels, langValues.map { it == current }, 12f) { i ->
            if (langValues[i] != I18n.getChoice()) {
                I18n.setLanguage(act, langValues[i])
                act.recreate()
            }
        })
        section.addView(langCard)

        section.addView(kit.sectionHeader("THEME"))
        val modeCard = kit.sectionCard()
        modeCard.addView(title("Mode"))
        modeCard.addView(hint("System follows your phone. AMOLED uses pure black to save battery on OLED screens."))
        val mode = AppTheme.getMode(act)
        modeCard.addView(chips(MODE_LABELS, MODE_VALUES.map { it == mode }, 11f) { i ->
            if (MODE_VALUES[i] != AppTheme.getMode(act)) {
                AppTheme.setMode(act, MODE_VALUES[i])
                restartForTheme.run()
            }
        })
        section.addView(modeCard)

        section.addView(kit.sectionHeader("COLORS"))
        val accentCard = kit.sectionCard()
        accentCard.addView(title("Accent color"))
        accentCard.addView(hint(if (AppTheme.isDynamicAvailable()) "Dynamic (Material You) takes its colors from your wallpaper."
        else "Dynamic colors (Material You) need Android 12 or newer."))
        val ids = ArrayList<Int>()
        if (AppTheme.isDynamicAvailable()) ids.add(AppTheme.ACCENT_DYNAMIC)
        ids.addAll(AppTheme.ACCENT_NAMES.indices)
        val perRow = 5
        val currentAccent = AppTheme.getAccentIndex()
        for (chunk in ids.chunked(perRow)) {
            val row = UiKit.row(act)
            chunk.forEach { id -> row.addView(swatch(id, id == currentAccent), LinearLayout.LayoutParams(0, -2, 1f)) }
            // keep the last row's swatches as wide as the others
            repeat(perRow - chunk.size) { row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f)) }
            accentCard.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        section.addView(accentCard)

        section.addView(kit.sectionHeader("PREVIEW"))
        val preview = kit.sectionCard()
        val btns = UiKit.row(act)
        listOf(
            Widgets.button(act, "Filled", AppTheme.accent(), AppTheme.onAccent()),
            Widgets.button(act, "Tonal", AppTheme.card(), AppTheme.accent()),
            Widgets.button(act, "Outlined", AppTheme.card(), AppTheme.text()),
        ).forEachIndexed { i, b ->
            btns.addView(b, LinearLayout.LayoutParams(0, dp(40), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        preview.addView(btns)
        preview.addView(kit.divider())
        val swRow = UiKit.row(act)
        swRow.gravity = Gravity.CENTER_VERTICAL
        swRow.addView(title("Switch"), LinearLayout.LayoutParams(0, -2, 1f))
        swRow.addView(UiStyle.newSwitch(act).apply { isChecked = true })
        preview.addView(swRow)
        section.addView(preview)

        val reset = Widgets.button(act, "RESET TO DEFAULT", AppTheme.card(), AppTheme.textSecondary())
        reset.setOnClickListener {
            AppTheme.setAccent(act, 0)
            AppTheme.setMode(act, AppTheme.MODE_AMOLED)
            restartForTheme.run()
        }
        section.addView(reset, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(4) })
        return section
    }

    private fun title(text: String) = TextView(act).apply {
        this.text = text
        textSize = 13.5f
        typeface = UiKit.BOLD
        setTextColor(AppTheme.text())
    }

    private fun hint(text: String) = TextView(act).apply {
        this.text = text
        textSize = 11f
        setTextColor(AppTheme.textMuted())
        setPadding(0, dp(2), 0, dp(10))
    }

    /** A row of equal chips; the selected one is ticked and tinted. */
    private fun chips(labels: Array<String>, selected: List<Boolean>, sizeSp: Float, onPick: (Int) -> Unit): LinearLayout {
        val seg = UiKit.row(act)
        labels.forEachIndexed { i, label ->
            val sel = selected[i]
            val chip = Widgets.button(act, (if (sel) "✓ " else "") + label,
                if (sel) AppTheme.accentContainer() else AppTheme.card(),
                if (sel) AppTheme.onAccentContainer() else AppTheme.textSecondary())
            chip.textSize = sizeSp
            chip.setPadding(dp(4), 0, dp(4), 0)
            chip.setOnClickListener { onPick(i) }
            seg.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        return seg
    }

    private fun swatch(accentId: Int, selected: Boolean): View {
        val cell = UiKit.column(act).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
        }
        val name = if (accentId == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[accentId]
        cell.contentDescription = name + if (selected) ", selected" else ""
        val color = AppTheme.accentPreview(act, accentId)

        val circle = FrameLayout(act)
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (selected) setStroke(dp(3), AppTheme.text()) else setStroke(dp(1), AppTheme.outline())
        }
        if (selected) {
            circle.addView(TextView(act).apply {
                text = "✓"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(AppTheme.contrastOn(color))
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
        }
        cell.addView(circle, LinearLayout.LayoutParams(dp(44), dp(44)))
        cell.addView(TextView(act).apply {
            text = name
            textSize = 10f
            setTextColor(if (selected) AppTheme.text() else AppTheme.textMuted())
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(0, dp(4), 0, 0)
        })
        cell.setOnClickListener {
            if (AppTheme.getAccentIndex() != accentId) {
                AppTheme.setAccent(act, accentId)
                restartForTheme.run()
            }
        }
        return cell
    }

    companion object {
        private val MODE_LABELS = arrayOf("System", "Light", "Dark", "AMOLED")
        private val MODE_VALUES = intArrayOf(AppTheme.MODE_SYSTEM, AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)

        /** "Dark · Teal": the summary shown on the Appearance menu row. */
        @JvmStatic
        fun summary(c: Context): String {
            val m = AppTheme.getMode(c)
            val i = MODE_VALUES.indexOf(m)
            val mode = if (i >= 0) MODE_LABELS[i] else "AMOLED"
            val a = AppTheme.getAccentIndex()
            val accent = if (a == AppTheme.ACCENT_DYNAMIC) "Dynamic" else AppTheme.ACCENT_NAMES[a]
            return I18n.tr(mode) + " · " + I18n.tr(accent)
        }
    }
}
