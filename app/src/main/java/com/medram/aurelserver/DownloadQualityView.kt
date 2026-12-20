package com.medram.aurelserver

import android.app.Activity
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.medram.aurelserver.discover.DiscoverQuality
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.QualityRecommendation
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.ui.ThemedAlert

/**
 * Download quality, the whole of it on one screen: what each service downloads right now, the resolution and size
 * everything new should use, and — folded away — the smart filters, the exact size limits and the extra ready-made
 * profiles. One APPLY writes all of it, through [DownloadQuality]; nothing is sent to a service before that.
 *
 * Titles already in the library keep the profile they have. The choice applies to what is added afterwards, from
 * Discover, from Trakt lists or by hand in Radarr / Sonarr.
 */
class DownloadQualityView(private val activity: Activity) {

    private val root = UiKit.column(activity)
    private val services = listOf("radarr", "sonarr")

    private var presets: StackPresets? = null
    private val sel = StackPresets.Selection()

    private val cards = LinkedHashMap<String, Card>()
    private val chips = LinkedHashMap<String, TextView>()
    private val levelLabels = ArrayList<TextView>()
    private lateinit var slider: SeekBar
    private lateinit var estimate: TextView
    private val targets = LinkedHashMap<String, CheckBox>()
    private val sizeInputs = LinkedHashMap<String, List<EditText>>()
    private lateinit var advanced: LinearLayout
    private lateinit var advancedToggle: TextView
    private lateinit var sizeBox: LinearLayout
    private val result = UiKit.caption(activity, "")
    private val generations = HashMap<String, Int>()

    private var busy = false
        set(value) {
            field = value
            fun enable(view: View) {
                view.isEnabled = !value
                if (view is ViewGroup) for (i in 0 until view.childCount) enable(view.getChildAt(i))
            }
            enable(root)
        }

    /** One service row of "Active now": its own loading, error and retry state. */
    private class Card(val container: LinearLayout, val status: TextView)

    private val levels = listOf("Smaller downloads", "Medium downloads", "Larger downloads")

    init {
        build()
    }

    fun view(): View = root

    /** The screen was opened again: read what the services report now. */
    fun reload() {
        if (presets != null) for (service in services) load(service)
    }

    private fun dp(value: Int) = UiKit.dp(activity, value.toFloat())
    private fun full(height: Int = -2) = LinearLayout.LayoutParams(-1, height)
    private fun heading(text: String) = UiKit.text(activity, I18n.tr(text), 16f, AppTheme.text(), UiKit.BOLD)

