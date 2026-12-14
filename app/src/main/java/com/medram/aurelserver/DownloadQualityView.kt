package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.content.res.ColorStateList
import android.view.Gravity
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.services.QualityRecommendation.Size
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.QualityRecommendation

/** User-facing selection. Network requests are performed only after Apply. */
class DownloadQualityView(private val activity: Activity) {
    private val root = UiKit.column(activity)
    private val choices = RadioGroup(activity)
    private val sliders = LinkedHashMap<Int, SeekBar>()
    private val movies = CheckBox(activity)
    private val series = CheckBox(activity)
    private val result = UiKit.caption(activity, "")
    private var busy = false
        set(value) {
            field = value
            fun enable(view: View) {
                view.isEnabled = !value
                if (view is android.view.ViewGroup) {
                    for (i in 0 until view.childCount) enable(view.getChildAt(i))
                }
            }
            enable(root)
        }

    private val levels = listOf("Smaller downloads", "Medium downloads", "Larger downloads")
    private val resolutions = listOf(480, 720, 1080, 2160)
    private val estimates = UiKit.text(activity, "", 14f, AppTheme.text(), UiKit.MEDIUM)
    private val labels = levels.map { UiKit.text(activity, I18n.tr(it), 13f, AppTheme.textSecondary(), UiKit.MEDIUM) }
    private val panel = UiKit.column(activity)
    private fun dp(value: Int) = UiKit.dp(activity, value.toFloat())
    private fun full(height: Int = -2) = LinearLayout.LayoutParams(-1, height)
    private fun heading(text: String) = UiKit.text(activity, I18n.tr(text), 16f, AppTheme.text(), UiKit.BOLD)
    private val selectedResolution get() = choices.findViewById<RadioButton>(choices.checkedRadioButtonId)?.tag as? Int

    init {
        root.addView(heading("Download quality"))
        val suggest = UiKit.button(activity, I18n.tr("Suggest settings for my device"), AppTheme.inner(),
            AppTheme.text(), AppTheme.outline()) { suggest() }
        root.addView(suggest, full().apply { topMargin = dp(10) })
        panel.setPadding(dp(12), dp(14), dp(12), dp(14))
        panel.background = UiKit.shape(activity, AppTheme.card(), AppTheme.outline(), UiKit.R_INNER)
        root.addView(panel, full().apply { topMargin = dp(12) })
        choices.orientation = RadioGroup.HORIZONTAL
        panel.addView(choices, full())
        resolutions.forEach { resolution ->
            val item = RadioButton(activity).apply {
                id = View.generateViewId()
                text = if (resolution == 2160) "4K" else "${resolution}p"
                tag = resolution
                buttonDrawable = null
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                textSize = 14f
                minWidth = 0
                minHeight = dp(48)
            }
            choices.addView(item, RadioGroup.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        panel.addView(heading("Download size"), full().apply { topMargin = dp(16) })
        for (resolution in resolutions) {
            val slider = SeekBar(activity).apply {
                max = 2
                progress = 0
                thumbTintList = ColorStateList.valueOf(AppTheme.accent())
                progressTintList = thumbTintList
                progressBackgroundTintList = ColorStateList.valueOf(AppTheme.textMuted())
                contentDescription = "${resolution}p " + I18n.tr("Download size")
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) result.text = ""
                        render()
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {}
                })
            }
            sliders[resolution] = slider
            panel.addView(slider, full(dp(48)))
        }
        val row = UiKit.row(activity)
        labels.forEachIndexed { index, label ->
            label.gravity = Gravity.CENTER
            label.minHeight = dp(48)
            label.setOnClickListener {
                selectedResolution?.let { sliders.getValue(it).progress = index }
                result.text = ""
            }
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        }
        panel.addView(row, full())
        estimates.gravity = Gravity.CENTER
        estimates.setPadding(dp(6), dp(10), dp(6), dp(10))
        estimates.background = UiKit.shape(activity, AppTheme.inner(), 0, UiKit.R_INNER)
        panel.addView(estimates, full().apply { topMargin = dp(8) })
        choices.setOnCheckedChangeListener { _, _ ->
            result.text = ""
            render()
        }
        render()
        root.addView(heading("Apply to"), full().apply { topMargin = dp(16) })
        movies.text = I18n.tr("Movies") + " · Radarr"
        series.text = I18n.tr("TV shows") + " · Sonarr"
        val services = UiKit.row(activity)
        root.addView(services, full().apply { bottomMargin = dp(10) })
        for (box in listOf(movies, series)) {
            box.setTextColor(AppTheme.text())
            box.minHeight = dp(48)
            box.isChecked = true
            box.setOnCheckedChangeListener { _, _ -> result.text = "" }
            box.textSize = 14f
            box.buttonTintList = ColorStateList.valueOf(AppTheme.accent())
            services.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(UiKit.caption(activity, I18n.tr("Existing titles will switch profiles. Size limits are shared across profiles at this resolution.")), full())
        root.addView(UiKit.button(activity, I18n.tr("Apply"), AppTheme.accent(), AppTheme.onAccent(), 0) {
            apply()
        }, full().apply { topMargin = dp(12) })
        root.addView(result, full())
        val film = DownloadQuality.lastChoice(activity, "radarr")
        val tv = DownloadQuality.lastChoice(activity, "sonarr")
        if (film != null && film == tv) select(film.resolution, film.size)
    }

