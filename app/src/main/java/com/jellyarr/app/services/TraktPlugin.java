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
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Jellyfin's official Trakt plugin (jellyfin/jellyfin-plugin-trakt). Jellyfin sends what is watched to Trakt and takes
 * Trakt's watched history back, whether the movie was played in Jellyfin or marked as watched by the Stremio addon.
 * The app downloads the newest build made for this Jellyfin from Jellyfin's plugin repository, checks its MD5, puts it
 * in Jellyfin's plugins folder before every start and links a Jellyfin user to a Trakt account (device code login).
 */
public final class TraktPlugin {
    private static final String TAG = "TraktPlugin";
    public static final String NAME = "Trakt";
    public static final String GUID = "4fe3201e-d6ae-4f2e-8917-e12bda571281";
    static final String MANIFEST = "https://repo.jellyfin.org/files/plugin/manifest.json";
    /** The Jellyfin the app ships: plugins built for a newer one are not offered. */
    static final String JELLYFIN_VERSION = "10.11.11.0";
    private static final String JF = "http://127.0.0.1:8096";
    private static final String PREFS = "trakt_plugin";
    private static final long CHECK_EVERY_MS = 12L * 60 * 60 * 1000;

    private TraktPlugin() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Installed and kept up to date every time Jellyfin starts (on by default). */
    public static boolean isAutoInstall(Context c) { return prefs(c).getBoolean("auto", true); }

    public static void setAutoInstall(Context c, boolean on) { prefs(c).edit().putBoolean("auto", on).apply(); }

    /** True after an install or removal until Jellyfin has been started again (it only reads plugins at start). */
    public static boolean isRestartPending(Context c) { return prefs(c).getBoolean("restart", false); }

    public static String lastError(Context c) { return prefs(c).getString("error", null); }

    private static File pluginsDir() {
        return new File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/plugins");
    }

