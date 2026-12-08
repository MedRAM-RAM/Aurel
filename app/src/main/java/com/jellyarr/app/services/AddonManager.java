package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.jellyarr.addons.api.Addon;
import com.jellyarr.addons.api.Host;
import com.jellyarr.app.I18n;
import com.jellyarr.app.NetworkUtils;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import dalvik.system.DexClassLoader;

/**
 * Code addons (today the Stremio & Nuvio addon). An addon is a jar holding classes.dex, built and released by the
 * MedRAM-RAM/jellyarr-addons repository, loaded here with a class loader of its own and driven through
 * {@link Addon}. The newest copy wins: one downloaded by {@link AddonUpdater} or the one shipped inside the app.
 *
 * <pre>
 *   files/addons/&lt;id&gt;/addon.jar + meta.json     downloaded and verified copy
 *   assets/addons/&lt;id&gt;/addon.jar + meta.json    copy inside the app (CI puts it there), the offline fallback
 * </pre>
 */
public final class AddonManager {

    private static final String TAG = "AddonManager";
    public static final String STREMIO = "stremio-bridge";
    private static final String PREFS = "addon_manager";

    private static AddonManager instance;

    public static synchronized AddonManager get(Context c) {
        if (instance == null) instance = new AddonManager(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Map<String, Addon> loaded = new HashMap<>();
    private final Map<String, String> loadedVersion = new HashMap<>();
    private final Map<String, String> lastError = new HashMap<>();

    private AddonManager(Context c) { this.app = c; }

    private SharedPreferences prefs() { return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    // ------------------------------------------------------------------ what is installed

    private File dir(String id) { return new File(app.getFilesDir(), "addons/" + id); }

    private static String metaVersion(String json) {
        try {
            String v = new JSONObject(json).optString("version", "");
            return v.matches("\\d+(\\.\\d+){1,3}") ? v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Version of the verified download, or null. */
    public String downloadedVersion(String id) {
        try {
            File d = dir(id);
            File meta = new File(d, "meta.json");
            if (!meta.isFile() || !new File(d, "addon.jar").isFile()) return null;
            try (InputStream in = new java.io.FileInputStream(meta)) {
                return metaVersion(new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** Version of the copy inside the app, or null when this build has none. */
    public String bundledVersion(String id) {
        try {
            try (InputStream in = app.getAssets().open("addons/" + id + "/meta.json")) {
                String v = metaVersion(new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8));
                app.getAssets().open("addons/" + id + "/addon.jar").close();
                return v;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** The version that would run: the newer of the download and the bundled copy. */
    public String installedVersion(String id) {
        if (isRemoved(id)) return null;
        String d = downloadedVersion(id), b = bundledVersion(id);
        if (d == null) return b;
        if (b == null) return d;
        return JellyfinSubtitlesPlugin.compare(d, b) >= 0 ? d : b;
    }

    /** Removed by the user: it stays off until installed again (the bundled copy is not used either). */
    public boolean isRemoved(String id) { return prefs().getBoolean("removed_" + id, false); }

    public boolean isAutoUpdate(String id) { return prefs().getBoolean("auto_" + id, true); }

    public void setAutoUpdate(String id, boolean on) { prefs().edit().putBoolean("auto_" + id, on).apply(); }

    public String lastError(String id) { return lastError.get(id); }

    // ------------------------------------------------------------------ loading

    private final Host host = new Host() {
        @Override public String lanIp() { return NetworkUtils.getRawLanIp(); }
        @Override public String jellyfinToken(Context c) throws Exception { return JellyfinLibraryClient.adminToken(c); }
        @Override public String tr(String english) { return I18n.tr(english); }
    };

    /** The running addon, or null when it is not installed or failed to load. */
    public synchronized Addon addon(String id) { return loaded.get(id); }

    public synchronized String loadedVersion(String id) { return loadedVersion.get(id); }

    /** Loads (if needed) and starts every installed addon. Call off the main thread. */
    public synchronized void startAll() {
        for (String id : new String[]{STREMIO}) {
            try {
                if (installedVersion(id) == null) continue;
                Addon a = loaded.get(id);
                if (a == null) a = load(id);
                if (a != null) a.start();
            } catch (Throwable t) {
                lastError.put(id, String.valueOf(t.getMessage()));
                Log.w(TAG, "start " + id + ": " + t.getMessage());
            }
        }
    }

    /** Stops the running copy and runs the newest installed one (after an update). */
    public synchronized String reload(String id) {
        try {
            Addon old = loaded.remove(id);
            loadedVersion.remove(id);
            if (old != null) old.stop();
            if (installedVersion(id) == null) return null;
            Addon a = load(id);
            if (a != null) a.start();
            return null;
        } catch (Throwable t) {
            lastError.put(id, String.valueOf(t.getMessage()));
            return String.valueOf(t.getMessage());
        }
    }

    private Addon load(String id) throws Exception {
        String d = downloadedVersion(id), b = bundledVersion(id);
        boolean useDownload = d != null && (b == null || JellyfinSubtitlesPlugin.compare(d, b) >= 0);
        File src = useDownload ? new File(dir(id), "addon.jar") : copyBundled(id, b);
        String version = useDownload ? d : b;
        JSONObject meta = readMeta(id, useDownload);
        int api = meta.optInt("api", 1);
        if (api > Addon.API_VERSION) {
            throw new IllegalStateException("This addon needs a newer Jellyarr (API " + api + ")");
        }
        // Android 14+ refuses to load code from a writable file.
        src.setReadOnly();
        File odex = new File(app.getCodeCacheDir(), "addon-" + id);
        odex.mkdirs();
        DexClassLoader cl = new DexClassLoader(src.getAbsolutePath(), odex.getAbsolutePath(), null, AddonManager.class.getClassLoader());
        Class<?> k = cl.loadClass(meta.optString("entry"));
        Addon a = (Addon) k.getDeclaredConstructor().newInstance();
        a.init(app, host);
        loaded.put(id, a);
        loadedVersion.put(id, version);
        lastError.remove(id);
        Log.i(TAG, "loaded " + id + " " + version);
        return a;
    }

    private JSONObject readMeta(String id, boolean downloaded) throws Exception {
        try (InputStream in = downloaded ? new java.io.FileInputStream(new File(dir(id), "meta.json"))
                : app.getAssets().open("addons/" + id + "/meta.json")) {
            return new JSONObject(new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8));
        }
    }

    private File copyBundled(String id, String version) throws Exception {
        File out = new File(app.getFilesDir(), "addons/" + id + "/bundled-" + version + ".jar");
        if (out.isFile() && out.length() > 0) return out;
        out.getParentFile().mkdirs();
        File tmp = new File(out.getParentFile(), "bundled.tmp");
        tmp.delete();
        try (InputStream in = app.getAssets().open("addons/" + id + "/addon.jar"); FileOutputStream os = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        if (!tmp.renameTo(out)) throw new IllegalStateException("cannot unpack the bundled addon");
        File[] old = out.getParentFile().listFiles((dir, name) -> name.startsWith("bundled-") && !name.equals(out.getName()));
        if (old != null) for (File f : old) { f.setWritable(true); f.delete(); }
        return out;
    }

    // ------------------------------------------------------------------ install / remove

    /** Stores a verified download (called by {@link AddonUpdater}). Does not load it. */
    synchronized void storeDownload(String id, byte[] jar, String metaJson) throws Exception {
        File d = dir(id);
        File tmp = new File(d.getParentFile(), "." + id + ".tmp");
        JellyfinSubtitlesPlugin.deleteTree(tmp);
        if (!tmp.mkdirs()) throw new IllegalStateException("cannot write the addon folder");
        try (FileOutputStream os = new FileOutputStream(new File(tmp, "addon.jar"))) { os.write(jar); }
        try (FileOutputStream os = new FileOutputStream(new File(tmp, "meta.json"))) { os.write(metaJson.getBytes(StandardCharsets.UTF_8)); }
        // keep the bundled copies and the running jar's folder content out of the way: replace only our two files
        d.mkdirs();
        File oldJar = new File(d, "addon.jar");
        oldJar.setWritable(true);
        new File(d, "addon.jar").delete();
        new File(d, "meta.json").delete();
        if (!new File(tmp, "addon.jar").renameTo(new File(d, "addon.jar"))
                || !new File(tmp, "meta.json").renameTo(new File(d, "meta.json"))) {
            throw new IllegalStateException("cannot finish the addon install");
        }
        JellyfinSubtitlesPlugin.deleteTree(tmp);
        prefs().edit().putBoolean("removed_" + id, false).apply();
    }

    /** Installs the bundled copy again after a removal (or when nothing was ever installed). */
    public synchronized void clearRemoved(String id) { prefs().edit().putBoolean("removed_" + id, false).apply(); }

    /** Stops the addon and forgets it until it is installed again. Its settings are kept. */
    public synchronized void remove(String id) {
        Addon a = loaded.remove(id);
        loadedVersion.remove(id);
        try { if (a != null) a.stop(); } catch (Throwable ignored) {}
        File d = dir(id);
        File[] files = d.listFiles();
        if (files != null) for (File f : files) { f.setWritable(true); f.delete(); }
        prefs().edit().putBoolean("removed_" + id, true).apply();
    }
}
