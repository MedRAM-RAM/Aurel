package com.jellyarr.app;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import com.jellyarr.app.services.StackPresets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Content of the "Setup presets" dialog. Quality profiles are selectable cards that show what each one downloads
 * (qualities and size per movie / episode); indexers can be filtered by category and selected in bulk; a summary at
 * the top follows every change. The caller reads the result from {@link #selection()} when the user taps APPLY.
 */
public final class StackPresetsView {
    private final Context ctx;
    private final StackPresets presets;
    private final StackPresets.Selection sel = new StackPresets.Selection();
    private final LinearLayout root;

    private TextView summary;
    private final List<Runnable> profileRefreshers = new ArrayList<>();
    private final Map<String, IndexerRow> indexerRows = new LinkedHashMap<>();
    private final List<TextView> filterChips = new ArrayList<>();
    private String filter = "all";

    private static final class IndexerRow {
        StackPresets.Indexer ix;
        View row;
        CheckBox cb;
    }

    public StackPresetsView(Context ctx, StackPresets presets) {
        this.ctx = ctx;
        this.presets = presets;
        this.root = UiKit.column(ctx);
        build();
    }

    public View view() { return root; }

    public StackPresets.Selection selection() { return sel; }

    private int dp(float v) { return UiKit.dp(ctx, v); }

    // ------------------------------------------------------------------ layout

    private void build() {
        for (StackPresets.Profile p : presets.profiles) if ("balanced".equals(p.id)) sel.profileIds.add(p.id);
        for (StackPresets.Indexer i : presets.indexers) if (i.recommended) sel.indexerIds.add(i.id);
        for (StackPresets.Format f : presets.formats) if (f.defaultOn) sel.filterKeys.add(f.key);

        summary = UiKit.text(ctx, "", 13f, AppTheme.onAccentContainer(), UiKit.MEDIUM);
        summary.setPadding(dp(14), dp(10), dp(14), dp(10));
        summary.setBackground(UiKit.shape(ctx, AppTheme.accentContainer(), 0, UiKit.R_INNER));
        root.addView(summary);

        TextView intro = UiKit.caption(ctx, "Nothing you created yourself is changed. Applying again only updates what Jellyarr created.");
        intro.setPadding(dp(2), dp(8), dp(2), 0);
        root.addView(intro);

        section("QUALITY PROFILES", "Tap a card to choose. You can pick more than one.");
        for (StackPresets.Profile p : presets.profiles) root.addView(profileCard(p));

        section("SIZE PER DOWNLOAD", null);
        root.addView(sizeTable());

        section("INDEXERS", "Each one is tested when it is added; a site that fails is skipped. Cloudflare-protected sites use the built-in solver.");
        root.addView(indexerFilters());
        for (StackPresets.Indexer i : presets.indexers) root.addView(indexerRow(i));

        section("OPTIONS", null);
        optionRow("Apply to Radarr", "Movies", sel.radarr, on -> sel.radarr = on);
        optionRow("Apply to Sonarr", "TV shows", sel.sonarr, on -> sel.sonarr = on);
        optionRow("Set download size limits", "The sizes in the table above, for every quality of that resolution.",
                sel.sizeLimits, on -> sel.sizeLimits = on);

        section("SMART FILTERS", "Rules applied to every chosen profile. Block = never downloaded; +N = preferred when several releases match.");
        for (StackPresets.Format f : presets.formats) filterRow(f);

        updateSummary();
    }

    private void section(String title, String note) {
        TextView t = UiKit.overline(ctx, title);
        t.setPadding(0, dp(20), 0, dp(2));
        root.addView(t);
        if (note != null) {
            TextView n = UiKit.caption(ctx, note);
            n.setPadding(0, 0, 0, dp(8));
            root.addView(n);
        }
    }

    // ---- profiles

    private View profileCard(final StackPresets.Profile p) {
        final LinearLayout card = UiKit.column(ctx);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);

        LinearLayout head = UiKit.row(ctx);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = UiKit.text(ctx, presets.fullName(p.name), 15f, AppTheme.text(), UiKit.BOLD);
        head.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView mark = UiKit.text(ctx, "", 16f, AppTheme.accent(), UiKit.BOLD);
        head.addView(mark);
        card.addView(head);

        if (!p.summary.isEmpty()) {
            TextView s = UiKit.caption(ctx, p.summary);
            s.setPadding(0, dp(2), 0, dp(6));
            card.addView(s);
        }

        // Which resolutions this profile downloads, with the size range for a movie and an episode.
        Set<String> res = new LinkedHashSet<>();
        for (String q : p.qualities) {
            String r = StackPresets.resolutionOf(q);
            if (!r.isEmpty()) res.add(r);
        }
        for (String r : res) {
            LinearLayout line = UiKit.row(ctx);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(3), 0, dp(3));
            TextView tag = UiKit.text(ctx, label(r), 11.5f, AppTheme.text(), UiKit.BOLD);
            tag.setPadding(dp(8), dp(2), dp(8), dp(2));
            tag.setBackground(UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_PILL));
            line.addView(tag);
            TextView v = UiKit.text(ctx, sizeLine(r), 12f, AppTheme.textSecondary(), null);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, -2, 1f);
            vlp.setMarginStart(dp(8));
            line.addView(v, vlp);
            card.addView(line);
        }

        Runnable refresh = () -> {
            boolean on = sel.profileIds.contains(p.id);
            card.setBackground(UiKit.shape(ctx, on ? AppTheme.withAlpha(AppTheme.accent(), 0x1A) : AppTheme.card(),
                    on ? AppTheme.accent() : AppTheme.outline(), UiKit.R_INNER));
            mark.setText(on ? "✓" : "");
        };
        profileRefreshers.add(refresh);
        refresh.run();

        card.setClickable(true);
        card.setOnClickListener(v -> {
            if (sel.profileIds.contains(p.id)) sel.profileIds.remove(p.id); else sel.profileIds.add(p.id);
            refresh.run();
            pulse(card);
            updateSummary();
        });
        return card;
    }

    private static String label(String res) {
        if ("2160p".equals(res)) return "4K";
        if ("1080p".equals(res)) return "FHD 1080p";
        return "HD 720p";
    }

    private String sizeLine(String res) {
        double[] m = presets.sizeFor("radarr", res);
        double[] e = presets.sizeFor("sonarr", res);
        StringBuilder sb = new StringBuilder();
        if (m != null) sb.append("🎬 ").append(range(m));
        if (e != null) sb.append(sb.length() > 0 ? "   " : "").append("📺 ").append(range(e));
        return sb.toString();
    }

    private static String range(double[] s) {
        return StackPresets.human(s[0]) + " – " + StackPresets.human(s[2]) + " (≈" + StackPresets.human(s[1]) + ")";
    }

    /** Resolution × (movie, episode) table: min – max and the preferred size. */
    private View sizeTable() {
        LinearLayout t = UiKit.column(ctx);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        t.setBackground(UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_INNER));
        t.addView(tableRow("", "Movie", "Episode", true));
        for (String r : StackPresets.RESOLUTIONS) {
            double[] m = presets.sizeFor("radarr", r);
            double[] e = presets.sizeFor("sonarr", r);
            if (m == null && e == null) continue;
            t.addView(tableRow(label(r), m == null ? "—" : range(m), e == null ? "—" : range(e), false));
        }
        return t;
    }

    private View tableRow(String a, String b, String c, boolean head) {
        LinearLayout row = UiKit.row(ctx);
        row.setPadding(0, dp(4), 0, dp(4));
        int color = head ? AppTheme.textMuted() : AppTheme.text();
        float sp = head ? 11f : 12f;
        row.addView(UiKit.text(ctx, a, sp, color, UiKit.BOLD), new LinearLayout.LayoutParams(0, -2, 0.8f));
        row.addView(UiKit.text(ctx, b, sp, head ? color : AppTheme.textSecondary(), head ? UiKit.BOLD : null), new LinearLayout.LayoutParams(0, -2, 1.6f));
        row.addView(UiKit.text(ctx, c, sp, head ? color : AppTheme.textSecondary(), head ? UiKit.BOLD : null), new LinearLayout.LayoutParams(0, -2, 1.6f));
        return row;
    }

    // ---- indexers

    private View indexerFilters() {
        LinearLayout box = UiKit.column(ctx);
        LinearLayout chips = UiKit.row(ctx);
        String[][] groups = {{"all", "All"}, {"general", "General"}, {"movies", "Movies"}, {"tv", "TV shows"}, {"anime", "Anime"}};
        for (final String[] g : groups) {
            boolean has = "all".equals(g[0]);
            for (StackPresets.Indexer i : presets.indexers) if (g[0].equals(i.group)) has = true;
            if (!has) continue;
            final TextView chip = UiKit.chip(ctx, g[1], g[0].equals(filter));
            chip.setTag(g[0]);
            chip.setOnClickListener(v -> {
                filter = g[0];
                for (TextView c : filterChips) UiKit.styleChip(ctx, c, filter.equals(c.getTag()));
                applyFilter();
            });
            filterChips.add(chip);
            chips.addView(chip, UiKit.chipLp(ctx));
        }
        box.addView(UiKit.chipScroller(ctx, chips));

        LinearLayout actions = UiKit.row(ctx);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, dp(6), 0, dp(2));
        actions.addView(textAction("Select all", () -> setVisibleIndexers(true)));
        actions.addView(textAction("None", () -> setVisibleIndexers(false)));
        box.addView(actions);
        return box;
    }

    private TextView textAction(String label, final Runnable r) {
        TextView t = UiKit.text(ctx, label, 12.5f, AppTheme.accent(), UiKit.BOLD);
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setBackground(UiKit.rowRipple(ctx));
        t.setClickable(true);
        t.setOnClickListener(v -> r.run());
        return t;
    }

    private void setVisibleIndexers(boolean on) {
        for (IndexerRow r : indexerRows.values()) {
            if (r.row.getVisibility() == View.VISIBLE) r.cb.setChecked(on);
        }
    }

    private void applyFilter() {
        for (IndexerRow r : indexerRows.values()) {
            r.row.setVisibility("all".equals(filter) || filter.equals(r.ix.group) ? View.VISIBLE : View.GONE);
        }
    }

    private View indexerRow(final StackPresets.Indexer ix) {
        final LinearLayout line = UiKit.row(ctx);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(4), dp(6), dp(8), dp(6));
        line.setBackground(UiKit.rowRipple(ctx));

        final CheckBox cb = UiStyle.newCheckBox(ctx);
        cb.setChecked(sel.indexerIds.contains(ix.id));
        cb.setOnCheckedChangeListener((b, c) -> {
            if (c) sel.indexerIds.add(ix.id); else sel.indexerIds.remove(ix.id);
            updateSummary();
        });
        line.addView(cb);

        LinearLayout text = UiKit.column(ctx);
        LinearLayout top = UiKit.row(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(ctx, ix.label, 14f, AppTheme.text(), UiKit.MEDIUM));
        TextView group = UiKit.text(ctx, groupLabel(ix.group), 10.5f, AppTheme.textMuted(), UiKit.BOLD);
        group.setPadding(dp(7), dp(1), dp(7), dp(1));
        group.setBackground(UiKit.shape(ctx, AppTheme.inner(), AppTheme.outline(), UiKit.R_PILL));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
        glp.setMarginStart(dp(8));
        top.addView(group, glp);
        if (ix.cloudflare) {
            TextView cf = UiKit.text(ctx, "Cloudflare ✓", 10.5f, AppTheme.success(), UiKit.BOLD);
            cf.setPadding(dp(7), dp(1), dp(7), dp(1));
            cf.setBackground(UiKit.shape(ctx, AppTheme.withAlpha(AppTheme.success(), 0x22), 0, UiKit.R_PILL));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.setMarginStart(dp(6));
            top.addView(cf, clp);
        }
        text.addView(top);
        if (ix.note != null && !ix.note.isEmpty()) text.addView(UiKit.caption(ctx, ix.note));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginStart(dp(6));
        line.addView(text, lp);

        line.setClickable(true);
        line.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));

        IndexerRow r = new IndexerRow();
        r.ix = ix;
        r.row = line;
        r.cb = cb;
        indexerRows.put(ix.id, r);
        return line;
    }

    private static String groupLabel(String g) {
        if ("movies".equals(g)) return "Movies";
        if ("tv".equals(g)) return "TV shows";
        if ("anime".equals(g)) return "Anime";
        return "General";
    }

    // ---- options

    private interface Toggle { void on(boolean checked); }

    private void optionRow(String title, String note, boolean checked, final Toggle t) {
        LinearLayout line = UiKit.row(ctx);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(6), 0, dp(6));
        LinearLayout text = UiKit.column(ctx);
        text.addView(UiKit.text(ctx, title, 14f, AppTheme.text(), UiKit.MEDIUM));
        if (note != null && !note.isEmpty()) text.addView(UiKit.caption(ctx, note));
        line.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        final Switch sw = UiStyle.newSwitch(ctx);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, c) -> {
            t.on(c);
            updateSummary();
        });
        line.addView(sw);
        line.setClickable(true);
        line.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        root.addView(line);
    }

    // ---- smart filters

    private void filterRow(final StackPresets.Format f) {
        LinearLayout line = UiKit.row(ctx);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(6), 0, dp(6));
        LinearLayout text = UiKit.column(ctx);
        LinearLayout top = UiKit.row(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.text(ctx, f.name, 14f, AppTheme.text(), UiKit.MEDIUM));
        boolean block = f.score <= -1000;
        int color = block ? AppTheme.danger() : AppTheme.success();
        TextView badge = UiKit.text(ctx, block ? I18n.tr("Block") : "+" + f.score, 10.5f, color, UiKit.BOLD);
        badge.setPadding(dp(7), dp(1), dp(7), dp(1));
        badge.setBackground(UiKit.shape(ctx, AppTheme.withAlpha(color, 0x22), 0, UiKit.R_PILL));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.setMarginStart(dp(8));
        top.addView(badge, blp);
        text.addView(top);
        if (f.description != null && !f.description.isEmpty()) text.addView(UiKit.caption(ctx, f.description));
        line.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        final Switch sw = UiStyle.newSwitch(ctx);
        sw.setChecked(sel.filterKeys.contains(f.key));
        sw.setOnCheckedChangeListener((b, c) -> {
            if (c) sel.filterKeys.add(f.key); else sel.filterKeys.remove(f.key);
            updateSummary();
        });
        line.addView(sw);
        line.setClickable(true);
        line.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        root.addView(line);
    }

    // ---- summary

    private void updateSummary() {
        int profiles = sel.profileIds.size();
        int idx = sel.indexerIds.size();
        String apps = sel.radarr && sel.sonarr ? "Radarr + Sonarr" : sel.radarr ? "Radarr" : sel.sonarr ? "Sonarr" : "—";
        String text;
        if (profiles == 0 && idx == 0) {
            text = I18n.tr("Nothing selected yet");
        } else {
            text = I18n.tr("Selected") + ": " + profiles + " " + I18n.tr(profiles == 1 ? "profile" : "profiles")
                    + "  ·  " + idx + " " + I18n.tr(idx == 1 ? "indexer" : "indexers")
                    + "  ·  " + sel.filterKeys.size() + " " + I18n.tr("filters")
                    + "  ·  " + apps;
        }
        summary.setText(text);
    }

    private static void pulse(View v) {
        v.animate().cancel();
        v.setScaleX(0.98f);
        v.setScaleY(0.98f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
    }
}