    private fun render() {
        val resolution = selectedResolution
        for (i in resolutions.indices) {
            val button = choices.getChildAt(i) as RadioButton
            val on = resolutions[i] == resolution
            button.background = UiKit.shape(activity, if (on) AppTheme.accent() else AppTheme.inner(),
                if (on) 0 else AppTheme.outline(), UiKit.R_INNER)
            button.setTextColor(if (on) AppTheme.onAccent() else AppTheme.text())
            sliders.getValue(resolutions[i]).visibility = if (on) View.VISIBLE else View.GONE
        }
        val level = sliders[resolution]?.progress
        labels.forEachIndexed { i, label ->
            label.visibility = if (level == null) View.GONE else View.VISIBLE
            label.setTextColor(if (i == level) AppTheme.accent() else AppTheme.textSecondary())
            label.background = if (i == level) UiKit.shape(activity, AppTheme.inner(), AppTheme.accent(), UiKit.R_INNER) else null
        }
        if (resolution == null || level == null) {
            estimates.text = I18n.tr("Choose a resolution to adjust size")
            return
        }
        val maximum = DownloadQuality.maxPerMinute(resolution, Size.entries[level])
        estimates.text = I18n.tr("Estimated upper limits") + "\n" +
            I18n.tr("Movie (120 min)") + "  " + I18n.displayText(StackPresets.human(maximum * 120)) + "\n" +
            I18n.tr("Episode (45 min)") + "  " + I18n.displayText(StackPresets.human(maximum * 45))
    }

    private fun suggest() {
        if (busy) return
        busy = true
        Thread({
            val choice = runCatching { QualityRecommendation.forDevice(activity.applicationContext) }.getOrNull()
            activity.runOnUiThread {
                busy = false
                if (choice != null) select(choice.resolution, choice.size)
                result.text = I18n.tr(if (choice == null) "Could not read device settings." else "Review the suggested settings, then tap Apply.")
            }
        }, "quality-suggestion").start()
    }

    fun view(): View = root

    private fun select(resolution: Int, size: QualityRecommendation.Size) {
        for (i in 0 until choices.childCount) {
            val child = choices.getChildAt(i)
            if (child is RadioButton && child.tag == resolution) choices.check(child.id)
        }
        sliders[resolution]?.progress = size.ordinal
    }

    private fun apply() {
        if (busy) return
        val selected = choices.findViewById<RadioButton>(choices.checkedRadioButtonId)
        if (selected == null || (!movies.isChecked && !series.isChecked)) {
            result.text = I18n.tr("Choose a resolution and at least one service.")
            return
        }
        val resolution = selected.tag as Int
        val size = QualityRecommendation.Size.entries[sliders.getValue(resolution).progress]
        val services = listOfNotNull(if (movies.isChecked) "radarr" else null, if (series.isChecked) "sonarr" else null)
        busy = true
        result.text = I18n.tr("Applying…")
        Thread({
            val outcomes = services.map { service ->
                try {
                    DownloadQuality.apply(activity.applicationContext, service, resolution, size)
                    "${service.uppercase()}: ✓"
                } catch (error: Exception) {
                    val reason = if (error.suppressed.isEmpty()) "Could not apply quality" else "Check service settings. Some changes could not be restored."
                    "${service.uppercase()} · " + I18n.tr(reason) + "\n" + error.message
                }
            }
            activity.runOnUiThread {
                busy = false
                result.text = outcomes.joinToString("\n")
            }
        }, "download-quality").start()
    }
}
