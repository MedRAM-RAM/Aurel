package com.jellyarr.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** Background checks of the stable releases and the system notification for a new version. */
public final class UpdateNotifier {
    private UpdateNotifier() {}

    public static final String EXTRA_OPEN_UPDATE = "fishbowl_open_update";
    private static final String NOTIF_CHANNEL_ID = "fishbowl_updates";
    private static final int JOB_ID = 74021;
    private static final String RELEASES_URL = "https://api.github.com/repos/MedRAM-RAM/Jellyarr/releases?per_page=30";

    /** The newest stable release. */
    public static final class Latest {
        public int code = -1;
        public String name = "";
        public String notes = "";
        public String apkUrl = "";
        public String shaUrl = "";
        public boolean found() { return code > 0; }
    }

    public static final class Result {
        public final Latest stable = new Latest();
        /** The newest pre-release (beta) build. */
        public final Latest beta = new Latest();
    }

    /** What the app follows: the stable release, or a newer beta build while the beta switch is on. */
    public static Latest pick(Context ctx, Result r) {
        if (r.beta.found() && r.beta.code > r.stable.code && UpdateManager.getInstance(ctx).isBetaEnabled()) return r.beta;
        return r.stable;
    }

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("fishbowl_update_notify", Context.MODE_PRIVATE);
    }

    public static int intervalHours(Context c) { return p(c).getInt("interval_h", 12); }
    public static void setIntervalHours(Context c, int h) { p(c).edit().putInt("interval_h", h).apply(); schedule(c); }
    public static int lastSeenVersion(Context c) { return p(c).getInt("last_seen_version", 0); }
    public static void setLastSeenVersion(Context c, int v) { p(c).edit().putInt("last_seen_version", v).apply(); }

    // ------------------------------------------------------------------ lookup

    /** Blocking network call: the newest stable (not pre-release, not draft) release. */
    public static Result fetchLatest() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(RELEASES_URL).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "Jellyarr-Updater");
            conn.setRequestProperty("Accept", "application/vnd.github.v3+json");
            if (conn.getResponseCode() != 200) throw new java.io.IOException("HTTP " + conn.getResponseCode());
            BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) sb.append(line);
            in.close();
            JSONArray arr = new JSONArray(sb.toString());
            Result r = new Result();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject rel = arr.getJSONObject(i);
                if (rel.optBoolean("draft", false)) continue;
                int code = UpdateManager.extractVersionCode(rel);
                if (code <= 0) continue;
                String tag = rel.optString("tag_name", "").replaceFirst("^build-\\d+-", "");
                String notes = cleanNotes(rel.optString("body", ""));
                String[] asset = pickAsset(rel.optJSONArray("assets"));
                Latest target = rel.optBoolean("prerelease", false) ? r.beta : r.stable;
                if (code > target.code) { fill(target, code, tag, notes); target.apkUrl = asset[0]; target.shaUrl = asset[1]; }
            }
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** [apkUrl, sha256Url] using the same preference order as UpdateManager. */
    private static String[] pickAsset(JSONArray assets) {
        String apk = "", apkName = "", sha = "";
        if (assets == null) return new String[]{"", ""};
        try {
            for (int pass = 0; pass < 3 && apk.isEmpty(); pass++) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String n = a.optString("name", "");
                    boolean ok = n.endsWith(".apk") && !n.contains("indices") && (pass == 0 ? n.contains("arm64")
                            : pass == 1 ? n.endsWith("-universal.apk") : (n.startsWith("Fishbowl") || n.startsWith("Jellyarr")));
                    if (ok) { apk = a.optString("browser_download_url", ""); apkName = n; break; }
                }
            }
            for (int i = 0; i < assets.length(); i++) {
                String n = assets.getJSONObject(i).optString("name", "");
                if (n.equals(apkName + ".sha256")) { sha = assets.getJSONObject(i).optString("browser_download_url", ""); break; }
            }
        } catch (Exception ignored) {}
        return new String[]{apk, sha};
    }

    private static void fill(Latest l, int code, String tag, String notes) {
        l.code = code;
        l.name = tag.startsWith("v") ? tag.substring(1) : tag;
        l.notes = notes;
    }

    private static String cleanNotes(String body) {
        StringBuilder sb = new StringBuilder();
        for (String line : body.split("\n")) {
            String t = line.trim().toLowerCase();
            if (t.startsWith("versioncode") || t.startsWith("sha256")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ background work

    /** Called by the job: notify once for each newer stable version (nothing when updates are stopped). */
    static void runBackground(Context ctx) {
        try {
            UpdateManager um = UpdateManager.getInstance(ctx);
            if (um.isUpdatesStopped()) return;
            Result r = fetchLatest();
            int cur = um.getCurrentVersionCode(ctx);
            um.restoreSavedState(ctx);   // drops installed APKs, restores a finished download
            Latest sel = pick(ctx, r);
            if (um.isNetworkAllowedForAuto(ctx)) {
                if (sel.found() && sel.code > cur && !sel.apkUrl.isEmpty() && !um.isReadyToInstall(sel.code)) {
                    if (um.downloadBlocking(ctx, sel.code, sel.name, sel.apkUrl, sel.shaUrl)) {
                        notifyDownloaded(ctx, sel);
                    }
                }
            }
            Latest l = sel;
            if (l.found() && l.code > cur && p(ctx).getInt("notified_stable", 0) < l.code) {
                if (notify(ctx, l)) p(ctx).edit().putInt("notified_stable", l.code).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void notifyDownloaded(Context ctx, Latest l) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(NOTIF_CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, JellyarrActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            open.putExtra(EXTRA_OPEN_UPDATE, true);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(ctx, 7403, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, NOTIF_CHANNEL_ID) : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_jellyarr_logo)
                    .setContentTitle("Update downloaded")
                    .setContentText("v" + l.name + " is ready - tap to install")
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(7403, b.build());
        } catch (Throwable ignored) {}
    }

    private static boolean notify(Context ctx, Latest l) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return false;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(NOTIF_CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, JellyarrActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            open.putExtra(EXTRA_OPEN_UPDATE, true);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(ctx, 7401, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, NOTIF_CHANNEL_ID) : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_jellyarr_logo)
                    .setContentTitle("Jellyarr update available")
                    .setContentText("v" + l.name + " - tap to see what's new and install")
                    .setStyle(new Notification.BigTextStyle().bigText("v" + l.name + "\n" + l.notes))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(7401, b.build());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ scheduling

    public static void schedule(Context c) {
        try {
            if (Build.VERSION.SDK_INT < 21) return;
            Context app = c.getApplicationContext();
            JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (UpdateManager.getInstance(app).isUpdatesStopped()) { js.cancel(JOB_ID); return; }
            long interval = Math.max(1, intervalHours(app)) * 60L * 60L * 1000L;
            JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(app, UpdateJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(interval)
                    .setPersisted(true)
                    .build();
            js.schedule(info);
        } catch (Throwable ignored) {
        }
    }

    /** Periodic job entry point. */
    public static final class UpdateJobService extends JobService {
        @Override public boolean onStartJob(final JobParameters params) {
            new Thread(new Runnable() {
                @Override public void run() {
                    runBackground(getApplicationContext());
                    jobFinished(params, false);
                }
            }, "fishbowl-update-check").start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters params) { return true; }
    }
}
