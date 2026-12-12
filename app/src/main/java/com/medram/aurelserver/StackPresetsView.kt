package com.medram.aurelserver

import android.content.Context
import android.view.Gravity
import android.view.View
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
class StackPresetsView(private val ctx: Context, private val presets: StackPresets) {
    private val sel = StackPresets.Selection()
    private val root: LinearLayout = UiKit.column(ctx)

    private lateinit var summary: TextView
    private val profileRefreshers = ArrayList<() -> Unit>()
    private val indexerRows = LinkedHashMap<String, IndexerRow>()
    private val filterChips = ArrayList<TextView>()
    private var filter = "all"

    private class IndexerRow(val ix: StackPresets.Indexer, val row: View, val cb: CheckBox)

    init {
        build()
    }

    fun view(): View = root

    fun selection(): StackPresets.Selection = sel

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    // ------------------------------------------------------------------ layout

    private fun build() {
        for (p in presets.profiles) if ("balanced" == p.id) sel.profileIds.add(p.id)
        for (i in presets.indexers) if (i.recommended) sel.indexerIds.add(i.id)
        for (f in presets.formats) if (f.defaultOn) sel.filterKeys.add(f.key)

        summary = UiKit.text(ctx, "", 13f, AppTheme.onAccentContainer(), UiKit.MEDIUM)
        summary.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        summary.background = UiKit.shape(ctx, AppTheme.accentContainer(), 0, UiKit.R_INNER)
        root.addView(summary)

        val intro = UiKit.caption(ctx, "Nothing you created yourself is changed. Applying again only updates what Aurel Server created.")
        intro.setPadding(dp(2f), dp(8f), dp(2f), 0)
        root.addView(intro)

        section("QUALITY PROFILES", "Tap a card to choose. You can pick more than one.")
        for (p in presets.profiles) root.addView(profileCard(p))

        section("SIZE PER DOWNLOAD", null)
        root.addView(sizeTable())

        section("INDEXERS", "Each one is tested when it is added; a site that fails is skipped. Cloudflare-protected sites use the built-in solver.")
        root.addView(indexerFilters())
        for (i in presets.indexers) root.addView(indexerRow(i))

        section("OPTIONS", null)
        optionRow("Apply to Radarr", "Movies", sel.radarr) { sel.radarr = it }
        optionRow("Apply to Sonarr", "TV shows", sel.sonarr) { sel.sonarr = it }
        optionRow("Set download size limits", "The sizes in the table above, for every quality of that resolution.", sel.sizeLimits) { sel.sizeLimits = it }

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

    private fun profileCard(p: StackPresets.Profile): View {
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

        // Which resolutions this profile downloads, with the size range for a movie and an episode.
        val res = LinkedHashSet<String>()
        for (q in p.qualities) {
            val r = StackPresets.resolutionOf(q)
            if (r.isNotEmpty()) res.add(r)
        }
        for (r in res) {
            val line = UiKit.row(ctx)
            line.gravity = Gravity.CENTER_VERTICAL
            line.setPadding(0, dp(3f), 0, dp(3f))
            val tag = UiKit.text(ctx, label(r), 11.5f, AppTheme.text(), UiKit.BOLD)
            tag.setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            tag.background = UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_PILL)
            line.addView(tag)
            val v = UiKit.text(ctx, sizeLine(r), 12f, AppTheme.textSecondary(), null)
            line.addView(v, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = dp(8f) })
            card.addView(line)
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
        val profiles = sel.profileIds.size
        val idx = sel.indexerIds.size
        val apps = if (sel.radarr && sel.sonarr) "Radarr + Sonarr" else if (sel.radarr) "Radarr" else if (sel.sonarr) "Sonarr" else "—"
        summary.text = if (profiles == 0 && idx == 0) {
            I18n.tr("Nothing selected yet")
        } else {
            I18n.tr("Selected") + ": " + profiles + " " + I18n.tr(if (profiles == 1) "profile" else "profiles") +
                "  ·  " + idx + " " + I18n.tr(if (idx == 1) "indexer" else "indexers") +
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
