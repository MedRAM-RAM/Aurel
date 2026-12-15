package com.medram.aurelserver

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.services.StackPresets

/**
 * The indexer list of Settings > Indexers: the ready-made Prowlarr sites, filtered by category and selectable in
 * bulk. The caller reads [selection] when the user applies. Quality has its own screen ([DownloadQualityView]).
 */
class IndexersView(private val ctx: Context, private val presets: StackPresets) {
    private val sel = StackPresets.Selection()
    private val root: LinearLayout = UiKit.column(ctx)
    private lateinit var summary: TextView
    private val rows = LinkedHashMap<String, Row>()
    private val filterChips = ArrayList<TextView>()
    private var filter = "all"

    private class Row(val indexer: StackPresets.Indexer, val view: View, val box: CheckBox)

    init {
        build()
    }

    fun view(): View = root

    fun selection(): StackPresets.Selection = StackPresets.Selection().also { it.restore(sel.encode()) }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    private fun build() {
        for (i in presets.indexers) if (i.recommended) sel.indexerIds.add(i.id)
        StackPresets.lastSelection(ctx, true)?.let { saved ->
            try { sel.restore(saved) } catch (_: Exception) { /* retain the recommended ones if unreadable */ }
        }
        sel.profileIds.clear()
        sel.filterKeys.clear()
        sel.ownProfile = false

        summary = UiKit.text(ctx, "", 13f, AppTheme.onAccentContainer(), UiKit.MEDIUM)
        summary.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        summary.background = UiKit.shape(ctx, AppTheme.accentContainer(), 0, UiKit.R_INNER)
        root.addView(summary)

        val note = UiKit.caption(ctx, I18n.tr("Each one is tested when it is added; a site that fails is skipped. Cloudflare-protected sites use the built-in solver."))
        note.setPadding(0, dp(8f), 0, dp(8f))
        root.addView(note)

        root.addView(filters())
        for (i in presets.indexers) root.addView(row(i))
        updateSummary()
    }

    private fun filters(): View {
        val box = UiKit.column(ctx)
        val chips = UiKit.row(ctx)
        val groups = listOf("all" to "All", "general" to "General", "movies" to "Movies", "tv" to "TV shows", "anime" to "Anime")
        for ((key, name) in groups) {
            if (key != "all" && presets.indexers.none { it.group == key }) continue
            val chip = UiKit.chip(ctx, I18n.tr(name), key == filter)
            chip.tag = key
            chip.setOnClickListener {
                filter = key
                for (c in filterChips) UiKit.styleChip(ctx, c, filter == c.tag)
                for (r in rows.values) r.view.visibility = if (filter == "all" || filter == r.indexer.group) View.VISIBLE else View.GONE
            }
            filterChips.add(chip)
            chips.addView(chip, UiKit.chipLp(ctx))
        }
        box.addView(UiKit.chipScroller(ctx, chips))

        val actions = UiKit.row(ctx)
        actions.gravity = Gravity.END
        actions.setPadding(0, dp(6f), 0, dp(2f))
        actions.addView(textAction("Select all") { setVisible(true) })
        actions.addView(textAction("None") { setVisible(false) })
        box.addView(actions)
        return box
    }

    private fun textAction(label: String, run: () -> Unit): TextView {
        val t = UiKit.text(ctx, I18n.tr(label), 12.5f, AppTheme.accent(), UiKit.BOLD)
        t.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        t.background = UiKit.rowRipple(ctx)
        t.isClickable = true
        t.minHeight = dp(48f)
        t.gravity = Gravity.CENTER
        t.setOnClickListener { run() }
        return t
    }

    private fun setVisible(on: Boolean) {
        for (r in rows.values) if (r.view.visibility == View.VISIBLE) r.box.isChecked = on
    }

    private fun row(indexer: StackPresets.Indexer): View {
        val line = UiKit.row(ctx)
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(dp(4f), dp(6f), dp(8f), dp(6f))
        line.background = UiKit.rowRipple(ctx)

        val box = UiStyle.newCheckBox(ctx)
        box.isChecked = sel.indexerIds.contains(indexer.id)
        box.setOnCheckedChangeListener { _, checked ->
            if (checked) sel.indexerIds.add(indexer.id) else sel.indexerIds.remove(indexer.id)
            updateSummary()
        }
        line.addView(box)

        val text = UiKit.column(ctx)
        val top = UiKit.row(ctx)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(UiKit.text(ctx, indexer.label, 14f, AppTheme.text(), UiKit.MEDIUM))
        val group = UiKit.text(ctx, I18n.tr(groupLabel(indexer.group)), 10.5f, AppTheme.textMuted(), UiKit.BOLD)
        group.setPadding(dp(7f), dp(1f), dp(7f), dp(1f))
        group.background = UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_PILL)
        top.addView(group, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(8f) })
        if (indexer.cloudflare) {
            val cf = UiKit.text(ctx, "Cloudflare ✓", 10.5f, AppTheme.success(), UiKit.BOLD)
            cf.setPadding(dp(7f), dp(1f), dp(7f), dp(1f))
            cf.background = UiKit.shape(ctx, AppTheme.withAlpha(AppTheme.success(), 0x22), 0, UiKit.R_PILL)
            top.addView(cf, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = dp(6f) })
        }
        text.addView(top)
        if (indexer.note.isNotEmpty()) text.addView(UiKit.caption(ctx, I18n.tr(indexer.note)))
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = dp(6f) })

        line.isClickable = true
        line.setOnClickListener { box.isChecked = !box.isChecked }

        rows[indexer.id] = Row(indexer, line, box)
        return line
    }

    private fun groupLabel(group: String): String = when (group) {
        "movies" -> "Movies"
        "tv" -> "TV shows"
        "anime" -> "Anime"
        else -> "General"
    }

    private fun updateSummary() {
        summary.text = I18n.tr("Indexers") + " · " + sel.indexerIds.size
    }
}
