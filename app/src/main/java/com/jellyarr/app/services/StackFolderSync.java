package com.jellyarr.app.services;

import android.content.Context;
import android.util.Log;

import com.jellyarr.app.MediaStorageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Part of the automatic account / stack sync: one set of folders shared by every service.
 *
 * <ul>
 *   <li>Folders: Downloads/radarr and Downloads/sonarr (where Transmission downloads for Radarr / Sonarr),
 *       Movies and TV (the libraries).</li>
 *   <li>Radarr / Sonarr: the library folder is a root folder, and the Transmission download client uses the
 *       Transmission download folder with category "radarr" / "sonarr" (= Downloads/radarr, Downloads/sonarr),
 *       corrected when it points elsewhere.</li>
 *   <li>Jellyfin: the same Movies / TV folders are libraries (added to an existing library of that type, or a new
 *       library is created).</li>
 *   <li>Jellyfin API keys "Radarr" and "Sonarr" are created and each service gets an "Emby / Jellyfin"
 *       connection with its key, so every import or rename refreshes the Jellyfin library.</li>
 *   <li>Moving is done by Radarr / Sonarr themselves, never by the app: completed download handling is on, and
 *       they rename and move each finished download from their Transmission category folder into their root
 *       folder (renaming on). Torrents saved by hand in Downloads/radarr or Downloads/sonarr are picked up too,
 *       because Radarr / Sonarr import non-grabbed downloads that sit in their category.</li>
 * </ul>
 *
 * API keys travel only in headers and request bodies, never in a URL or a log line.
 */
public final class StackFolderSync {

    private static final String TAG = "StackFolderSync";
    private static final String PREFS = "stack_folder_sync";
    private static final int RADARR = 7878;
    private static final int SONARR = 8989;
    private static final int JELLYFIN = 8096;

    private StackFolderSync() {}

    // ------------------------------------------------------------------ folders + links

    /** Blocking. Safe to call often: every step checks first and only changes what is missing or wrong. */
    public static synchronized void syncFolders(Context ctx, StringBuilder log) {
        Context app = ctx.getApplicationContext();
        MediaStorageManager sm = MediaStorageManager.getInstance(app);
        if (sm == null) return;
        File movies = sm.getMoviesDir();
        File tv = sm.getTvDir();
        File dlRadarr = sm.getRadarrDownloadsDir();
        File dlSonarr = sm.getSonarrDownloadsDir();
        // Transmission's download folder; the category becomes a sub-folder of it (Downloads/radarr, Downloads/sonarr).
        String downloads = sm.getTransmissionDownloadsDir().getAbsolutePath();
        for (File f : new File[]{movies, tv, dlRadarr, dlSonarr}) {
            try { if (!f.exists()) f.mkdirs(); } catch (Throwable ignored) {}
        }
        MediaServiceManager mgr = MediaServiceManager.getInstance(app);

        if (portOpen(RADARR)) {
            String key = mgr.getServiceApiKey("radarr");
            if (key != null && !key.isEmpty()) {
                ensureRootFolder(RADARR, key, movies.getAbsolutePath(), "Radarr", log);
                fixClient(RADARR, key, "movie", downloads, "radarr", "Radarr", log);
                letServiceImport(RADARR, key, "renameMovies", "Radarr", log);
            }
        }
        if (portOpen(SONARR)) {
            String key = mgr.getServiceApiKey("sonarr");
            if (key != null && !key.isEmpty()) {
                ensureRootFolder(SONARR, key, tv.getAbsolutePath(), "Sonarr", log);
                fixClient(SONARR, key, "tv", downloads, "sonarr", "Sonarr", log);
                letServiceImport(SONARR, key, "renameEpisodes", "Sonarr", log);
            }
        }
        if (portOpen(JELLYFIN)) {
            boolean changed = false;
            changed |= ensureJellyfinLibrary(app, "Movies", "movies", movies.getAbsolutePath(), log);
            changed |= ensureJellyfinLibrary(app, "TV Shows", "tvshows", tv.getAbsolutePath(), log);
            if (changed) {
                try { JellyfinLibraryClient.refreshLibraries(app); } catch (Throwable ignored) {}
            }
            if (portOpen(RADARR)) linkToJellyfin(app, mgr, "radarr", RADARR, "Radarr", log);
            if (portOpen(SONARR)) linkToJellyfin(app, mgr, "sonarr", SONARR, "Sonarr", log);
        }
    }

