package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * The "Jellyarr Subtitles" plugin of Jellyfin (built from {@code jellyfin-plugin/} in CI and shipped as app assets).
 * It adds a subtitle provider to Jellyfin's own "Search for subtitles" that asks this app. The app installs it
 * into Jellyfin's plugins folder, keeps it up to date and removes it on request.
 */
public final class JellyfinSubtitlesPlugin {

    private static final String TAG = "JellyfinSubsPlugin";
    private static final String ASSET_DIR = "jellyfin-plugin";
    private static final String DLL = "JellyarrSubtitles.dll";
    private static final String META = "meta.json";
    static final String NAME = "Jellyarr Subtitles";
    private static final String PREFS = "jellyfin_subtitles_plugin";

    private JellyfinSubtitlesPlugin() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Whether the plugin is installed and updated automatically when Jellyfin starts (on by default). */
    public static boolean isAutoInstall(Context c) { return prefs(c).getBoolean("auto", true); }

    public static void setAutoInstall(Context c, boolean on) { prefs(c).edit().putBoolean("auto", on).apply(); }

    /** True after an install or removal until Jellyfin has been started again (it only reads plugins at start). */
    public static boolean isRestartPending(Context c) { return prefs(c).getBoolean("restart", false); }

    private static File pluginsDir() {
        return new File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/plugins");
    }

    private static File configFile() {
        return new File(pluginsDir(), "configurations/" + NAME + ".xml");
    }

    /** Whether this build of the app carries the plugin (CI builds do; a plain local build does not). */
    public static boolean isBundled(Context c) {
        return bundledVersion(c) != null;
    }

    /**
     * Version the app can install: the newer of the copy inside the app and the one downloaded from the
     * jellyarr-addons releases ({@link AddonUpdater}); null when there is neither.
     */
    public static String bundledVersion(Context c) {
        String a = assetVersion(c), d = downloadedVersion(c);
        if (a == null) return d;
        if (d == null) return a;
        return compare(d, a) > 0 ? d : a;
    }

    /** Folder holding the plugin downloaded from the addons repository (DLL + meta.json). */
    static File downloadedDir(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "addons/jellyfin-subtitles");
    }

    static String downloadedVersion(Context c) {
        try {
            File dir = downloadedDir(c);
            File meta = new File(dir, META);
            if (!meta.isFile() || !new File(dir, DLL).isFile()) return null;
            String v;
            try (InputStream in = new java.io.FileInputStream(meta)) {
                v = new JSONObject(new String(readAll(in), StandardCharsets.UTF_8)).optString("version", "");
            }
            return v.matches("\\d+(\\.\\d+){1,3}") ? v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Version of the plugin inside the app, or null when this build does not include it. */
    static String assetVersion(Context c) {
        try {
            String meta = readAsset(c, ASSET_DIR + "/" + META);
            c.getAssets().open(ASSET_DIR + "/" + DLL).close();
            String v = new JSONObject(meta).optString("version", "");
            return v.matches("\\d+(\\.\\d+){1,3}") ? v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Version of the plugin installed in Jellyfin, or null when none is. */
    public static String installedVersion() {
        File[] dirs = pluginsDir().listFiles();
        if (dirs == null) return null;
        String best = null;
        for (File d : dirs) {
            String n = d.getName();
            if (d.isDirectory() && n.startsWith(NAME + "_") && new File(d, DLL).isFile()) {
                String v = n.substring(NAME.length() + 1);
                if (best == null || compare(v, best) > 0) best = v;
            }
        }
        return best;
    }

    public static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? parse(x[i]) : 0, q = i < y.length ? parse(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s); } catch (Throwable t) { return 0; }
    }

    /**
     * Copies the bundled plugin into Jellyfin's plugins folder (replacing any other version of it).
     * @return null on success, or a short reason
     */
    public static synchronized String install(Context c) {
        String version = bundledVersion(c);
        if (version == null) return "This build does not include the Jellyfin plugin.";
        try {
            File plugins = pluginsDir();
            if (!plugins.exists() && !plugins.mkdirs()) return "Could not create Jellyfin's plugins folder.";
            File target = new File(plugins, NAME + "_" + version);
            File tmp = new File(plugins, "." + NAME + "_" + version + ".tmp");
            deleteTree(tmp);
            if (!tmp.mkdirs()) return "Could not write to Jellyfin's plugins folder.";
            if (version.equals(downloadedVersion(c))) {
                copyFile(new File(downloadedDir(c), DLL), new File(tmp, DLL));
                copyFile(new File(downloadedDir(c), META), new File(tmp, META));
            } else {
                copyAsset(c, ASSET_DIR + "/" + DLL, new File(tmp, DLL));
                copyAsset(c, ASSET_DIR + "/" + META, new File(tmp, META));
            }
            removeVersions(null);                       // every installed version, including this one
            if (!tmp.renameTo(target)) {
                deleteTree(tmp);
                return "Could not finish the install.";
            }
            prefs(c).edit().putBoolean("restart", true).apply();
            Log.i(TAG, "installed " + NAME + " " + version);
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "install failed: " + t.getMessage());
            return "Install failed: " + t.getMessage();
        }
    }

    /** Removes the plugin and its settings from Jellyfin and stops installing it automatically. */
    public static synchronized String remove(Context c) {
        try {
            removeVersions(null);
            configFile().delete();
            prefs(c).edit().putBoolean("auto", false).putBoolean("restart", true).apply();
            return null;
        } catch (Throwable t) {
            return "Could not remove it: " + t.getMessage();
        }
    }

    private static void removeVersions(String keep) {
        File[] dirs = pluginsDir().listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            if (d.isDirectory() && d.getName().startsWith(NAME + "_") && !d.getName().equals(keep)) deleteTree(d);
        }
    }

    /**
     * Called before Jellyfin starts: installs the plugin, or brings it up to date, when automatic install is on.
     * Jellyfin reads its plugins at start, so this start already has it; the "restart needed" note is cleared.
     */
    public static void ensureInstalled(Context c) {
        try {
            if (c == null) return;
            if (isAutoInstall(c) && isBundled(c)) {
                String have = installedVersion(), want = bundledVersion(c);
                if (have == null || compare(have, want) != 0) install(c);
            }
            prefs(c).edit().putBoolean("restart", false).apply();
        } catch (Throwable t) {
            Log.w(TAG, "ensureInstalled: " + t.getMessage());
        }
    }

    /**
     * What Jellyfin says about the plugin ("Active", "Malfunctioned", "NotSupported", ...), "NotLoaded" when it is
     * not in Jellyfin's list, or null when Jellyfin could not be asked. Blocking: call off the UI thread.
     */
    public static String loadedStatus(Context c) {
        try {
            String token = JellyfinLibraryClient.getToken(c);
            HttpURLConnection conn = (HttpURLConnection) new URL("http://127.0.0.1:8096/Plugins").openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("X-Emby-Token", token);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                JSONArray arr = new JSONArray(new String(readAll(in), StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject p = arr.getJSONObject(i);
                    if (NAME.equals(p.optString("Name"))) return p.optString("Status", "Active");
                }
            }
            return "NotLoaded";
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ files

    private static String readAsset(Context c, String path) throws Exception {
        try (InputStream in = c.getAssets().open(path)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void copyAsset(Context c, String asset, File to) throws Exception {
        try (InputStream in = c.getAssets().open(asset); FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void copyFile(File from, File to) throws Exception {
        try (InputStream in = new java.io.FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
