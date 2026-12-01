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
 * Media tab notice (under the sync buttons): downloaded files that were not moved into the library by themselves.
 * Each one can be moved into what it was identified as, matched by hand (search TMDb / TVDB), or ignored.
 * Hidden while nothing is waiting.
 */
public final class ImportNoticeView {

    private static final int MAX_SHOWN = 5;

    private final Activity act;
    private final LinearLayout card;
    private final LinearLayout list;
    private final TextView title;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    public ImportNoticeView(Activity activity) {
        act = activity;
        card = UiKit.card(act);
        LinearLayout head = UiKit.row(act);
        title = UiKit.text(act, "", 14f, AppTheme.warning(), UiKit.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        Button check = UiKit.outline(act, I18n.tr("Check now"), v -> checkNow());
        check.setTextSize(11.5f);
        head.addView(check, new LinearLayout.LayoutParams(-2, UiKit.dp(act, 34)));
        card.addView(head);
        TextView hint = UiKit.caption(act, I18n.tr("Radarr / Sonarr did not move these downloads into the library. Confirm what each one is to move it."));
        hint.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 4));
        card.addView(hint);
        list = UiKit.column(act);
        card.addView(list, new LinearLayout.LayoutParams(-1, -2));
        card.setVisibility(View.GONE);
        AutoImport.setListener(() -> act.runOnUiThread(this::refresh));
    }

    public View getView() {
        return card;
    }

    public void refresh() {
        if (act.isFinishing() || act.isDestroyed()) return;
        List<AutoImport.Pending> items = AutoImport.pending(act);
        list.removeAllViews();
        if (items.isEmpty()) {
            card.setVisibility(View.GONE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        title.setText(I18n.tr("Not moved to the library") + " (" + items.size() + ")");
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

    private void checkNow() {
        toast(I18n.tr("Checking downloads…"));
        try {
            bg.execute(() -> {
                AutoImport.run(act);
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

    /** Runs an import off the UI thread; null result means it was queued. */
    private void runAction(final Action a) {
        try {
            bg.execute(() -> {
                final String err = a.run();
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    toast(err == null ? I18n.tr("Moving to the library…") : I18n.tr(err));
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
