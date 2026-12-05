package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;

import com.jellyarr.app.MediaStorageManager;

import java.io.File;
import java.util.Locale;
import java.util.Map;

/**
 * Settings of the Navidrome music server (Settings > Navidrome). They are handed to the process as ND_* environment
 * variables on every start, so a change applies after the service is restarted. Navidrome keeps its own users and
 * database under its data folder; nothing secret is stored here.
 */
public final class NavidromePrefs {

    public static final int PORT = 4533;
    /** Version shown before the real one is known, and the download used when GitHub's API cannot be reached. */
    public static final String PINNED_VERSION = "0.58.0";

    private static final String PREFS = "jellyarr_navidrome";
    private static final String K_MUSIC = "music_folder";
    private static final String K_SCAN = "scan_schedule";
    private static final String K_LOG = "log_level";
    private static final String K_SESSION_H = "session_hours";
    private static final String K_TRANSCODING = "transcoding_config";
    private static final String K_SHARING = "sharing";
    private static final String K_EXTERNAL = "external_services";
    private static final String K_LAN = "lan_access";
    private static final String K_LANG = "language";
    private static final String K_VERSION = "installed_version";

    public static final String[] LOG_LEVELS = {"error", "warn", "info", "debug"};
    /** Label shown in the page, value passed to Navidrome (a cron-like schedule; "0" turns scanning off). */
    public static final String[][] SCAN_CHOICES = {
            {"Every hour", "@every 1h"},
            {"Every 6 hours", "@every 6h"},
            {"Every day", "@every 24h"},
            {"Never (scan by hand)", "0"}
    };

    private NavidromePrefs() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static File defaultMusicFolder(Context c) {
        return MediaStorageManager.getInstance(c).getMusicDir();
    }

    public static String getMusicFolder(Context c) {
        String v = p(c).getString(K_MUSIC, "");
        return v == null || v.trim().isEmpty() ? defaultMusicFolder(c).getAbsolutePath() : v.trim();
    }

    /** Returns false (and keeps the old value) when the path is not an absolute folder that can be created. */
    public static boolean setMusicFolder(Context c, String path) {
        String v = path == null ? "" : path.trim();
        if (v.isEmpty()) { p(c).edit().remove(K_MUSIC).apply(); return true; }
        if (!v.startsWith("/") || v.contains("..")) return false;
        File f = new File(v);
        if (!f.isDirectory() && !f.mkdirs()) return false;
        p(c).edit().putString(K_MUSIC, f.getAbsolutePath()).apply();
        return true;
    }

    public static String getScanSchedule(Context c) { return p(c).getString(K_SCAN, SCAN_CHOICES[0][1]); }
    public static void setScanSchedule(Context c, String v) { p(c).edit().putString(K_SCAN, v).apply(); }

    public static String getLogLevel(Context c) { return p(c).getString(K_LOG, "info"); }
    public static void setLogLevel(Context c, String v) { p(c).edit().putString(K_LOG, v).apply(); }

    public static int getSessionHours(Context c) { return p(c).getInt(K_SESSION_H, 24 * 30); }
    public static void setSessionHours(Context c, int h) {
        p(c).edit().putInt(K_SESSION_H, Math.max(1, Math.min(24 * 365, h))).apply();
    }

    /** Lets admins edit transcoding commands in the web UI. Off by default: it runs shell commands. */
    public static boolean isTranscodingConfig(Context c) { return p(c).getBoolean(K_TRANSCODING, false); }
    public static void setTranscodingConfig(Context c, boolean v) { p(c).edit().putBoolean(K_TRANSCODING, v).apply(); }

    public static boolean isSharing(Context c) { return p(c).getBoolean(K_SHARING, false); }
    public static void setSharing(Context c, boolean v) { p(c).edit().putBoolean(K_SHARING, v).apply(); }

    /** Cover art and biographies from the internet. Off by default (the home-network-only rule of the app). */
    public static boolean isExternalServices(Context c) { return p(c).getBoolean(K_EXTERNAL, false); }
    public static void setExternalServices(Context c, boolean v) { p(c).edit().putBoolean(K_EXTERNAL, v).apply(); }

    /** True: listen on every address (Wi-Fi players). False: this phone only. */
    public static boolean isLanAccess(Context c) { return p(c).getBoolean(K_LAN, true); }
    public static void setLanAccess(Context c, boolean v) { p(c).edit().putBoolean(K_LAN, v).apply(); }

    public static String getLanguage(Context c) {
        String v = p(c).getString(K_LANG, "");
        if (v != null && !v.isEmpty()) return v;
        return "ar".equals(Locale.getDefault().getLanguage()) ? "ar" : "en";
    }
    public static void setLanguage(Context c, String v) { p(c).edit().putString(K_LANG, v).apply(); }

    public static String getInstalledVersion(Context c) { return p(c).getString(K_VERSION, PINNED_VERSION); }
    public static void setInstalledVersion(Context c, String v) { p(c).edit().putString(K_VERSION, v).apply(); }

    /** The ND_* variables for the process. Creates the music and data folders. */
    public static void applyEnv(Context c, Map<String, String> env, File dataDir) {
        File music = new File(getMusicFolder(c));
        if (!dataDir.isDirectory()) dataDir.mkdirs();
        if (!music.isDirectory() && !music.mkdirs()) {
            // shared storage not reachable (no permission, card removed): keep the server alive with a private folder
            music = new File(dataDir, "music");
            music.mkdirs();
        }
        env.put("ND_MUSICFOLDER", music.getAbsolutePath());
        env.put("ND_DATAFOLDER", dataDir.getAbsolutePath());
        env.put("ND_PORT", String.valueOf(PORT));
        env.put("ND_ADDRESS", isLanAccess(c) ? "0.0.0.0" : "127.0.0.1");
        // the key changed name in newer versions; the old one is still read by older ones
        env.put("ND_SCANSCHEDULE", getScanSchedule(c));
        env.put("ND_SCANNER_SCHEDULE", getScanSchedule(c));
        env.put("ND_LOGLEVEL", getLogLevel(c));
        env.put("ND_SESSIONTIMEOUT", getSessionHours(c) + "h");
        env.put("ND_ENABLETRANSCODINGCONFIG", String.valueOf(isTranscodingConfig(c)));
        env.put("ND_ENABLESHARING", String.valueOf(isSharing(c)));
        env.put("ND_ENABLEEXTERNALSERVICES", String.valueOf(isExternalServices(c)));
        env.put("ND_DEFAULTLANGUAGE", getLanguage(c));
        env.put("ND_ENABLEINSIGHTSCOLLECTOR", "false");
    }
}
