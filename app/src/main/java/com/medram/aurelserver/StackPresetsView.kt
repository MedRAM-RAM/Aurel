package com.medram.aurelserver

import android.content.Context
import android.view.Gravity
import android.view.View
import android.text.InputType
import android.widget.EditText
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.medram.aurelserver.services.StackPresets

/**
 * Content of the "Setup presets" dialog. Quality profiles are selectable cards that show what each one downloads
 * (qualities and size per movie / episode); indexers can be filtered by category and selected in bulk; a summary at
 * the top follows every change. The caller reads the result from [selection] when the user taps APPLY.
 */
class StackPresetsView(private val ctx: Context, private val presets: StackPresets, val indexersOnly: Boolean = false) {
    private val sel = StackPresets.Selection()
    private val root: LinearLayout = UiKit.column(ctx)

    private lateinit var summary: TextView
    private val profileRefreshers = ArrayList<() -> Unit>()
    private val indexerRows = LinkedHashMap<String, IndexerRow>()
    private val filterChips = ArrayList<TextView>()
    private var filter = "all"

    private class IndexerRow(val ix: StackPresets.Indexer, val row: View, val cb: CheckBox)

    private val sizeInputs = LinkedHashMap<String, List<EditText>>()

    init {
        build()
    }

    fun view(): View = root


    fun selection(): StackPresets.Selection {
        val result = StackPresets.Selection().also { it.restore(sel.encode()) }
        if (result.profileIds.isNotEmpty() && !result.radarr && !result.sonarr) {
            throw IllegalArgumentException("Select Radarr or Sonarr for quality profiles.")
        }
        if (result.profileIds.contains("custom") && result.customResolutions.isEmpty())
            throw IllegalArgumentException("Choose at least one resolution.")
        if (result.sizeLimits && result.profileIds.contains("custom")) {
            for ((key, fields) in sizeInputs) {
                val values = fields.map { it.text.toString().toDoubleOrNull() ?: Double.NaN }.toDoubleArray()
                if (!StackPresets.validSizes(values)) {
                    fields.last().error = I18n.tr("Use valid MB values: minimum ≤ preferred ≤ maximum, maximum > 0.")
                    fields.last().requestFocus()
                    throw IllegalArgumentException("Use valid MB values: minimum ≤ preferred ≤ maximum, maximum > 0.")
                }
                result.customSizes[key] = values
            }
        }
        return result
    }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    // ------------------------------------------------------------------ layout

    private fun build() {
        for (i in presets.indexers) if (i.recommended) sel.indexerIds.add(i.id)
        for (f in presets.formats) if (f.defaultOn) sel.filterKeys.add(f.key)

        val saved = StackPresets.lastSelection(ctx, indexersOnly)
        if (saved != null) try { sel.restore(saved) } catch (_: Exception) { /* retain defaults if unreadable */ }

        summary = UiKit.text(ctx, "", 13f, AppTheme.onAccentContainer(), UiKit.MEDIUM)
        summary.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        summary.background = UiKit.shape(ctx, AppTheme.accentContainer(), 0, UiKit.R_INNER)
        root.addView(summary)

        if (indexersOnly) {
            sel.profileIds.clear()
            sel.filterKeys.clear()
            section("INDEXERS", "Each one is tested when it is added; a site that fails is skipped. Cloudflare-protected sites use the built-in solver.")
            root.addView(indexerFilters())
            for (i in presets.indexers) root.addView(indexerRow(i))
            updateSummary()
            return
        }
        sel.indexerIds.clear()
        val intro = UiKit.caption(ctx, "Size limits affect ALL quality profiles in the selected services, including your own. Creating a profile does not assign it to existing movies or series.")
        intro.setPadding(dp(2f), dp(8f), dp(2f), 0)
        root.addView(intro)

        section("QUALITY PROFILES", "Tap a card to choose. You can pick more than one.")
        for (p in presets.profiles) root.addView(profileCard(p))

        val custom = StackPresets.Profile().apply { id = "custom"; name = "Custom"; summary = "Choose resolutions and adjust download sizes." }
        val details = UiKit.column(ctx)
        val customCard = profileCard(custom) { details.visibility = if (sel.profileIds.contains("custom")) View.VISIBLE else View.GONE }
        root.addView(customCard)
        details.setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        details.background = UiKit.shape(ctx, AppTheme.card(), AppTheme.outline(), UiKit.R_INNER)
        details.addView(UiKit.caption(ctx, "Choose resolutions for the custom profile."))
        for (res in StackPresets.RESOLUTIONS) {
            val checkbox = CheckBox(ctx).apply {
                text = label(res); setTextColor(AppTheme.text()); minHeight = dp(48f)
                isChecked = sel.customResolutions.contains(res)
                setOnCheckedChangeListener { _, checked -> if (checked) sel.customResolutions.add(res) else sel.customResolutions.remove(res) }
            }
            details.addView(checkbox)
        }
        details.addView(UiKit.caption(ctx, "Estimated sizes, not fixed file caps. Longer videos allow larger files. Values below are in MB."))
        details.addView(UiKit.caption(ctx, if (saved != null) "Last successful selection — live service settings may differ." else "Suggested settings — not yet applied."))
        details.addView(sizeEditor())
        details.visibility = if (sel.profileIds.contains("custom")) View.VISIBLE else View.GONE
        root.addView(details)

        section("OPTIONS", null)
        optionRow("Apply to Radarr", "Movies", sel.radarr) { sel.radarr = it }
        optionRow("Apply to Sonarr", "TV shows", sel.sonarr) { sel.sonarr = it }
        optionRow("Set download size limits", "The sizes in the table above, for every quality of that resolution.", sel.sizeLimits) { sel.sizeLimits = it }

        optionRow("Allow quality upgrades", "Download a better version later, up to the profile cutoff. This uses extra data and storage.", sel.upgrades) { sel.upgrades = it }

        section("SMART FILTERS", "Rules applied to every chosen profile. Block = never downloaded; +N = preferred when several releases match.")
        for (f in presets.formats) filterRow(f)

        updateSummary()
    }

