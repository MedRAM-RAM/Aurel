package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Keeps the app's addons up to date from the MedRAM-RAM/jellyarr-addons releases. The latest release carries an
 * {@code addons.json} index ({@code {"addons":[{"id","version","url","sha256"}]}}) and one zip per addon.
 *
 * <p>Today this covers the Jellyfin plugin ("jellyfin-subtitles"): a newer version is downloaded, checked against
 * its SHA-256, kept in the app's files and installed into Jellyfin (it loads at Jellyfin's next start). The copy
 * inside the app stays as the offline fallback.
 */
public final class AddonUpdater {

    private static final String TAG = "AddonUpdater";
    static String indexUrl = "https://github.com/MedRAM-RAM/jellyarr-addons/releases/latest/download/addons.json";
    private static final String PREFS = "addon_updater";
    private static final long INTERVAL_MS = 12 * 60 * 60 * 1000L;
    private static final int MAX_ZIP = 20 * 1024 * 1024;
    private static volatile boolean running;

    private AddonUpdater() {}

    /** Checks in the background (at most every 12 hours unless {@code force}); {@code done} runs afterwards. */
    public static void checkInBackground(Context context, boolean force, Runnable done) {
        final Context c = context.getApplicationContext();
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (running || (!force && System.currentTimeMillis() - p.getLong("last", 0) < INTERVAL_MS)) return;
        running = true;
        new Thread(() -> {
            try {
                String r = check(c);
                p.edit().putLong("last", System.currentTimeMillis()).putString("result", r == null ? "" : r).apply();
            } catch (Throwable t) {
                Log.w(TAG, "check failed: " + t.getMessage());
            } finally {
                running = false;
                if (done != null) done.run();
            }
        }, "addon-updater").start();
    }

    /** One check. Returns a short note of what changed, or null when nothing did. Blocking. */
    static String check(Context c) throws Exception {
        JSONObject index = new JSONObject(new String(get(indexUrl, 256 * 1024), StandardCharsets.UTF_8));
        JSONArray addons = index.optJSONArray("addons");
        for (int i = 0; addons != null && i < addons.length(); i++) {
            JSONObject a = addons.optJSONObject(i);
            if (a == null || !"jellyfin-subtitles".equals(a.optString("id"))) continue;
            String version = a.optString("version");
            if (!version.matches("\\d+(\\.\\d+){1,3}")) continue;
            String have = JellyfinSubtitlesPlugin.bundledVersion(c);
            if (have != null && JellyfinSubtitlesPlugin.compare(version, have) <= 0) return null;
            downloadJellyfinPlugin(c, a.optString("url"), a.optString("sha256"), version);
            Log.i(TAG, "downloaded Jellyfin plugin " + version);
            // Jellyfin already has an older copy: bring it up to date now (it loads at the next start).
            if (JellyfinSubtitlesPlugin.isAutoInstall(c) && JellyfinSubtitlesPlugin.installedVersion() != null) {
                JellyfinSubtitlesPlugin.install(c);
            }
            return "jellyfin-subtitles " + version;
        }
        return null;
    }

    private static void downloadJellyfinPlugin(Context c, String url, String sha256, String version) throws Exception {
        if (!url.startsWith("https://github.com/MedRAM-RAM/jellyarr-addons/releases/download/")) {
            throw new IllegalStateException("unexpected addon address");
        }
        byte[] zip = get(url, MAX_ZIP);
        if (sha256.isEmpty() || !sha256.equalsIgnoreCase(hex(MessageDigest.getInstance("SHA-256").digest(zip)))) {
            throw new IllegalStateException("addon checksum does not match");
        }
        File dest = JellyfinSubtitlesPlugin.downloadedDir(c);
        File tmp = new File(dest.getParentFile(), ".jellyfin-subtitles.tmp");
        JellyfinSubtitlesPlugin.deleteTree(tmp);
        if (!tmp.mkdirs()) throw new IllegalStateException("cannot write addon folder");
        int found = 0;
        try (ZipInputStream zin = new ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = new File(e.getName()).getName(); // flat: no folders, no ".." paths
                if (e.isDirectory() || !(name.equals("JellyarrSubtitles.dll") || name.equals("meta.json"))) continue;
                try (FileOutputStream out = new FileOutputStream(new File(tmp, name))) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                }
                found++;
            }
        }
        if (found != 2) {
            JellyfinSubtitlesPlugin.deleteTree(tmp);
            throw new IllegalStateException("addon archive is incomplete");
        }
        String meta;
        try (InputStream in = new java.io.FileInputStream(new File(tmp, "meta.json"))) {
            meta = new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8);
        }
        if (!version.equals(new JSONObject(meta).optString("version"))) {
            JellyfinSubtitlesPlugin.deleteTree(tmp);
            throw new IllegalStateException("addon version does not match its index");
        }
        JellyfinSubtitlesPlugin.deleteTree(dest);
        if (!tmp.renameTo(dest)) throw new IllegalStateException("cannot finish addon download");
    }

    private static byte[] get(String url, int max) throws Exception {
        HttpURLConnection conn = null;
        try {
            for (int hop = 0; hop < 5; hop++) { // GitHub release downloads redirect to another host
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || !loc.startsWith("https://")) throw new IllegalStateException("bad redirect");
                    url = loc;
                    continue;
                }
                if (code != 200) throw new IllegalStateException("HTTP " + code);
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > max) throw new IllegalStateException("too large");
                    }
                    return out.toByteArray();
                }
            }
            throw new IllegalStateException("too many redirects");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
