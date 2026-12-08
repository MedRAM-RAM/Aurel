package com.jellyarr.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.jellyarr.app.services.AutoImport;
import com.jellyarr.app.services.JellyfinLibraryClient;
import com.jellyarr.app.services.MediaNameParser;
import com.jellyarr.app.services.OrganizeExecutor;
import com.jellyarr.app.services.OrganizeJournal;
import com.jellyarr.app.services.OrganizePlanner;
import com.jellyarr.app.services.RadarrApi;
import com.jellyarr.app.services.SonarrApi;

import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-screen file organizer (Media tab > Organize). Lists every finished video file in the download folders (and an
 * optional extra source folder), shows what each one is, where it will go and whether something is already there,
 * and moves or copies the selection: through Radarr / Sonarr first (they stay aware of the file), or directly like
 * the old shell script. Every operation is journaled and can be undone from History.
 */
public final class OrganizeScreen {

    private static final String PREFS = "jellyarr_organize";
    private static final String K_ENGINE = "engine";          // managers | direct
    private static final String K_FALLBACK = "fallback";      // direct copy when Radarr / Sonarr fail
    private static final String K_CONFLICT = "conflict";      // SKIP | REPLACE | KEEP_BOTH
    private static final String K_SOURCE = "extra_source";
    private static final long MIN_VIDEO_BYTES = 20L * 1024 * 1024;
    private static final String VIDEO = "(?i).+\\.(mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|mpg|mpeg)$";

    private static final class Item {
        File file;
        long size;
        String parentName;
        File root;
        MediaNameParser.Parsed override;
        OrganizePlanner.Plan plan;
        boolean selected;
    }

    private final Activity act;
    private final SharedPreferences prefs;
    private final OrganizeJournal journal;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final List<Item> items = new ArrayList<>();
    private final Set<String> ignored = new HashSet<>();
    private Dialog dialog;
    private LinearLayout list;
    private TextView summary;
    private Button engineBtn;
    private Button conflictBtn;
    private Button moveBtn;
    private Button copyBtn;
    private String filter = "all";   // all | movies | tv
    private volatile boolean busy;

    public OrganizeScreen(Activity activity) {
        act = activity;
        prefs = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        journal = new OrganizeJournal(new File(act.getFilesDir(), "organize_journal.json"));
    }

    private int dp(float v) {
        return UiKit.dp(act, v);
    }

    private String tr(String s) {
        return I18n.tr(s);
    }

    // ------------------------------------------------------------------ screen

    public void show() {
        dialog = new Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = UiKit.column(act);
        root.setBackgroundColor(AppTheme.bg());
        root.setPadding(dp(14), dp(14), dp(14), dp(10));

        LinearLayout head = UiKit.row(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = UiKit.text(act, tr("Organize files"), 20f, AppTheme.text(), UiKit.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        Button history = UiKit.outline(act, tr("History"), v -> showHistory());
        history.setTextSize(12f);
        head.addView(history, new LinearLayout.LayoutParams(-2, dp(36)));
        Button close = UiKit.outline(act, tr("Close"), v -> dialog.dismiss());
        close.setTextSize(12f);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, dp(36));
        cl.setMarginStart(dp(6));
        head.addView(close, cl);
        root.addView(head);

        summary = UiKit.caption(act, "");
        summary.setPadding(0, dp(6), 0, dp(6));
        root.addView(summary);

        LinearLayout filters = UiKit.row(act);
        filters.addView(filterButton("All", "all"), new LinearLayout.LayoutParams(0, dp(36), 1.0f));
        filters.addView(filterButton("Movies", "movies"), new LinearLayout.LayoutParams(0, dp(36), 1.0f));
        filters.addView(filterButton("TV", "tv"), new LinearLayout.LayoutParams(0, dp(36), 1.0f));
        Button all = UiKit.outline(act, tr("Select all"), v -> selectAll());
        all.setTextSize(11.5f);
        filters.addView(all, new LinearLayout.LayoutParams(0, dp(36), 1.3f));
        Button refresh = UiKit.outline(act, tr("Refresh"), v -> load());
        refresh.setTextSize(11.5f);
        filters.addView(refresh, new LinearLayout.LayoutParams(0, dp(36), 1.1f));
        root.addView(filters);

        ScrollView scroll = new ScrollView(act);
        list = UiKit.column(act);
        scroll.addView(list);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, 0, 1.0f);
        sl.topMargin = dp(8);
        root.addView(scroll, sl);

        // options
        LinearLayout opts = UiKit.row(act);
        engineBtn = UiKit.outline(act, "", v -> cycleEngine());
        conflictBtn = UiKit.outline(act, "", v -> cycleConflict());
        engineBtn.setTextSize(11f);
        conflictBtn.setTextSize(11f);
        LinearLayout.LayoutParams o1 = new LinearLayout.LayoutParams(0, dp(40), 1.0f);
        o1.setMarginEnd(dp(6));
        opts.addView(engineBtn, o1);
        opts.addView(conflictBtn, new LinearLayout.LayoutParams(0, dp(40), 1.0f));
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-1, -2);
        ol.topMargin = dp(8);
        root.addView(opts, ol);
        Button source = UiKit.outline(act, tr("Extra source folder…"), v -> editSource());
        source.setTextSize(11f);
        LinearLayout.LayoutParams sbl = new LinearLayout.LayoutParams(-1, dp(36));
        sbl.topMargin = dp(6);
        root.addView(source, sbl);