    /** Version of the plugin in Jellyfin's plugins folder, or null. */
    public static String installedVersion() {
        File[] dirs = pluginsDir().listFiles();
        if (dirs == null) return null;
        String best = null;
        for (File d : dirs) {
            String n = d.getName();
            if (d.isDirectory() && n.startsWith(NAME + "_") && new File(d, "meta.json").isFile()) {
                String v = n.substring(NAME.length() + 1);
                if (best == null || JellyfinSubtitlesPlugin.compare(v, best) > 0) best = v;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ the plugin repository

    /** One build offered by the repository. */
    static final class Build {
        String version, url, md5;
    }

    /** The newest version in {@code manifest} (Jellyfin's plugin manifest) built for Jellyfin {@code jellyfin} or older. */
    static Build pick(String manifest, String jellyfin) throws Exception {
        JSONArray all = new JSONArray(manifest);
        Build best = null;
        for (int i = 0; i < all.length(); i++) {
            JSONObject p = all.getJSONObject(i);
            if (!GUID.equalsIgnoreCase(p.optString("guid"))) continue;
            JSONArray vs = p.optJSONArray("versions");
            if (vs == null) continue;
            for (int k = 0; k < vs.length(); k++) {
                JSONObject v = vs.getJSONObject(k);
                String abi = v.optString("targetAbi", "");
                if (abi.isEmpty() || JellyfinSubtitlesPlugin.compare(abi, jellyfin) > 0) continue;
                String ver = v.optString("version");
                if (ver.isEmpty() || v.optString("sourceUrl").isEmpty()) continue;
                if (best == null || JellyfinSubtitlesPlugin.compare(ver, best.version) > 0) {
                    best = new Build();
                    best.version = ver;
                    best.url = v.optString("sourceUrl");
                    best.md5 = v.optString("checksum", "");
                }
            }
        }
        return best;
    }

    private static byte[] download(String url, int max) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "Jellyarr");
        try {
            if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    if (out.size() > max) throw new Exception("too large");
                }
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    static String md5(byte[] b) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte x : MessageDigest.getInstance("MD5").digest(b)) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** Version the repository offers for this Jellyfin, or null when it cannot be reached. Blocking. */
    public static String availableVersion() {
        try {
            Build b = pick(new String(download(MANIFEST, 8 * 1024 * 1024), StandardCharsets.UTF_8), JELLYFIN_VERSION);
            return b == null ? null : b.version;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Downloads and installs the newest build (or reinstalls it). Blocking, network.
     * @return null on success, or a short reason
     */
    public static synchronized String install(Context c) {
        try {
            Build b = pick(new String(download(MANIFEST, 8 * 1024 * 1024), StandardCharsets.UTF_8), JELLYFIN_VERSION);
            if (b == null) return fail(c, "The Trakt plugin repository has no version for this Jellyfin.");
            byte[] zip = download(b.url, 16 * 1024 * 1024);
            if (!b.md5.isEmpty() && !b.md5.equalsIgnoreCase(md5(zip))) return fail(c, "The downloaded Trakt plugin is damaged (checksum).");
            File plugins = pluginsDir();
            if (!plugins.exists() && !plugins.mkdirs()) return fail(c, "Could not create Jellyfin's plugins folder.");
            File tmp = new File(plugins, "." + NAME + "_" + b.version + ".tmp");
            JellyfinSubtitlesPlugin.deleteTree(tmp);
            if (!tmp.mkdirs()) return fail(c, "Could not write to Jellyfin's plugins folder.");
            int files = 0;
            try (ZipInputStream zin = new ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String name = new File(e.getName()).getName();      // flat: never a path out of the folder
                    if (name.isEmpty() || name.startsWith(".")) continue;
                    try (OutputStream out = new FileOutputStream(new File(tmp, name))) {
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = zin.read(buf)) != -1) out.write(buf, 0, n);
                    }
                    files++;
                }
            }
            if (files == 0 || !new File(tmp, "meta.json").isFile()) {
                JellyfinSubtitlesPlugin.deleteTree(tmp);
                return fail(c, "The downloaded Trakt plugin is not valid.");
            }
            removeVersions();
            if (!tmp.renameTo(new File(plugins, NAME + "_" + b.version))) {
                JellyfinSubtitlesPlugin.deleteTree(tmp);
                return fail(c, "Could not finish the install.");
            }
            prefs(c).edit().putBoolean("restart", true).remove("error").putLong("checked", System.currentTimeMillis()).apply();
            Log.i(TAG, "installed Trakt " + b.version);
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "install failed: " + t.getMessage());
            return fail(c, "Could not download the Trakt plugin: " + t.getMessage());
        }
    }

    private static String fail(Context c, String why) {
        prefs(c).edit().putString("error", why).apply();
        return why;
    }

    /** Removes the plugin (the Trakt login stays in Jellyfin's settings) and stops installing it automatically. */
    public static synchronized String remove(Context c) {
        try {
            removeVersions();
            prefs(c).edit().putBoolean("auto", false).putBoolean("restart", true).apply();
            return null;
        } catch (Throwable t) {
            return "Could not remove it: " + t.getMessage();
        }
    }

    private static void removeVersions() {
        File[] dirs = pluginsDir().listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            if (d.isDirectory() && d.getName().startsWith(NAME + "_")) JellyfinSubtitlesPlugin.deleteTree(d);
        }
    }

    /**
     * Called before Jellyfin starts: installs the plugin when it is missing, and looks for a newer build at most every
     * 12 hours. Never throws and never waits long; a failure is tried again at the next start.
     */
    public static void ensureInstalled(Context c) {
        try {
            if (c == null) return;
            if (isAutoInstall(c)) {
                String have = installedVersion();
                boolean due = System.currentTimeMillis() - prefs(c).getLong("checked", 0) > CHECK_EVERY_MS;
                if (have == null || due) {
                    String avail = availableVersion();
                    if (avail != null && (have == null || JellyfinSubtitlesPlugin.compare(avail, have) > 0)) install(c);
                    else if (avail != null) prefs(c).edit().putLong("checked", System.currentTimeMillis()).apply();
                }
            }
            prefs(c).edit().putBoolean("restart", false).apply();     // this start reads the plugins folder
        } catch (Throwable t) {
            Log.w(TAG, "ensureInstalled: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ talking to Jellyfin

    /** One call to Jellyfin as the app. Returns the body (may be empty); throws with the HTTP code on failure. */
    private static String jf(Context c, String method, String path, String body) throws Exception {
        String token = JellyfinLibraryClient.adminToken(c);
        HttpURLConnection conn = (HttpURLConnection) new URL(JF + path).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(20000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("X-Emby-Token", token);
        conn.setRequestProperty("Accept", "application/json");
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = conn.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        try {
            int code = conn.getResponseCode();
            if (code >= 400) throw new Exception("Jellyfin HTTP " + code + " (" + method + " " + path.replaceAll("[0-9a-fA-F]{8}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{12}", "…") + ")");
            InputStream in = conn.getInputStream();
            return in == null ? "" : new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    /** "Active", another status Jellyfin reports, "NotLoaded" when it is not in Jellyfin's list, null when Jellyfin cannot be asked. */
    private static volatile String lastCallError;

    /** Why the last call to Jellyfin failed (shown when its state cannot be read). */
    public static String lastCallError() { return lastCallError; }

    public static String loadedStatus(Context c) {
        try {
            JSONArray arr = new JSONArray(jf(c, "GET", "/Plugins", null));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.getJSONObject(i);
                if (NAME.equals(p.optString("Name"))) return p.optString("Status", "Active");
            }
            return "NotLoaded";
        } catch (Throwable t) {
            lastCallError = String.valueOf(t.getMessage());
            return null;
        }
    }

    /** The Jellyfin user linked to Trakt: the first administrator (the same one the Stremio addon marks as watched). Never the unified app account. */
    public static String userId(Context c, String preferredName) throws Exception {
        JSONArray users = new JSONArray(jf(c, "GET", "/Users", null));
        String first = null, admin = null;
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.getJSONObject(i);
            if (first == null) first = u.optString("Id");
            if (preferredName != null && preferredName.equalsIgnoreCase(u.optString("Name"))) return u.optString("Id");
            JSONObject pol = u.optJSONObject("Policy");
            if (admin == null && pol != null && pol.optBoolean("IsAdministrator")) admin = u.optString("Id");
        }
        String id = admin != null ? admin : first;
        if (id == null || id.isEmpty()) throw new Exception("No Jellyfin user");
        return id;
    }

    private static String norm(String guid) { return guid == null ? "" : guid.replace("-", "").toLowerCase(java.util.Locale.ROOT); }

    private static JSONObject config(Context c) throws Exception {
        return new JSONObject(jf(c, "GET", "/Plugins/" + GUID + "/Configuration", null));
    }

    private static JSONObject userEntry(JSONObject cfg, String userId) {
        JSONArray us = cfg.optJSONArray("TraktUsers");
        if (us == null) return null;
        for (int i = 0; i < us.length(); i++) {
            JSONObject u = us.optJSONObject(i);
            if (u != null && norm(u.optString("LinkedMbUserId")).equals(norm(userId))) return u;
        }
        return null;
    }

    /** True when {@code userId} is linked to a Trakt account. Blocking; false when it cannot be told. */
    public static boolean isLinked(Context c, String userId) {
        try {
            JSONObject u = userEntry(config(c), userId);
            return u != null && !u.optString("AccessToken", "").isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Reads a per-user switch of the plugin ("SkipUnwatchedImportFromTrakt", ...), or {@code def}. */
    public static boolean getOption(Context c, String userId, String key, boolean def) {
        try {
            JSONObject u = userEntry(config(c), userId);
            return u == null ? def : u.optBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static String setOption(Context c, String userId, String key, boolean value) {
        try {
            JSONObject cfg = config(c);
            JSONObject u = userEntry(cfg, userId);
            if (u == null) return "Connect to Trakt first.";
            u.put(key, value);
            jf(c, "POST", "/Plugins/" + GUID + "/Configuration", cfg.toString());
            return null;
        } catch (Throwable t) {
            return "Could not save: " + t.getMessage();
        }
    }

    /** Forgets the Trakt login of {@code userId} (the plugin stays installed). */
    public static String disconnect(Context c, String userId) {
        try {
            JSONObject cfg = config(c);
            JSONArray us = cfg.optJSONArray("TraktUsers");
            JSONArray keep = new JSONArray();
            if (us != null) {
                for (int i = 0; i < us.length(); i++) {
                    JSONObject u = us.optJSONObject(i);
                    if (u != null && !norm(u.optString("LinkedMbUserId")).equals(norm(userId))) keep.put(u);
                }
            }
            cfg.put("TraktUsers", keep);
            jf(c, "POST", "/Plugins/" + GUID + "/Configuration", cfg.toString());
            return null;
        } catch (Throwable t) {
            return "Could not disconnect: " + t.getMessage();
        }
    }

    /** What the user must do to link the account: open {@code url} and type {@code code}. */
    public static final class DeviceCode {
        public String code = "", url = "https://trakt.tv/activate";
        public int expiresIn = 600, interval = 5;
    }

    /** Starts the Trakt device login for {@code userId}. Blocking. */
    public static DeviceCode startLogin(Context c, String userId) throws Exception {
        JSONObject o = new JSONObject(jf(c, "POST", "/Trakt/Users/" + userId + "/Authorize", ""));
        DeviceCode d = new DeviceCode();
        d.code = first(o, "user_code", "userCode", "UserCode");
        String u = first(o, "verification_url", "verificationUrl", "VerificationUrl");
        if (!u.isEmpty()) d.url = u;
        d.expiresIn = Math.max(60, o.optInt("expires_in", o.optInt("expiresIn", o.optInt("ExpiresIn", 600))));
        d.interval = Math.max(3, o.optInt("interval", o.optInt("Interval", 5)));
        if (d.code.isEmpty()) throw new Exception("Trakt did not give a code");
        return d;
    }

    private static String first(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    /** True once the user typed the code on Trakt and Jellyfin has the account. Blocking. */
    public static boolean pollLogin(Context c, String userId) {
        try {
            String r = jf(c, "GET", "/Trakt/Users/" + userId + "/PollAuthorizationStatus", null).trim();
            if (r.startsWith("{")) {
                JSONObject o = new JSONObject(r);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) { String k = it.next(); if (o.opt(k) instanceof Boolean) return o.getBoolean(k); }
                return isLinked(c, userId);
            }
            return r.equalsIgnoreCase("true") || isLinked(c, userId);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Runs Jellyfin's Trakt scheduled tasks (import, then export). Returns how many were started. */
    public static int syncNow(Context c) {
        int started = 0;
        try {
            JSONArray tasks = new JSONArray(jf(c, "GET", "/ScheduledTasks", null));
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject t = tasks.getJSONObject(i);
                if (!"Trakt".equalsIgnoreCase(t.optString("Category"))) continue;
                try {
                    jf(c, "POST", "/ScheduledTasks/Running/" + t.optString("Id"), "");
                    started++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncNow: " + t.getMessage());
        }
        return started;
    }

    /** Restarts Jellyfin the way its own dashboard does (the app's supervisor starts it again). */
    public static String restartJellyfin(Context c) {
        try {
            jf(c, "POST", "/System/Restart", "");
            prefs(c).edit().putBoolean("restart", false).apply();
            return null;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    /** Address of the plugin's own settings page inside Jellyfin's web interface. Blocking. */
    public static String webPageUrl(Context c) {
        String name = NAME;
        try {
            JSONArray pages = new JSONArray(jf(c, "GET", "/web/ConfigurationPages", null));
            for (int i = 0; i < pages.length(); i++) {
                JSONObject p = pages.getJSONObject(i);
                if (norm(GUID).equals(norm(p.optString("PluginId"))) && !p.optString("Name").isEmpty()) { name = p.optString("Name"); break; }
            }
        } catch (Throwable ignored) {}
        return JF + "/web/index.html#!/configurationpage?name=" + name.replace(" ", "%20");
    }

    /** Jellyfin's own "counts as watched after" share of a title (percent), or -1. Blocking. */
    public static int getJellyfinWatchedPct(Context c) {
        try {
            return new JSONObject(jf(c, "GET", "/System/Configuration", null)).optInt("MaxResumePct", -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String setJellyfinWatchedPct(Context c, int pct) {
        try {
            JSONObject cfg = new JSONObject(jf(c, "GET", "/System/Configuration", null));
            cfg.put("MaxResumePct", pct);
            jf(c, "POST", "/System/Configuration", cfg.toString());
            return null;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }
}