    private fun section(title: String, note: String?) {
        val t = UiKit.overline(ctx, title)
        t.setPadding(0, dp(20f), 0, dp(2f))
        root.addView(t)
        if (note != null) {
            val n = UiKit.caption(ctx, note)
            n.setPadding(0, 0, 0, dp(8f))
            root.addView(n)
        }
    }

    // ---- profiles

    private fun profileCard(p: StackPresets.Profile, onChange: () -> Unit = {}): View {
        val card = UiKit.column(ctx)
        card.setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        card.layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8f) }

        val head = UiKit.row(ctx)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(UiKit.text(ctx, presets.fullName(p.name), 15f, AppTheme.text(), UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 1f))
        val mark = UiKit.text(ctx, "", 16f, AppTheme.accent(), UiKit.BOLD)
        head.addView(mark)
        card.addView(head)

        if (p.summary.isNotEmpty()) {
            val s = UiKit.caption(ctx, p.summary)
            s.setPadding(0, dp(2f), 0, dp(6f))
            card.addView(s)
        }

        val refresh = {
            val on = sel.profileIds.contains(p.id)
            card.background = UiKit.shape(
                ctx, if (on) AppTheme.withAlpha(AppTheme.accent(), 0x1A) else AppTheme.card(),
                if (on) AppTheme.accent() else AppTheme.outline(), UiKit.R_INNER,
            )
            mark.text = if (on) "✓" else ""
        }
        profileRefreshers.add(refresh)
        refresh()

        card.isClickable = true
        card.setOnClickListener {
            if (!sel.profileIds.remove(p.id)) sel.profileIds.add(p.id)
            refresh()
            onChange()
            pulse(card)
            updateSummary()
        }
        return card
    }

    private fun label(res: String): String = when (res) {
        "2160p" -> "4K"
        "1080p" -> "FHD 1080p"
        else -> "HD 720p"
    }

    private fun sizeLine(res: String): String {
        val m = presets.sizeFor("radarr", res)
        val e = presets.sizeFor("sonarr", res)
        val sb = StringBuilder()
        if (m != null) sb.append("🎬 ").append(range(m))
        if (e != null) sb.append(if (sb.isNotEmpty()) "   " else "").append("📺 ").append(range(e))
        return sb.toString()
    }

    private fun range(s: DoubleArray): String = StackPresets.human(s[0]) + " – " + StackPresets.human(s[2]) + " (≈" + StackPresets.human(s[1]) + ")"

    private fun sizeEditor(): View {
        val box = UiKit.column(ctx)
        for (app in listOf("radarr", "sonarr")) {
            val minutes = presets.runtime[app] ?: 60
            box.addView(UiKit.caption(ctx, I18n.tr(if (app == "radarr") "Movie" else "Episode") + " · $minutes " + I18n.tr("minutes")))
            for (res in StackPresets.RESOLUTIONS) {
                val defaults = presets.sizeFor(app, res) ?: continue
                val key = "$app/$res"
                val values = sel.customSizes[key] ?: defaults
                box.addView(UiKit.caption(ctx, label(res)))
                val row = UiKit.row(ctx)
                val fields = listOf("Minimum MB", "Preferred MB", "Maximum MB").mapIndexed { i, title ->
                    val column = UiKit.column(ctx)
                    column.addView(UiKit.caption(ctx, title))
                    val input = UiKit.input(ctx, I18n.tr(title)).apply {
                        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        setText(values[i].toString()); minHeight = dp(48f)
                        contentDescription = I18n.tr(if (app == "radarr") "Movie" else "Episode") + " " + label(res) + " " + I18n.tr(title)
                    }
                    column.addView(input)
                    row.addView(column, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4f) })
                    input
                }
                sizeInputs[key] = fields
                box.addView(row)
                row.setPadding(0, 0, 0, dp(12f))
            }
        }
        val reset = UiKit.text(ctx, I18n.tr("Restore default sizes"), 14f, AppTheme.accent(), UiKit.MEDIUM)
        reset.minHeight = dp(48f)
        reset.gravity = Gravity.CENTER
        reset.setOnClickListener {
            sizeInputs.forEach { (key, fields) ->
                val parts = key.split("/")
                presets.sizeFor(parts[0], parts[1])?.let { v -> fields.forEachIndexed { i, f -> f.setText(v[i].toString()); f.error = null } }
            }
        }
        box.addView(reset)
        return box
    }

    /** Resolution × (movie, episode) table: min – max and the preferred size. */
    private fun sizeTable(): View {
        val t = UiKit.column(ctx)
        t.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        t.background = UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_INNER)
        t.addView(tableRow("", "Movie", "Episode", true))
        for (r in StackPresets.RESOLUTIONS) {
            val m = presets.sizeFor("radarr", r)
            val e = presets.sizeFor("sonarr", r)
            if (m == null && e == null) continue
            t.addView(tableRow(label(r), if (m == null) "—" else range(m), if (e == null) "—" else range(e), false))
        }
        return t
    }

    private fun tableRow(a: String, b: String, c: String, head: Boolean): View {
        val row = UiKit.row(ctx)
        row.setPadding(0, dp(4f), 0, dp(4f))
        val color = if (head) AppTheme.textMuted() else AppTheme.text()
        val sp = if (head) 11f else 12f
        val cellColor = if (head) color else AppTheme.textSecondary()
        val cellFace = if (head) UiKit.BOLD else null
        row.addView(UiKit.text(ctx, a, sp, color, UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 0.8f))
        row.addView(UiKit.text(ctx, b, sp, cellColor, cellFace), LinearLayout.LayoutParams(0, -2, 1.6f))
        row.addView(UiKit.text(ctx, c, sp, cellColor, cellFace), LinearLayout.LayoutParams(0, -2, 1.6f))
        return row
    }

    // ---- indexers

    private fun indexerFilters(): View {
        val box = UiKit.column(ctx)
        val chips = UiKit.row(ctx)
        val groups = listOf("all" to "All", "general" to "General", "movies" to "Movies", "tv" to "TV shows", "anime" to "Anime")
        for ((key, name) in groups) {
            if (key != "all" && presets.indexers.none { it.group == key }) continue
            val chip = UiKit.chip(ctx, name, key == filter)
            chip.tag = key
            chip.setOnClickListener {
                filter = key
                for (c in filterChips) UiKit.styleChip(ctx, c, filter == c.tag)
                applyFilter()
            }
            filterChips.add(chip)
            chips.addView(chip, UiKit.chipLp(ctx))
        }
        box.addView(UiKit.chipScroller(ctx, chips))

        val actions = UiKit.row(ctx)
        actions.gravity = Gravity.END
        actions.setPadding(0, dp(6f), 0, dp(2f))
        actions.addView(textAction("Select all") { setVisibleIndexers(true) })
        actions.addView(textAction("None") { setVisibleIndexers(false) })
        box.addView(actions)
        return box
    }

    private fun textAction(label: String, r: () -> Unit): TextView {
        val t = UiKit.text(ctx, label, 12.5f, AppTheme.accent(), UiKit.BOLD)
        t.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        t.background = UiKit.rowRipple(ctx)
        t.isClickable = true
        t.setOnClickListener { r() }
        return t
    }

    private fun setVisibleIndexers(on: Boolean) {
        for (r in indexerRows.values) if (r.row.visibility == View.VISIBLE) r.cb.isChecked = on
    }

    private fun applyFilter() {
        for (r in indexerRows.values) r.row.visibility = if ("all" == filter || filter == r.ix.group) View.VISIBLE else View.GONE
    }

    private fun indexerRow(ix: StackPresets.Indexer): View {
        val line = UiKit.row(ctx)
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(dp(4f), dp(6f), dp(8f), dp(6f))
        line.background = UiKit.rowRipple(ctx)

        val cb = UiStyle.newCheckBox(ctx)
        cb.isChecked = sel.indexerIds.contains(ix.id)
        cb.setOnCheckedChangeListener { _, c ->
            if (c) sel.indexerIds.add(ix.id) else sel.indexerIds.remove(ix.id)
            updateSummary()
        }
        line.addView(cb)

        val text = UiKit.column(ctx)
        val top = UiKit.row(ctx)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(UiKit.text(ctx, ix.label, 14f, AppTheme.text(), UiKit.MEDIUM))
        val group = UiKit.text(ctx, groupLabel(ix.group), 10.5f, AppTheme.textMuted(), UiKit.BOLD)
        group.setPadding(dp(7f), dp(1f), dp(7f), dp(1f))
        group.background = UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_PILL)
        top.addView(group, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(8f) })
        if (ix.cloudflare) {
            val cf = UiKit.text(ctx, "Cloudflare ✓", 10.5f, AppTheme.success(), UiKit.BOLD)
            cf.setPadding(dp(7f), dp(1f), dp(7f), dp(1f))
            cf.background = UiKit.shape(ctx, AppTheme.withAlpha(AppTheme.success(), 0x22), 0, UiKit.R_PILL)
            top.addView(cf, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(6f) })
        }
        text.addView(top)
        if (ix.note.isNotEmpty()) text.addView(UiKit.caption(ctx, ix.note))
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = dp(6f) })

        line.isClickable = true
        line.setOnClickListener { cb.isChecked = !cb.isChecked }

        indexerRows[ix.id] = IndexerRow(ix, line, cb)
        return line
    }

    private fun groupLabel(g: String): String = when (g) {
        "movies" -> "Movies"
        "tv" -> "TV shows"
        "anime" -> "Anime"
        else -> "General"
    }

    // ---- options

    private fun optionRow(title: String, note: String?, checked: Boolean, toggle: (Boolean) -> Unit) {
        val line = UiKit.row(ctx)
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(0, dp(6f), 0, dp(6f))
        val text = UiKit.column(ctx)
        text.addView(UiKit.text(ctx, title, 14f, AppTheme.text(), UiKit.MEDIUM))
        if (!note.isNullOrEmpty()) text.addView(UiKit.caption(ctx, note))
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val sw: Switch = UiStyle.newSwitch(ctx)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, c ->
            toggle(c)
            updateSummary()
        }
        line.addView(sw)
        line.isClickable = true
        line.setOnClickListener { sw.isChecked = !sw.isChecked }
        root.addView(line)
    }

    // ---- smart filters

    private fun filterRow(f: StackPresets.Format) {
        val line = UiKit.row(ctx)
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(0, dp(6f), 0, dp(6f))
        val text = UiKit.column(ctx)
        val top = UiKit.row(ctx)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(UiKit.text(ctx, f.name, 14f, AppTheme.text(), UiKit.MEDIUM))
        val block = f.score <= -1000
        val color = if (block) AppTheme.danger() else AppTheme.success()
        val badge = UiKit.text(ctx, if (block) I18n.tr("Block") else "+" + f.score, 10.5f, color, UiKit.BOLD)
        badge.setPadding(dp(7f), dp(1f), dp(7f), dp(1f))
        badge.background = UiKit.shape(ctx, AppTheme.withAlpha(color, 0x22), 0, UiKit.R_PILL)
        top.addView(badge, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(8f) })
        text.addView(top)
        if (f.description.isNotEmpty()) text.addView(UiKit.caption(ctx, f.description))
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val sw: Switch = UiStyle.newSwitch(ctx)
        sw.isChecked = sel.filterKeys.contains(f.key)
        sw.setOnCheckedChangeListener { _, c ->
            if (c) sel.filterKeys.add(f.key) else sel.filterKeys.remove(f.key)
            updateSummary()
        }
        line.addView(sw)
        line.isClickable = true
        line.setOnClickListener { sw.isChecked = !sw.isChecked }
        root.addView(line)
    }

    // ---- summary

    private fun updateSummary() {
        if (indexersOnly) {
            summary.text = I18n.tr("Indexers") + " · " + sel.indexerIds.size
            return
        }
        val profiles = sel.profileIds.size
        val idx = sel.indexerIds.size
        val apps = if (sel.radarr && sel.sonarr) "Radarr + Sonarr" else if (sel.radarr) "Radarr" else if (sel.sonarr) "Sonarr" else "—"
        summary.text = if (profiles == 0 && idx == 0) {
            I18n.tr("Nothing selected yet")
        } else {
            I18n.tr("Selected") + ": " + profiles + " " + I18n.tr(if (profiles == 1) "profile" else "profiles") +
                "  ·  " + sel.filterKeys.size + " " + I18n.tr("filters") +
                "  ·  " + apps
        }
    }

    private fun pulse(v: View) {
        v.animate().cancel()
        v.scaleX = 0.98f
        v.scaleY = 0.98f
        v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
    }
}
