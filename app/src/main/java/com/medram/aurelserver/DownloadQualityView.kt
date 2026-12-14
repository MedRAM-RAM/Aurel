package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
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

    init {
        root.addView(UiKit.text(activity, I18n.tr("Download quality"), 20f, AppTheme.text(), UiKit.BOLD))
        root.addView(UiKit.caption(activity, I18n.tr("Select a resolution and download size. Applying changes the profile of existing titles. Size limits also affect other profiles using the same quality.")))
        listOf(480, 720, 1080, 2160).forEach { resolution ->
            val item = RadioButton(activity).apply {
                id = View.generateViewId()
                text = if (resolution == 2160) "4K" else "${resolution}p"
                setTextColor(AppTheme.text())
                tag = resolution
                minHeight = UiKit.dp(activity, 48f)
            }
            choices.addView(item)
            val value = UiKit.caption(activity, I18n.tr("Smaller downloads"))
            choices.addView(value)
            val slider = SeekBar(activity).apply {
                max = 2
                progress = 0
                contentDescription = "${resolution}p " + I18n.tr("Download size")
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        value.text = I18n.tr(listOf("Smaller downloads", "Medium downloads", "Larger downloads")[progress])
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {}
                })
            }
            sliders[resolution] = slider
            choices.addView(slider)
        }
        root.addView(choices)
        root.addView(UiKit.button(activity, I18n.tr("Suggest settings for my device"), AppTheme.inner(), AppTheme.text(), AppTheme.outline()) {
            val recommendation = QualityRecommendation.forDevice(activity)
            select(recommendation.resolution, recommendation.size)
            result.text = I18n.tr("Review the suggested settings, then tap Apply.")
        })
        movies.text = I18n.tr("Movies") + " · Radarr"
        series.text = I18n.tr("TV shows") + " · Sonarr"
        movies.setTextColor(AppTheme.text())
        series.setTextColor(AppTheme.text())
        movies.isChecked = true
        series.isChecked = true
        root.addView(movies)
        root.addView(series)
        root.addView(UiKit.button(activity, I18n.tr("Apply"), AppTheme.accent(), AppTheme.onAccent(), 0) {
            apply()
        })
        root.addView(result)
        DownloadQuality.lastChoice(activity)?.let { select(it.resolution, it.size) }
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
                    "${service.uppercase()}: ${error.message}"
                }
            }
            activity.runOnUiThread {
                busy = false
                result.text = outcomes.joinToString("\n")
            }
        }, "download-quality").start()
    }
}