    private fun card(): LinearLayout {
        val box = UiKit.column(activity)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))
        box.background = UiKit.shape(activity, AppTheme.card(), AppTheme.outline(), UiKit.R_INNER)
        return box
    }

    // ------------------------------------------------------------------ layout

    private fun build() {
        val loaded = try {
            StackPresets.load(activity)
        } catch (error: Throwable) {
            root.addView(UiKit.caption(activity, I18n.tr("Could not load the presets: ") + error.message))
            return
        }
        presets = loaded
        StackPresets.lastSelection(activity)?.let { saved ->
            try { sel.restore(saved) } catch (_: Exception) { /* keep the defaults if unreadable */ }
        }
        if (sel.filterKeys.isEmpty()) for (f in loaded.formats) if (f.defaultOn) sel.filterKeys.add(f.key)
        sel.indexerIds.clear()
        sel.ownProfile = true

        buildActive()
        buildChoice(loaded)
        buildAdvanced(loaded)

        root.addView(UiKit.button(activity, I18n.tr("Apply"), AppTheme.accent(), AppTheme.onAccent(), 0) { apply() },
            full().apply { topMargin = dp(16) })
        root.addView(result, full())
        for (service in services) load(service)
    }

    // ---- what is active now

    private fun buildActive() {
        root.addView(UiKit.overline(activity, "ACTIVE NOW"))
        root.addView(UiKit.caption(activity, I18n.tr("The profile each service gives to new titles. Tap a service to use one of its other profiles instead.")))
        for (service in services) {
            val container = card()
            root.addView(container, full().apply { topMargin = dp(8) })
            container.addView(UiKit.text(activity, I18n.tr(if (service == "radarr") "Movies · Radarr" else "Series · Sonarr"),
                15f, AppTheme.text(), UiKit.BOLD))
            val status = UiKit.caption(activity, I18n.tr("Loading quality profiles…"))
            container.addView(status)
            cards[service] = Card(container, status)
        }
    }

    private fun load(service: String) {
        val card = cards[service] ?: return
        val request = (generations[service] ?: 0) + 1
        generations[service] = request
        card.status.text = I18n.tr("Loading quality profiles…")
        card.container.isClickable = false
        Thread({
            val loaded = try {
                if (service == "radarr") {
                    val api = RadarrApi.get(activity)
                    DiscoverQuality.load({ api.qualityProfiles() }, { api.movies() }, runCatching { api.qualityDefinitions() }.getOrNull())
                } else {
                    val api = SonarrApi.get(activity)
                    DiscoverQuality.load({ api.qualityProfiles() }, { api.series() }, runCatching { api.qualityDefinitions() }.getOrNull())
                }
            } catch (error: Exception) {
                activity.runOnUiThread {
                    if (request != generations[service]) return@runOnUiThread
                    card.status.text = I18n.tr(reason(error)) + "\n" + I18n.tr("Tap to retry")
                    tappable(card) { load(service) }
                }
                return@Thread
            }
            activity.runOnUiThread {
                if (request != generations[service]) return@runOnUiThread
                if (loaded.profiles.isEmpty()) {
                    card.status.text = I18n.tr("No quality profiles available. Tap to retry.")
                    tappable(card) { load(service) }
                    return@runOnUiThread
                }
                showActive(service, card, loaded)
            }
        }, "quality-profiles-$service").start()
    }

    private fun showActive(service: String, card: Card, loaded: DiscoverQuality.Loaded) {
        fun update() {
            val selected = DiscoverQuality.selected(activity, service)
            val active = if (selected == 0) loaded.profiles.firstOrNull() else loaded.profiles.firstOrNull { it.id == selected }
            val choice = DownloadQuality.lastChoice(activity, service)
            val lines = ArrayList<String>()
            lines.add(active?.name ?: I18n.tr("The chosen profile no longer exists"))
            if (choice != null) lines.add(I18n.displayText(label(choice.resolution)) + " · " + I18n.tr(levels[choice.level]))
            active?.details?.takeIf { it.isNotEmpty() }?.let { lines.add(I18n.displayText(it)) }
            if (selected == 0) lines.add(I18n.tr("Nothing chosen yet: the first profile is used."))
            lines.add(if (loaded.libraryAvailable)
                I18n.tr("In the library") + ": " + I18n.displayText(loaded.profiles.filter { it.titleCount > 0 }
                    .joinToString(" · ") { "${it.name} ${it.titleCount}" }.ifEmpty { "0" })
            else I18n.tr("Could not load library counts. Profiles are still available."))
            lines.add(I18n.tr("Tap to choose a profile"))
            card.status.text = lines.joinToString("\n")
        }
        update()
        tappable(card) {
            val selected = DiscoverQuality.selected(activity, service)
            val current = if (selected == 0) loaded.profiles.first().id else selected
            ThemedAlert(activity)
                .setTitle(I18n.tr(if (service == "radarr") "Movies · Radarr" else "Series · Sonarr"))
                .setSingleChoiceItems(loaded.profiles.map { it.name }.toTypedArray(),
                    loaded.profiles.indexOfFirst { it.id == current }) { dialog, which ->
                    DiscoverQuality.select(activity, service, loaded.profiles[which].id)
                    update()
                    dialog.dismiss()
                }
                .setNegativeButton(I18n.tr("CANCEL"), null).show()
        }
    }

    private fun tappable(card: Card, action: () -> Unit) {
        card.container.isClickable = true
        card.container.isFocusable = true
        card.container.minimumHeight = dp(48)
        card.container.setOnClickListener { action() }
    }

    private fun reason(error: Exception): String = when {
        SonarrApi.isNoKey(error) -> "The service API key is not available yet."
        SonarrApi.isAuthError(error) || RadarrApi.statusOf(error) == 401 || RadarrApi.statusOf(error) == 403 -> "The service rejected its API key."
        SonarrApi.isNotRunning(error) || RadarrApi.isOffline(error) -> "Could not connect to the service. It may be starting."
        error is SonarrApi.ApiException && error.kind == SonarrApi.ApiException.TIMEOUT -> "The service took too long to respond."
        error is RadarrApi.ApiException && error.status == 0 && error.message?.contains("key", true) == true -> "The service API key is not available yet."
        else -> "Could not load quality profiles from the service."
    }

    // ---- the choice itself

    private fun label(resolution: String): String = when (resolution) {
        "2160p" -> "4K"
        "1080p" -> "1080p"
        else -> "720p"
    }

    private fun buildChoice(presets: StackPresets) {
        val head = UiKit.overline(activity, "NEW DOWNLOADS")
        head.setPadding(0, dp(20), 0, dp(2))
        root.addView(head)
        val panel = card()
        root.addView(panel, full().apply { topMargin = dp(8) })

        val row = UiKit.row(activity)
        panel.addView(row, full())
        for (resolution in StackPresets.RESOLUTIONS) {
            val chip = UiKit.text(activity, label(resolution), 14f, AppTheme.text(), UiKit.MEDIUM)
            chip.gravity = Gravity.CENTER
            chip.minHeight = dp(48)
            chip.tag = resolution
            chip.contentDescription = label(resolution) + " " + I18n.tr("Download quality")
            chip.setOnClickListener {
                sel.resolution = resolution
                sel.customSizes.clear()
                result.text = ""
                renderChoice()
            }
            chips[resolution] = chip
            row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }

        panel.addView(heading("Download size"), full().apply { topMargin = dp(16) })
        slider = SeekBar(activity).apply {
            max = 2
            progress = sel.level
            contentDescription = I18n.tr("Download size")
            thumbTintList = ColorStateList.valueOf(AppTheme.accent())
            progressTintList = thumbTintList
            progressBackgroundTintList = ColorStateList.valueOf(AppTheme.textMuted())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (sel.level == progress) return
                    sel.level = progress
                    sel.customSizes.clear()
                    if (fromUser) result.text = ""
                    renderChoice()
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        panel.addView(slider, full(dp(48)))

        val labels = UiKit.row(activity)
        levels.forEachIndexed { index, name ->
            val label = UiKit.text(activity, I18n.tr(name), 13f, AppTheme.textSecondary(), UiKit.MEDIUM)
            label.gravity = Gravity.CENTER
            label.minHeight = dp(48)
            label.setOnClickListener { slider.progress = index }
            levelLabels.add(label)
            labels.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        }
        panel.addView(labels, full())

        estimate = UiKit.text(activity, "", 14f, AppTheme.text(), UiKit.MEDIUM)
        estimate.gravity = Gravity.CENTER
        estimate.setPadding(dp(6), dp(10), dp(6), dp(10))
        estimate.background = UiKit.shape(activity, AppTheme.inner(), 0, UiKit.R_INNER)
        panel.addView(estimate, full().apply { topMargin = dp(8) })

        root.addView(UiKit.button(activity, I18n.tr("Suggest settings for my device"), AppTheme.inner(),
            AppTheme.text(), AppTheme.outline()) { suggest() }, full().apply { topMargin = dp(10) })

        root.addView(heading("Apply to"), full().apply { topMargin = dp(16) })
        val boxes = UiKit.row(activity)
        root.addView(boxes, full())
        for (service in services) {
            val box = CheckBox(activity)
            box.text = I18n.tr(if (service == "radarr") "Movies" else "TV shows") + " · " +
                (if (service == "radarr") "Radarr" else "Sonarr")
            box.setTextColor(AppTheme.text())
            box.minHeight = dp(48)
            box.textSize = 14f
            box.buttonTintList = ColorStateList.valueOf(AppTheme.accent())
            box.isChecked = if (service == "radarr") sel.radarr else sel.sonarr
            box.setOnCheckedChangeListener { _, checked ->
                if (service == "radarr") sel.radarr = checked else sel.sonarr = checked
                result.text = ""
            }
            targets[service] = box
            boxes.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(UiKit.caption(activity, I18n.tr("Titles already in the library keep their own profile; this is for what is added from now on.")), full())
    }

    private fun renderChoice() {
        val presets = presets ?: return
        for ((resolution, chip) in chips) {
            val on = resolution == sel.resolution
            chip.background = UiKit.shape(activity, if (on) AppTheme.accent() else AppTheme.inner(),
                if (on) 0 else AppTheme.outline(), UiKit.R_INNER)
            chip.setTextColor(if (on) AppTheme.onAccent() else AppTheme.text())
        }
        if (slider.progress != sel.level) slider.progress = sel.level
        levelLabels.forEachIndexed { index, label ->
            label.setTextColor(if (index == sel.level) AppTheme.accent() else AppTheme.textSecondary())
            label.background = if (index == sel.level)
                UiKit.shape(activity, AppTheme.inner(), AppTheme.accent(), UiKit.R_INNER) else null
        }
        val movie = presets.effectiveSize("radarr", sel.resolution, sel)
        val episode = presets.effectiveSize("sonarr", sel.resolution, sel)
        estimate.text = I18n.tr("Up to") + "\n" +
            I18n.tr("Movie") + "  " + I18n.displayText(movie?.let { StackPresets.human(it[2]) } ?: "—") + "\n" +
            I18n.tr("Episode") + "  " + I18n.displayText(episode?.let { StackPresets.human(it[2]) } ?: "—")
        renderSizes()
    }

    private fun suggest() {
        if (busy) return
        busy = true
        Thread({
            val choice = runCatching { QualityRecommendation.forDevice(activity.applicationContext) }.getOrNull()
            activity.runOnUiThread {
                busy = false
                if (choice != null) {
                    sel.resolution = choice.resolution
                    sel.level = choice.level
                    sel.customSizes.clear()
                    renderChoice()
                }
                result.text = I18n.tr(if (choice == null) "Could not read device settings." else "Review the suggested settings, then tap Apply.")
            }
        }, "quality-suggestion").start()
    }

    // ---- advanced

    private fun buildAdvanced(presets: StackPresets) {
        advancedToggle = UiKit.text(activity, "", 14f, AppTheme.accent(), UiKit.BOLD)
        advancedToggle.minHeight = dp(48)
        advancedToggle.gravity = Gravity.CENTER_VERTICAL
        advancedToggle.setPadding(dp(2), dp(10), dp(2), dp(6))
        root.addView(advancedToggle, full().apply { topMargin = dp(12) })

        advanced = UiKit.column(activity)
        advanced.visibility = View.GONE
        root.addView(advanced, full())
        advancedToggle.setOnClickListener {
            advanced.visibility = if (advanced.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            renderAdvancedToggle()
        }
        renderAdvancedToggle()

        advanced.addView(UiKit.overline(activity, "SMART FILTERS"))
        advanced.addView(UiKit.caption(activity, I18n.tr("Rules written into the profile. Block = never downloaded; +N = preferred when several releases match.")))
        for (format in presets.formats) advanced.addView(filterRow(format))

        val options = UiKit.overline(activity, "OPTIONS")
        options.setPadding(0, dp(18), 0, dp(2))
        advanced.addView(options)
        advanced.addView(switchRow("Take 720p when there is no 1080p",
            "With 1080p chosen, a title that has no 1080p release is downloaded in 720p instead of waiting.", sel.fallback720) { sel.fallback720 = it })
        advanced.addView(switchRow("Allow quality upgrades",
            "Download a better version later, up to the profile cutoff. This uses extra data and storage.", sel.upgrades) { sel.upgrades = it })
        advanced.addView(switchRow("Set download size limits",
            "Write the limits below into the service. They apply to every profile of that resolution, including your own.", sel.sizeLimits) { sel.sizeLimits = it })

        val sizes = UiKit.overline(activity, "SIZE LIMITS")
        sizes.setPadding(0, dp(18), 0, dp(2))
        advanced.addView(sizes)
        advanced.addView(UiKit.caption(activity, I18n.tr("Estimates in MB, not fixed file caps: longer videos are allowed larger files. Editing a value replaces the size level for that resolution.")))
        sizeBox = UiKit.column(activity)
        advanced.addView(sizeBox, full())

        val extra = UiKit.overline(activity, "EXTRA PROFILES")
        extra.setPadding(0, dp(18), 0, dp(2))
        advanced.addView(extra)
        advanced.addView(UiKit.caption(activity, I18n.tr("Created next to your own profile, for you to pick above. They do not change what is active.")))
        for (profile in presets.profiles) advanced.addView(profileRow(presets, profile))

        renderChoice()
    }

    private fun renderAdvancedToggle() {
        val open = advanced.visibility == View.VISIBLE
        advancedToggle.text = I18n.tr("Advanced") + "  " + (if (open) "▴" else "▾")
    }

    private fun filterRow(format: StackPresets.Format): View {
        val block = format.score <= -1000
        val color = if (block) AppTheme.danger() else AppTheme.success()
        val badge = UiKit.text(activity, if (block) I18n.tr("Block") else "+" + format.score, 10.5f, color, UiKit.BOLD)
        badge.setPadding(dp(7), dp(1), dp(7), dp(1))
        badge.background = UiKit.shape(activity, AppTheme.withAlpha(color, 0x22), 0, UiKit.R_PILL)
        return switchRow(format.name, format.description, sel.filterKeys.contains(format.key), badge) {
            if (it) sel.filterKeys.add(format.key) else sel.filterKeys.remove(format.key)
        }
    }

    private fun switchRow(title: String, note: String?, checked: Boolean, badge: View? = null, toggle: (Boolean) -> Unit): View {
        val line = UiKit.row(activity)
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(0, dp(6), 0, dp(6))
        val text = UiKit.column(activity)
        val top = UiKit.row(activity)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(UiKit.text(activity, I18n.tr(title), 14f, AppTheme.text(), UiKit.MEDIUM))
        if (badge != null) top.addView(badge, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(8) })
        text.addView(top)
        if (!note.isNullOrEmpty()) text.addView(UiKit.caption(activity, I18n.tr(note)))
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val switch = UiStyle.newSwitch(activity)
        switch.isChecked = checked
        switch.setOnCheckedChangeListener { _, value ->
            toggle(value)
            result.text = ""
        }
        line.addView(switch)
        line.isClickable = true
        line.setOnClickListener { switch.isChecked = !switch.isChecked }
        return line
    }

    private fun profileRow(presets: StackPresets, profile: StackPresets.Profile): View {
        val on = sel.profileIds.contains(profile.id)
        return switchRow(presets.fullName(profile.name), profile.summary, on) {
            if (it) sel.profileIds.add(profile.id) else sel.profileIds.remove(profile.id)
        }
    }

    /** The exact limits of the chosen resolution, one row per service: min, preferred, max in MB. */
    private fun renderSizes() {
        val presets = presets ?: return
        if (!this::sizeBox.isInitialized) return
        sizeBox.removeAllViews()
        sizeInputs.clear()
        for (service in services) {
            val minutes = presets.runtime[service] ?: if (service == "radarr") 120 else 45
            val values = presets.effectiveSize(service, sel.resolution, sel) ?: continue
            val key = "$service/${sel.resolution}"
            sizeBox.addView(UiKit.caption(activity, I18n.tr(if (service == "radarr") "Movie" else "Episode") +
                " · " + I18n.displayText("$minutes ") + I18n.tr("minutes") + " · " + I18n.displayText(label(sel.resolution))))
            val row = UiKit.row(activity)
            val fields = listOf("Minimum MB", "Preferred MB", "Maximum MB").mapIndexed { index, title ->
                val column = UiKit.column(activity)
                column.addView(UiKit.caption(activity, I18n.tr(title)))
                val input = UiKit.input(activity, I18n.tr(title)).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    setText(trim(values[index]))
                    minHeight = dp(48)
                    contentDescription = I18n.tr(if (service == "radarr") "Movie" else "Episode") + " " +
                        label(sel.resolution) + " " + I18n.tr(title)
                }
                column.addView(input)
                row.addView(column, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
                input
            }
            sizeInputs[key] = fields
            row.setPadding(0, 0, 0, dp(12))
            sizeBox.addView(row)
        }
        val reset = UiKit.text(activity, I18n.tr("Back to the size level"), 14f, AppTheme.accent(), UiKit.MEDIUM)
        reset.minHeight = dp(48)
        reset.gravity = Gravity.CENTER
        reset.setOnClickListener {
            sel.customSizes.clear()
            renderChoice()
        }
        sizeBox.addView(reset)
    }

    private fun trim(value: Double): String =
        if (value == Math.floor(value)) value.toInt().toString() else value.toString()

    /** Reads the size fields; a value that differs from the level becomes an override. Throws on a bad value. */
    private fun readSizes() {
        val presets = presets ?: return
        for ((key, fields) in sizeInputs) {
            val values = DoubleArray(3) { fields[it].text.toString().toDoubleOrNull() ?: Double.NaN }
            if (!StackPresets.validSizes(values)) {
                fields.last().error = I18n.tr("Use valid MB values: minimum ≤ preferred ≤ maximum, maximum > 0.")
                fields.last().requestFocus()
                throw IllegalArgumentException("Use valid MB values: minimum ≤ preferred ≤ maximum, maximum > 0.")
            }
            val (service, resolution) = key.split("/")
            val level = presets.sizeForLevel(service, resolution, sel.level)
            if (level != null && values.contentEquals(level)) sel.customSizes.remove(key)
            else sel.customSizes[key] = values
        }
    }

    // ---- apply

    private fun apply() {
        if (busy) return
        val presets = presets ?: return
        if (!targets.getValue("radarr").isChecked && !targets.getValue("sonarr").isChecked) {
            result.text = I18n.tr("Choose at least one service.")
            return
        }
        try {
            readSizes()
        } catch (invalid: IllegalArgumentException) {
            result.text = I18n.tr(invalid.message ?: "Invalid size limits")
            return
        }
        busy = true
        result.text = I18n.tr("Applying…")
        val lines = ArrayList<String>()
        Thread({
            val ok = try {
                DownloadQuality.apply(activity.applicationContext, presets, sel) { line ->
                    lines.add(line)
                    activity.runOnUiThread { result.text = lines.joinToString("\n") }
                }
            } catch (error: Throwable) {
                lines.add("✖ " + error.message)
                false
            }
            activity.runOnUiThread {
                busy = false
                result.text = (lines + (if (ok) "✓ " + I18n.tr("Done")
                else "✖ " + I18n.tr("Some changes may already be applied. Review the results above, start any unavailable service, and retry."))).joinToString("\n")
                if (ok) reload()
            }
        }, "download-quality").start()
    }
}