    private static String norm(String p) {
        if (p == null) return "";
        String s = p.trim().replace('\\', '/');
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** True when {@code folder} is {@code root} or inside it. */
    private static boolean covers(String root, String folder) {
        String r = norm(root), f = norm(folder);
        if (r.isEmpty() || f.isEmpty()) return false;
        return f.equalsIgnoreCase(r) || f.toLowerCase(Locale.ROOT).startsWith(r.toLowerCase(Locale.ROOT) + "/");
    }

    private static void ensureRootFolder(int port, String key, String path, String name, StringBuilder log) {
        try {
            JSONArray roots = new JSONArray(http("GET", port, "/api/v3/rootfolder", key, null));
            for (int i = 0; i < roots.length(); i++) {
                JSONObject r = roots.optJSONObject(i);
                if (r != null && norm(r.optString("path")).equalsIgnoreCase(norm(path))) return;
            }
            http("POST", port, "/api/v3/rootfolder", key, new JSONObject().put("path", path).toString());
            append(log, "[OK] " + name + " root folder linked -> " + path);
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " root folder: " + t.getMessage());
        }
    }

    /**
     * Every Transmission download client of this service: directory = Transmission's download folder, category =
     * "radarr" / "sonarr" (a sub-folder for Transmission), remove completed downloads after import. With a category,
     * Radarr / Sonarr also import finished torrents they did not grab themselves when they sit in that folder.
     */
    private static void fixClient(int port, String key, String prefix, String dir, String category, String name, StringBuilder log) {
        try {
            JSONArray arr = new JSONArray(http("GET", port, "/api/v3/downloadclient", key, null));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject cl = arr.optJSONObject(i);
                if (cl == null || !"Transmission".equalsIgnoreCase(cl.optString("implementation"))) continue;
                boolean change = false;
                if (!norm(fieldValue(cl, prefix + "Directory")).equalsIgnoreCase(norm(dir))) {
                    setField(cl, prefix + "Directory", dir);
                    change = true;
                }
                change |= setField(cl, prefix + "Category", category);
                if (!cl.optBoolean("enable", true)) { cl.put("enable", true); change = true; }
                if (!cl.optBoolean("removeCompletedDownloads", false)) { cl.put("removeCompletedDownloads", true); change = true; }
                if (!change) continue;
                http("PUT", port, "/api/v3/downloadclient/" + cl.optInt("id") + "?forceSave=true", key, cl.toString());
                append(log, "[OK] " + name + ": Transmission downloads to " + dir + "/" + category);
            }
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " download client folder: " + t.getMessage());
        }
    }

    /** Completed download handling and renaming on: the service itself renames and moves finished downloads. */
    private static void letServiceImport(int port, String key, String renameField, String name, StringBuilder log) {
        try {
            JSONObject dc = new JSONObject(http("GET", port, "/api/v3/config/downloadclient", key, null));
            boolean change = false;
            // hard links do not work on phone storage: always a plain copy
            if (dc.optBoolean("copyUsingHardlinks", false)) { dc.put("copyUsingHardlinks", false); change = true; }
            if (!dc.optBoolean("enableCompletedDownloadHandling", false)) { dc.put("enableCompletedDownloadHandling", true); change = true; }
            if (dc.has("autoRedownloadFailed") && !dc.optBoolean("autoRedownloadFailed", false)) { dc.put("autoRedownloadFailed", true); change = true; }
            if (change) {
                http("PUT", port, "/api/v3/config/downloadclient/" + dc.optInt("id", 1), key, dc.toString());
                append(log, "[OK] " + name + ": completed download handling on (it imports finished downloads itself)");
            }
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " completed download handling: " + t.getMessage());
        }
        try {
            JSONObject nc = new JSONObject(http("GET", port, "/api/v3/config/naming", key, null));
            if (!nc.optBoolean(renameField, false)) {
                nc.put(renameField, true);
                http("PUT", port, "/api/v3/config/naming/" + nc.optInt("id", 1), key, nc.toString());
                append(log, "[OK] " + name + ": renaming on import enabled");
            }
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " naming: " + t.getMessage());
        }
    }

    /**
     * Asks Radarr / Sonarr to rescan their library after files were deleted outside them (library auto-delete), so
     * they notice the missing files and, with "unmonitor deleted", do not download them again.
     */
    public static void rescanAfterDelete(Context ctx, boolean movies, boolean episodes) {
        MediaServiceManager mgr = MediaServiceManager.getInstance(ctx.getApplicationContext());
        if (mgr == null) return;
        try {
            if (movies && portOpen(RADARR)) {
                String k = mgr.getServiceApiKey("radarr");
                if (k != null) http("POST", RADARR, "/api/v3/command", k, "{\"name\":\"RescanMovie\"}");
            }
        } catch (Throwable t) { Log.w(TAG, "Radarr rescan: " + t.getMessage()); }
        try {
            if (episodes && portOpen(SONARR)) {
                String k = mgr.getServiceApiKey("sonarr");
                if (k != null) http("POST", SONARR, "/api/v3/command", k, "{\"name\":\"RescanSeries\"}");
            }
        } catch (Throwable t) { Log.w(TAG, "Sonarr rescan: " + t.getMessage()); }
    }

    /** Returns true when a library was created or a folder added. */
    private static boolean ensureJellyfinLibrary(Context app, String name, String type, String path, StringBuilder log) {
        try {
            JSONArray libs = JellyfinLibraryClient.virtualFolders(app);
            JSONObject sameType = null;
            Set<String> names = new HashSet<>();
            for (int i = 0; i < libs.length(); i++) {
                JSONObject lib = libs.optJSONObject(i);
                if (lib == null) continue;
                names.add(lib.optString("Name", "").toLowerCase(Locale.ROOT));
                JSONArray locs = lib.optJSONArray("Locations");
                if (locs != null) {
                    for (int j = 0; j < locs.length(); j++) {
                        if (covers(locs.optString(j), path)) return false; // already shown by Jellyfin
                    }
                }
                if (sameType == null && type.equalsIgnoreCase(lib.optString("CollectionType", ""))) sameType = lib;
            }
            if (sameType != null) {
                JellyfinLibraryClient.addLibraryPath(app, sameType.optString("Name"), path);
                append(log, "[OK] Jellyfin library '" + sameType.optString("Name") + "' now includes " + path);
                return true;
            }
            String libName = names.contains(name.toLowerCase(Locale.ROOT)) ? name + " (Jellyarr)" : name;
            JellyfinLibraryClient.createLibrary(app, libName, type, path);
            append(log, "[OK] Jellyfin library '" + libName + "' created -> " + path);
            return true;
        } catch (Throwable t) {
            append(log, "[WARN] Jellyfin library " + name + ": " + t.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------ Radarr / Sonarr -> Jellyfin (API key)

    /**
     * Creates (or reuses) a Jellyfin API key named after the service and registers an "Emby / Jellyfin" connection
     * in the service with it, so Jellyfin refreshes its library after each import, upgrade, rename or delete.
     */
    private static void linkToJellyfin(Context app, MediaServiceManager mgr, String id, int port, String name, StringBuilder log) {
        try {
            String arrKey = mgr.getServiceApiKey(id);
            if (arrKey == null || arrKey.isEmpty()) return;
            String jfKey = JellyfinLibraryClient.ensureApiKey(app, name);

            JSONArray existing = new JSONArray(http("GET", port, "/api/v3/notification", arrKey, null));
            JSONObject current = null;
            for (int i = 0; i < existing.length(); i++) {
                JSONObject n = existing.optJSONObject(i);
                if (n == null || !"MediaBrowser".equalsIgnoreCase(n.optString("implementation"))) continue;
                String host = fieldValue(n, "host");
                if (host.isEmpty() || "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)) {
                    current = n;
                    break;
                }
            }
            if (current != null) {
                boolean change = setField(current, "host", "127.0.0.1")
                        | setField(current, "port", JELLYFIN)
                        | setField(current, "useSsl", false)
                        | setField(current, "apiKey", jfKey)
                        | setField(current, "updateLibrary", true)
                        | enableEvents(current);
                if (change) {
                    http("PUT", port, "/api/v3/notification/" + current.optInt("id") + "?forceSave=true", arrKey, current.toString());
                    append(log, "[OK] " + name + " -> Jellyfin connection updated (API key '" + name + "')");
                } else {
                    append(log, "[OK] " + name + " -> Jellyfin connection verified");
                }
                return;
            }

            JSONArray schema = new JSONArray(http("GET", port, "/api/v3/notification/schema", arrKey, null));
            JSONObject n = null;
            for (int i = 0; i < schema.length(); i++) {
                JSONObject s = schema.optJSONObject(i);
                if (s != null && "MediaBrowser".equalsIgnoreCase(s.optString("implementation"))) { n = s; break; }
            }
            if (n == null) {
                append(log, "[WARN] " + name + " has no Emby / Jellyfin connection type");
                return;
            }
            n.remove("id");
            n.put("name", "Jellyfin");
            n.put("tags", new JSONArray());
            setField(n, "host", "127.0.0.1");
            setField(n, "port", JELLYFIN);
            setField(n, "useSsl", false);
            setField(n, "apiKey", jfKey);
            setField(n, "notify", false);
            setField(n, "updateLibrary", true);
            enableEvents(n);
            http("POST", port, "/api/v3/notification?forceSave=true", arrKey, n.toString());
            append(log, "[OK] " + name + " linked to Jellyfin (API key '" + name + "' created in Jellyfin)");
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " -> Jellyfin link: " + t.getMessage());
        }
    }

    private static final String[] EVENTS = {
            "onDownload", "onUpgrade", "onRename", "onImportComplete",
            "onMovieDelete", "onMovieFileDelete", "onMovieFileDeleteForUpgrade",
            "onSeriesDelete", "onEpisodeFileDelete", "onEpisodeFileDeleteForUpgrade"
    };

    /** Turns on the library-changing events the connection supports. */
    private static boolean enableEvents(JSONObject n) throws Exception {
        boolean change = false;
        for (String ev : EVENTS) {
            String sup = "supports" + Character.toUpperCase(ev.charAt(0)) + ev.substring(1);
            if (!n.has(ev)) continue;
            if (n.has(sup) && !n.optBoolean(sup, true)) continue;
            if (!n.optBoolean(ev, false)) {
                n.put(ev, true);
                change = true;
            }
        }
        return change;
    }

    private static String fieldValue(JSONObject n, String field) {
        JSONArray fields = n.optJSONArray("fields");
        if (fields == null) return "";
        for (int i = 0; i < fields.length(); i++) {
            JSONObject f = fields.optJSONObject(i);
            if (f != null && field.equalsIgnoreCase(f.optString("name"))) return f.optString("value", "");
        }
        return "";
    }

    /** Sets a field value; returns true when it changed. */
    private static boolean setField(JSONObject n, String field, Object value) throws Exception {
        JSONArray fields = n.optJSONArray("fields");
        if (fields == null) {
            fields = new JSONArray();
            n.put("fields", fields);
        }
        for (int i = 0; i < fields.length(); i++) {
            JSONObject f = fields.optJSONObject(i);
            if (f == null || !field.equalsIgnoreCase(f.optString("name"))) continue;
            Object old = f.opt("value");
            if (old != null && String.valueOf(old).equals(String.valueOf(value))) return false;
            f.put("value", value);
            return true;
        }
        fields.put(new JSONObject().put("name", field).put("value", value));
        return true;
    }

    // ------------------------------------------------------------------ http

    private static void append(StringBuilder log, String line) {
        if (log != null) log.append(line).append('\n');
        Log.i(TAG, line);
    }

    private static boolean portOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 700);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Local *arr call; the key goes in the X-Api-Key header only. */
    private static String http(String method, int port, String path, String apiKey, String body) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(20000);
            c.setRequestMethod(method);
            c.setRequestProperty("X-Api-Key", apiKey);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = br.readLine()) != null) sb.append(l);
                }
            }
            if (code >= 400) {
                String msg = sb.length() > 160 ? sb.substring(0, 160) : sb.toString();
                throw new Exception("HTTP " + code + " at " + path.replaceAll("\\?.*", "") + (msg.isEmpty() ? "" : ": " + msg));
            }
            return sb.toString();
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
