package com.jellyarr.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.jellyarr.app.services.AutoImport;
import com.jellyarr.app.services.MediaNameParser;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Media tab card (under the sync buttons), always shown: CHECK looks for finished downloads that are not in the
 * library and imports them; files that could not be imported by themselves are listed, and each one can be moved
 * into what it was identified as, matched by hand (search TMDb / TVDB), or ignored.
 */
public final class ImportNoticeView {

    private static final int MAX_SHOWN = 5;

    private final Activity act;
    private final LinearLayout card;
    private final LinearLayout list;
    private final TextView title;
    private final TextView state;
    private final Button check;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    public ImportNoticeView(Activity activity) {
        act = activity;
        card = UiKit.card(act);
        LinearLayout head = UiKit.row(act);
        title = UiKit.text(act, I18n.tr("Downloads to the library"), 14f, AppTheme.text(), UiKit.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        check = UiKit.primary(act, I18n.tr("Check"), v -> checkNow());
        check.setTextSize(12f);
        head.addView(check, new LinearLayout.LayoutParams(-2, UiKit.dp(act, 36)));
        card.addView(head);
        state = UiKit.caption(act, "");
        state.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 4));
        card.addView(state);
        Button organize = UiKit.tonal(act, I18n.tr("Organize files…"), v -> new OrganizeScreen(act).show());
        organize.setTextSize(12f);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, UiKit.dp(act, 40));
        olp.bottomMargin = UiKit.dp(act, 4);
        card.addView(organize, olp);
        list = UiKit.column(act);
        card.addView(list, new LinearLayout.LayoutParams(-1, -2));
        AutoImport.setListener(() -> act.runOnUiThread(this::refresh));
    }

    public View getView() {
        return card;
    }

    public void refresh() {
        if (act.isFinishing() || act.isDestroyed()) return;
        List<AutoImport.Pending> items = AutoImport.pending(act);
        list.removeAllViews();
        String running = AutoImport.status();
        check.setEnabled(running.isEmpty() && !busy);
        check.setText(I18n.tr(running.isEmpty() && !busy ? "Check" : "Checking…"));
        if (!running.isEmpty()) {
            state.setText(I18n.tr(running));
            state.setTextColor(AppTheme.accent());
        } else if (!items.isEmpty()) {
            state.setText(I18n.tr("Not moved to the library") + " (" + items.size() + "). "
                    + I18n.tr("Confirm what each one is to move it."));
            state.setTextColor(AppTheme.warning());
        } else {
            long last = AutoImport.lastRun(act);
            state.setText(last <= 0 ? I18n.tr("Finished downloads that Radarr / Sonarr leave in Downloads are found here. Tap CHECK.")
                    : I18n.tr("Every finished download is in the library.") + " " + I18n.tr("Last check:") + " "
                    + android.text.format.DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), 60_000L));
            state.setTextColor(AppTheme.textSecondary());
        }
        if (items.isEmpty()) return;
        int shown = 0;
        for (AutoImport.Pending p : items) {
            if (shown++ >= MAX_SHOWN) break;
            if (shown > 1) list.addView(UiKit.divider(act));
            list.addView(itemRow(p));
        }
        if (items.size() > MAX_SHOWN) {
            list.addView(UiKit.caption(act, I18n.tr("More files are waiting:") + " " + (items.size() - MAX_SHOWN)));
        }
    }

    private View itemRow(final AutoImport.Pending p) {
        LinearLayout col = UiKit.column(act);
        col.setPadding(0, UiKit.dp(act, 8), 0, UiKit.dp(act, 6));
        TextView name = UiKit.text(act, p.name, 13f, AppTheme.text(), UiKit.MEDIUM);
        name.setTextDirection(View.TEXT_DIRECTION_LTR);
        col.addView(name);
        String svc = "sonarr".equals(p.service) ? "Sonarr" : "Radarr";
        String what = p.guessLabel.isEmpty() ? I18n.tr("Not identified") : I18n.tr("Looks like:") + " " + p.guessLabel;
        col.addView(UiKit.caption(act, svc + " · " + what));
        if (p.reason != null && !p.reason.isEmpty()) {
            TextView r = UiKit.caption(act, I18n.tr(p.reason));
            r.setTextColor(AppTheme.textMuted());
            col.addView(r);
        }
        Button move = UiKit.primary(act, I18n.tr("Move"), v -> confirmMove(p));
        Button choose = UiKit.outline(act, I18n.tr("Choose…"), v -> chooseDialog(p));
        Button ignore = UiKit.outline(act, I18n.tr("Ignore"), v -> {
            AutoImport.ignore(act, p.path);
            refresh();
        });
        move.setTextSize(12f);
        choose.setTextSize(12f);
        ignore.setTextSize(12f);
        if (!p.hasGuess()) move.setVisibility(View.GONE);
        col.addView(UiKit.buttonRow(act, move, choose, ignore));
        return col;
    }

    private void confirmMove(final AutoImport.Pending p) {
        new AlertDialog.Builder(act)
                .setTitle(I18n.tr("Move to the library"))
                .setMessage(p.name + "\n\n→ " + p.guessLabel)
                .setPositiveButton(I18n.tr("Move"), (d, w) -> runAction(() -> AutoImport.confirm(act, p.path)))
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show();
    }

    /** Search by title (prefilled from the file name) and pick the right movie / series. */
    private void chooseDialog(final AutoImport.Pending p) {
        final boolean sonarr = "sonarr".equals(p.service);
        MediaNameParser.Parsed parsed = MediaNameParser.parse(p.name, parentName(p.path));
        LinearLayout box = UiKit.column(act);
        int pad = UiKit.dp(act, 20);
        box.setPadding(pad, UiKit.dp(act, 8), pad, 0);
        final EditText term = UiKit.input(act, I18n.tr(sonarr ? "Series title" : "Movie title"));
        term.setText(parsed.title + (!sonarr && parsed.year > 0 ? " " + parsed.year : ""));
        box.addView(term, new LinearLayout.LayoutParams(-1, -2));
        final EditText season = UiKit.input(act, I18n.tr("Season"));
        final EditText episode = UiKit.input(act, I18n.tr("Episode"));
        if (sonarr) {
            season.setInputType(InputType.TYPE_CLASS_NUMBER);
            episode.setInputType(InputType.TYPE_CLASS_NUMBER);
            if (parsed.season >= 0) season.setText(String.valueOf(parsed.season));
            if (parsed.episodeNum > 0) episode.setText(String.valueOf(parsed.episodeNum));
            LinearLayout nums = UiKit.row(act);
            LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1.0f);
            half.setMarginEnd(UiKit.dp(act, 8));
            nums.addView(season, half);
            nums.addView(episode, new LinearLayout.LayoutParams(0, -2, 1.0f));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
            nlp.topMargin = UiKit.dp(act, 8);
            box.addView(nums, nlp);
        }
        new AlertDialog.Builder(act)
                .setTitle(I18n.tr("What is this file?"))
                .setView(box)
                .setPositiveButton(I18n.tr("Search"), (d, w) -> {
                    final String t = term.getText().toString().trim();
                    final int s = parseInt(season.getText().toString(), -1);
                    final int e = parseInt(episode.getText().toString(), -1);
                    if (t.isEmpty()) return;
                    if (sonarr && (s < 0 || e <= 0)) {
                        toast(I18n.tr("Enter the season and episode numbers."));
                        return;
                    }
                    search(p, t, s, e);
                })
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show();
    }

    private void search(final AutoImport.Pending p, final String term, final int season, final int episode) {
        toast(I18n.tr("Searching…"));
        try {
            bg.execute(() -> {
                JSONArray res = null;
                String err = null;
                try {
                    res = AutoImport.search(act, p.service, term);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                }
                final JSONArray fr = res;
                final String fe = err;
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (fe != null) {
                        toast(fe);
                        return;
                    }
                    if (fr == null || fr.length() == 0) {
                        toast(I18n.tr("Nothing found"));
                        return;
                    }
                    pickResult(p, fr, season, episode);
                });
            });
        } catch (RejectedExecutionException ignored) {
            // shutting down
        }
    }

    private void pickResult(final AutoImport.Pending p, final JSONArray results, final int season, final int episode) {
        int n = Math.min(results.length(), 15);
        final JSONObject[] items = new JSONObject[n];
        String[] labels = new String[n];
        for (int i = 0; i < n; i++) {
            JSONObject r = results.optJSONObject(i);
            items[i] = r;
            if (r == null) {
                labels[i] = "?";
                continue;
            }
            int y = r.optInt("year", 0);
            labels[i] = r.optString("title") + (y > 0 ? " (" + y + ")" : "")
                    + (r.optInt("id", 0) > 0 ? "  · " + I18n.tr("in library") : "");
        }
        new AlertDialog.Builder(act)
                .setTitle(I18n.tr("Pick the right one"))
                .setItems(labels, (d, which) -> {
                    final JSONObject chosen = items[which];
                    if (chosen == null) return;
                    runAction(() -> AutoImport.assign(act, p.path, chosen, season, episode));
                })
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show();
    }

    private volatile boolean busy;

    private void checkNow() {
        busy = true;
        refresh();
        try {
            bg.execute(() -> {
                try {
                    AutoImport.run(act);
                } finally {
                    busy = false;
                }
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    refresh();
                    int n = AutoImport.pendingCount(act);
                    toast(n == 0 ? I18n.tr("Checked. Nothing is waiting.")
                            : I18n.tr("Checked. Waiting for you:") + " " + n);
                });
            });
        } catch (RejectedExecutionException ignored) {
            // shutting down
        }
    }

    private interface Action {
        String run();
    }

    /** Runs an import off the UI thread (it can take minutes: the file is copied); null means it is in the library. */
    private void runAction(final Action a) {
        busy = true;
        toast(I18n.tr("Moving to the library…"));
        refresh();
        try {
            bg.execute(() -> {
                String r;
                try {
                    r = a.run();
                } finally {
                    busy = false;
                }
                final String err = r;
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    toast(err == null ? I18n.tr("Moved to the library.") : I18n.tr(err));
                    refresh();
                });
            });
        } catch (RejectedExecutionException ignored) {
            // shutting down
        }
    }

    private static String parentName(String path) {
        java.io.File parent = new java.io.File(path).getParentFile();
        if (parent == null) return null;
        String n = parent.getName();
        // the download folder itself says nothing
        return n.equalsIgnoreCase("radarr") || n.equalsIgnoreCase("sonarr") ? null : n;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private void toast(String s) {
        if (s == null || s.isEmpty() || act.isFinishing() || act.isDestroyed()) return;
        Toast.makeText(act, s, Toast.LENGTH_LONG).show();
    }
}