        LinearLayout actions = UiKit.row(act);
        moveBtn = UiKit.primary(act, tr("Move"), v -> run(true));
        copyBtn = UiKit.tonal(act, tr("Copy"), v -> run(false));
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, dp(46), 1.0f);
        a1.setMarginEnd(dp(8));
        actions.addView(moveBtn, a1);
        actions.addView(copyBtn, new LinearLayout.LayoutParams(0, dp(46), 1.0f));
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = dp(8);
        root.addView(actions, al);

        dialog.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        dialog.getWindow().setLayout(-1, -1);
        dialog.show();
        refreshOptions();
        load();
    }

    private Button filterButton(String label, final String key) {
        Button b = UiKit.outline(act, tr(label), v -> {
            filter = key;
            render();
        });
        b.setTextSize(11.5f);
        return b;
    }

    // ------------------------------------------------------------------ options

    private String engine() {
        return prefs.getString(K_ENGINE, "managers");
    }

    private OrganizeExecutor.Conflict conflict() {
        try {
            return OrganizeExecutor.Conflict.valueOf(prefs.getString(K_CONFLICT, "SKIP"));
        } catch (Throwable t) {
            return OrganizeExecutor.Conflict.SKIP;
        }
    }

    private void refreshOptions() {
        String e = engine();
        engineBtn.setText(tr(e.equals("direct") ? "Engine: direct (like the old script)" : "Engine: Radarr / Sonarr first"));
        OrganizeExecutor.Conflict c = conflict();
        conflictBtn.setText(tr(c == OrganizeExecutor.Conflict.SKIP ? "If it exists: skip"
                : c == OrganizeExecutor.Conflict.REPLACE ? "If it exists: replace" : "If it exists: keep both"));
    }

    private void cycleEngine() {
        prefs.edit().putString(K_ENGINE, engine().equals("direct") ? "managers" : "direct").apply();
        refreshOptions();
    }

    private void cycleConflict() {
        OrganizeExecutor.Conflict c = conflict();
        OrganizeExecutor.Conflict n = c == OrganizeExecutor.Conflict.SKIP ? OrganizeExecutor.Conflict.REPLACE
                : c == OrganizeExecutor.Conflict.REPLACE ? OrganizeExecutor.Conflict.KEEP_BOTH : OrganizeExecutor.Conflict.SKIP;
        prefs.edit().putString(K_CONFLICT, n.name()).apply();
        refreshOptions();
    }

    private void editSource() {
        final EditText e = UiKit.input(act, "/storage/emulated/0/…");
        e.setText(prefs.getString(K_SOURCE, ""));
        LinearLayout box = UiKit.column(act);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(UiKit.caption(act, tr("A folder with finished downloads from anywhere else (leave empty for none).")));
        box.addView(e);
        new AlertDialog.Builder(act)
                .setTitle(tr("Extra source folder"))
                .setView(box)
                .setPositiveButton(tr("Save"), (d, w) -> {
                    prefs.edit().putString(K_SOURCE, e.getText().toString().trim()).apply();
                    load();
                })
                .setNegativeButton(tr("Cancel"), null)
                .show();
    }

    // ------------------------------------------------------------------ scanning

    private void load() {
        summary.setText(tr("Looking for files…"));
        try {
            bg.execute(() -> {
                final List<Item> found = scan();
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    items.clear();
                    items.addAll(found);
                    replan();
                    for (Item it : items) it.selected = it.plan != null && !it.plan.exists && !it.plan.needsReview();
                    render();
                });
            });
        } catch (RejectedExecutionException ignoredE) {
            // shutting down
        }
    }

    private List<Item> scan() {
        MediaStorageManager sm = MediaStorageManager.getInstance(act);
        List<File> roots = new ArrayList<>();
        roots.add(sm.getRadarrDownloadsDir());
        roots.add(sm.getSonarrDownloadsDir());
        roots.add(new File(sm.getDownloadsDir(), "torrents/radarr"));
        roots.add(new File(sm.getDownloadsDir(), "torrents/sonarr"));
        roots.add(sm.getTorrents());
        // Transmission's own download folder (whatever was set in its settings) and the old default: Downloads itself
        roots.add(sm.getTransmissionDownloadsDir());
        roots.add(sm.getDownloadsDir());
        String extra = prefs.getString(K_SOURCE, "");
        if (!extra.isEmpty()) roots.add(new File(extra));
        List<String> busyPaths = AutoImport.unfinishedPaths(act);
        Map<String, Long> imported = AutoImport.importedPaths(act);
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (File r : roots) collect(r, r, 0, busyPaths, imported, seen, out);
        java.util.Collections.sort(out, (a, b) -> a.file.getName().compareToIgnoreCase(b.file.getName()));
        return out;
    }

    private void collect(File root, File dir, int depth, List<String> busy, Map<String, Long> imported, Set<String> seen, List<Item> out) {
        File[] files = dir.listFiles();
        if (files == null || depth > 4) return;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                collect(root, f, depth + 1, busy, imported, seen, out);
                continue;
            }
            String path = f.getAbsolutePath();
            if (!f.getName().matches(VIDEO) || f.length() < MIN_VIDEO_BYTES) continue;
            if (f.getName().toLowerCase(Locale.ROOT).matches("(?:.*[^a-z])?sample(?:[^a-z].*)?")) continue;
            if (imported.containsKey(path) || ignored.contains(path) || !seen.add(path)) continue;
            boolean downloading = false;
            for (String b : busy) {
                if (path.equals(b) || path.startsWith(b + "/")) downloading = true;
            }
            if (downloading) continue;
            Item it = new Item();
            it.file = f;
            it.size = f.length();
            File parent = f.getParentFile();
            it.parentName = parent != null && !parent.equals(root) ? parent.getName() : null;
            it.root = root;
            out.add(it);
        }
    }

    /** Plans every item together (the season rule needs the whole batch). */
    private void replan() {
        MediaStorageManager sm = MediaStorageManager.getInstance(act);
        List<OrganizePlanner.Input> in = new ArrayList<>();
        for (Item it : items) in.add(new OrganizePlanner.Input(it.file, it.parentName, it.override, it.root));
        List<OrganizePlanner.Plan> plans = OrganizePlanner.plan(in, sm.getMoviesDir(), sm.getTvDir());
        for (int i = 0; i < items.size(); i++) items.get(i).plan = plans.get(i);
    }

    // ------------------------------------------------------------------ list

    private void selectAll() {
        boolean any = false;
        for (Item it : items) if (visible(it) && !it.selected) any = true;
        for (Item it : items) if (visible(it)) it.selected = any;
        render();
    }

    private boolean visible(Item it) {
        if (filter.equals("movies")) return !it.plan.episode;
        if (filter.equals("tv")) return it.plan.episode;
        return true;
    }

    private void render() {
        if (list == null) return;
        list.removeAllViews();
        int shown = 0;
        int selected = 0;
        long selectedBytes = 0;
        int conflicts = 0;
        for (Item it : items) {
            if (it.selected) {
                selected++;
                selectedBytes += it.size;
            }
            if (it.plan.exists) conflicts++;
            if (!visible(it)) continue;
            if (shown++ > 0) list.addView(UiKit.divider(act));
            list.addView(row(it));
        }
        if (shown == 0) {
            list.addView(UiKit.caption(act, tr(items.isEmpty()
                    ? "No finished video files found in the download folders."
                    : "Nothing in this filter.")));
        }
        String s = items.size() + " " + tr("files") + " · " + selected + " " + tr("selected")
                + (selected > 0 ? " (" + com.jellyarr.app.util.Fmt.bytes(selectedBytes) + ")" : "")
                + (conflicts > 0 ? " · " + conflicts + " " + tr("already there") : "");
        summary.setText(s);
        boolean can = selected > 0 && !busy;
        moveBtn.setEnabled(can);
        copyBtn.setEnabled(can);
    }

    private View row(final Item it) {
        LinearLayout row = UiKit.row(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        CheckBox cb = new CheckBox(act);
        cb.setChecked(it.selected);
        cb.setOnCheckedChangeListener((b, checked) -> {
            it.selected = checked;
            updateSummaryOnly();
        });
        row.addView(cb);

        LinearLayout col = UiKit.column(act);
        OrganizePlanner.Plan p = it.plan;
        String what = p.episode
                ? p.title + String.format(Locale.ROOT, "  S%02dE%02d", Math.max(p.season, 0), Math.max(p.episodeNum, 0))
                : p.title + (p.year > 0 ? " (" + p.year + ")" : "");
        col.addView(UiKit.text(act, what, 14f, AppTheme.text(), UiKit.BOLD));
        TextView file = UiKit.caption(act, it.file.getName());
        file.setTextDirection(View.TEXT_DIRECTION_LTR);
        col.addView(file);
        MediaStorageManager sm = MediaStorageManager.getInstance(act);
        File root = p.episode ? sm.getTvDir() : sm.getMoviesDir();
        TextView dest = UiKit.mono(act, "→ " + (p.episode ? "TV/" : "Movies/") + p.relativeTo(root));
        dest.setTextSize(10.5f);
        dest.setTextDirection(View.TEXT_DIRECTION_LTR);
        col.addView(dest);
        String state;
        int color;
        if (p.needsReview()) {
            state = tr(p.doubt) + " · " + tr("Check the match");
            color = AppTheme.warning();
        } else if (p.sameFile) {
            state = tr("The same file is already in the library");
            color = AppTheme.warning();
        } else if (p.exists) {
            state = tr("A file with that name is in the library");
            color = AppTheme.warning();
        } else {
            state = tr(p.episode ? "Episode" : "Movie") + " · " + com.jellyarr.app.util.Fmt.bytes(it.size) + " · " + tr("Ready")
                    + (p.sidecars.isEmpty() ? "" : " · " + p.sidecars.size() + " " + tr("subtitles"));
            color = AppTheme.accent();
        }
        TextView st = UiKit.caption(act, state);
        st.setTextColor(color);
        col.addView(st);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1.0f));
        col.setOnClickListener(v -> details(it));
        return row;
    }

    private void updateSummaryOnly() {
        int selected = 0;
        long bytes = 0;
        for (Item it : items) {
            if (it.selected) {
                selected++;
                bytes += it.size;
            }
        }
        summary.setText(items.size() + " " + tr("files") + " · " + selected + " " + tr("selected")
                + (selected > 0 ? " (" + com.jellyarr.app.util.Fmt.bytes(bytes) + ")" : ""));
        moveBtn.setEnabled(selected > 0 && !busy);
        copyBtn.setEnabled(selected > 0 && !busy);
    }

    // ------------------------------------------------------------------ one file

    private void details(final Item it) {
        OrganizePlanner.Plan p = it.plan;
        String msg = it.file.getAbsolutePath() + "\n" + com.jellyarr.app.util.Fmt.bytes(it.size)
                + "\n\n" + tr("Will go to:") + "\n" + p.destination.getAbsolutePath()
                + (p.exists ? "\n\n" + tr(p.sameFile ? "The same file is already there." : "A file with that name is already there.") : "");
        new AlertDialog.Builder(act)
                .setTitle(p.episode ? p.title + String.format(Locale.ROOT, " S%02dE%02d", Math.max(p.season, 0), Math.max(p.episodeNum, 0)) : p.title)
                .setMessage(msg)
                .setPositiveButton(tr("Change match…"), (d, w) -> editMatch(it))
                .setNeutralButton(tr("Ignore"), (d, w) -> {
                    ignored.add(it.file.getAbsolutePath());
                    items.remove(it);
                    replan();
                    render();
                })
                .setNegativeButton(tr("Close"), null)
                .show();
    }

    /** Title, year, and for a series the season and episode: the destination is recomputed. */
    private void editMatch(final Item it) {
        OrganizePlanner.Plan p = it.plan;
        LinearLayout box = UiKit.column(act);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText title = UiKit.input(act, tr("Title"));
        title.setText(p.title);
        final EditText year = UiKit.input(act, tr("Year (movies)"));
        year.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (p.year > 0) year.setText(String.valueOf(p.year));
        final EditText season = UiKit.input(act, tr("Season (series only)"));
        season.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText ep = UiKit.input(act, tr("Episode (series only)"));
        ep.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (p.episode) {
            season.setText(String.valueOf(Math.max(p.season, 1)));
            if (p.episodeNum > 0) ep.setText(String.valueOf(p.episodeNum));
        }
        for (View v : new View[]{title, year, season, ep}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            box.addView(v, lp);
        }
        box.addView(UiKit.caption(act, tr("Fill season and episode to make it an episode of a series; leave them empty for a movie.")));
        new AlertDialog.Builder(act)
                .setTitle(tr("Change match"))
                .setView(box)
                .setPositiveButton(tr("Save"), (d, w) -> {
                    boolean episode = !season.getText().toString().trim().isEmpty() && !ep.getText().toString().trim().isEmpty();
                    it.override = MediaNameParser.Parsed.of(episode, title.getText().toString(),
                            num(year.getText().toString()), num(season.getText().toString()), num(ep.getText().toString()));
                    replan();
                    render();
                })
                .setNegativeButton(tr("Cancel"), null)
                .show();
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ running

    private void run(final boolean moveRequested) {
        final List<Item> chosen = new ArrayList<>();
        for (Item it : items) if (it.selected) chosen.add(it);
        if (chosen.isEmpty() || busy) return;
        final boolean managers = engine().equals("managers");
        // Radarr / Sonarr never move a download (it stays for seeding): with them it is always a copy.
        final boolean move = moveRequested && !managers;
        String how = managers
                ? "Radarr / Sonarr copy each file (and are told about it). When they cannot, the file is copied directly."
                : (move ? "Each file is moved into the Movies / TV folders and the libraries are scanned. Radarr / Sonarr do not track files placed this way."
                        : "Each file is copied into the Movies / TV folders and the libraries are scanned. Radarr / Sonarr do not track files placed this way.");
        new AlertDialog.Builder(act)
                .setTitle(tr(move ? "Move files" : "Copy files"))
                .setMessage(chosen.size() + " " + tr("files") + "\n" + tr(how)
                        + "\n\n" + tr("Everything can be undone from History."))
                .setPositiveButton(tr(move ? "Move" : "Copy"), (d, w) -> execute(chosen, move, managers))
                .setNegativeButton(tr("Cancel"), null)
                .show();
    }

    private void execute(final List<Item> chosen, final boolean move, final boolean managers) {
        busy = true;
        render();
        final AtomicBoolean cancel = new AtomicBoolean();
        LinearLayout box = UiKit.column(act);
        box.setPadding(dp(20), dp(12), dp(20), 0);
        final TextView now = UiKit.caption(act, "");
        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(chosen.size());
        box.addView(now);
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        final AlertDialog progress = new AlertDialog.Builder(act)
                .setTitle(tr(move ? "Moving…" : "Copying…"))
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(tr("Stop"), (d, w) -> cancel.set(true))
                .show();
        final OrganizeExecutor.Conflict conflict = conflict();
        final boolean fallback = true;
        try {
            bg.execute(() -> {
                final List<String> report = new ArrayList<>();
                int ok = 0;
                int fail = 0;
                for (int i = 0; i < chosen.size() && !cancel.get(); i++) {
                    final Item it = chosen.get(i);
                    final int idx = i;
                    act.runOnUiThread(() -> {
                        now.setText((idx + 1) + "/" + chosen.size() + "  " + it.file.getName());
                        bar.setProgress(idx);
                    });
                    String error = null;
                    boolean done = false;
                    if (managers) {
                        error = AutoImport.organizeOne(act, it.file, it.plan.episode);
                        done = error == null;
                    }
                    if (!done && (!managers || fallback)) {
                        List<OrganizePlanner.Plan> one = new ArrayList<>();
                        one.add(it.plan);
                        OrganizeExecutor.Result r = OrganizeExecutor.run(one, move, conflict, journal, null, null).get(0);
                        if (r.ok()) {
                            done = true;
                            error = null;
                        } else if (!"skipped".equals(r.status) || error == null) {
                            error = (error != null ? error + " · " : "") + tr(r.message);
                        }
                        if ("skipped".equals(r.status)) {
                            report.add("= " + it.file.getName() + " — " + tr(r.message));
                            continue;
                        }
                    }
                    if (done) {
                        ok++;
                        report.add("✓ " + it.file.getName());
                    } else {
                        fail++;
                        report.add("✗ " + it.file.getName() + " — " + error);
                    }
                }
                rescan();
                final int fok = ok;
                final int ffail = fail;
                act.runOnUiThread(() -> {
                    progress.dismiss();
                    busy = false;
                    if (act.isFinishing() || act.isDestroyed()) return;
                    showReport(fok, ffail, report);
                    load();
                });
            });
        } catch (RejectedExecutionException e) {
            busy = false;
            progress.dismiss();
        }
    }

    /** Radarr / Sonarr re-read their folders and Jellyfin scans its libraries. */
    private void rescan() {
        try {
            if (RadarrApi.isPortOpen()) RadarrApi.get(act).simpleCommand("RescanMovie");
        } catch (Throwable ignoredE) {
            // not running
        }
        try {
            if (SonarrApi.get(act) != null) SonarrApi.get(act).simpleCommand("RescanSeries");
        } catch (Throwable ignoredE) {
            // not running
        }
        try {
            JellyfinLibraryClient.refreshLibraries(act);
        } catch (Throwable ignoredE) {
            // not running
        }
    }

    private void showReport(int ok, int fail, List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        ScrollView sv = new ScrollView(act);
        TextView t = UiKit.mono(act, sb.toString().trim());
        t.setTextSize(11f);
        t.setPadding(dp(20), dp(8), dp(20), 0);
        t.setTextDirection(View.TEXT_DIRECTION_LTR);
        sv.addView(t);
        new AlertDialog.Builder(act)
                .setTitle(ok + " " + tr("done") + (fail > 0 ? " · " + fail + " " + tr("failed") : ""))
                .setView(sv)
                .setPositiveButton(tr("OK"), null)
                .show();
    }

    // ------------------------------------------------------------------ history

    private void showHistory() {
        List<OrganizeJournal.Entry> all = journal.list();
        LinearLayout col = UiKit.column(act);
        col.setPadding(dp(16), dp(8), dp(16), 0);
        if (all.isEmpty()) col.addView(UiKit.caption(act, tr("Nothing yet.")));
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        int n = 0;
        for (final OrganizeJournal.Entry e : all) {
            if (n++ >= 60) break;
            LinearLayout r = UiKit.column(act);
            r.setPadding(0, dp(6), 0, dp(6));
            TextView name = UiKit.text(act, (e.move ? "↦ " : "⧉ ") + e.name(), 13f, AppTheme.text(), UiKit.MEDIUM);
            name.setTextDirection(View.TEXT_DIRECTION_LTR);
            r.addView(name);
            TextView meta = UiKit.caption(act, df.format(new Date(e.time)) + " · " + tr(e.move ? "Moved" : "Copied")
                    + (e.undone ? " · " + tr("Undone") : ""));
            r.addView(meta);
            if (!e.undone) {
                Button undo = UiKit.outline(act, tr("Undo"), v -> {
                    String err = journal.undo(e);
                    Toast.makeText(act, err == null ? tr("Undone.") : tr(err), Toast.LENGTH_LONG).show();
                    v.setEnabled(false);
                    if (err == null) load();
                });
                undo.setTextSize(11.5f);
                r.addView(undo, new LinearLayout.LayoutParams(-2, dp(34)));
            }
            col.addView(r);
            col.addView(UiKit.divider(act));
        }
        ScrollView sv = new ScrollView(act);
        sv.addView(col);
        AlertDialog.Builder b = new AlertDialog.Builder(act).setTitle(tr("History")).setView(sv)
                .setPositiveButton(tr("Close"), null);
        if (!all.isEmpty()) {
            b.setNeutralButton(tr("Undo last batch"), (d, w) -> {
                long batch = all.get(0).batch;
                int undone = 0;
                for (OrganizeJournal.Entry e : all) {
                    if (e.batch == batch && !e.undone && journal.undo(e) == null) undone++;
                }
                Toast.makeText(act, undone + " " + tr("undone"), Toast.LENGTH_LONG).show();
                load();
            });
        }
        b.show();
    }
}
