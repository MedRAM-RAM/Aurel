package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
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
import java.util.regex.Pattern;

/**
 * Part of the automatic account / stack sync: one set of folders shared by every service.
 *
 * <ul>
 *   <li>Folders: Downloads/radarr and Downloads/sonarr (where Transmission downloads for Radarr / Sonarr),
 *       Movies and TV (the libraries).</li>
 *   <li>Radarr / Sonarr: the library folder is a root folder, and the Transmission download client points at
 *       the matching download folder (corrected when it points elsewhere, not only when it is empty).</li>
 *   <li>Jellyfin: the same Movies / TV folders are libraries (added to an existing library of that type, or a new
 *       library is created).</li>
 *   <li>Jellyfin API keys "Radarr" and "Sonarr" are created and each service gets an "Emby / Jellyfin"
 *       connection with its key, so every import or rename refreshes the Jellyfin library.</li>
 *   <li>{@link #importCompleted}: a finished torrent that Radarr / Sonarr did not import themselves (added by hand
 *       in Transmission, or missed) is handed to them with DownloadedMoviesScan / DownloadedEpisodesScan, so the
 *       file lands in the Movies / TV folder that Jellyfin shows.</li>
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
    private static final int MAX_TRIES = 3;
    /** Radarr / Sonarr check their download client about once a minute: give them the first chance. */
    private static final long GRACE_MS = 3L * 60L * 1000L;
    private static final long RETRY_MS = 5L * 60L * 1000L;

    private static final Pattern TV_NAME = Pattern.compile(
            "(?i)(\\bS\\d{1,2}[ ._-]?E\\d{1,3}\\b|\\bS\\d{1,2}\\b|\\bSeason[ ._-]?\\d+|\\b\\d{1,2}x\\d{2}\\b|\\bComplete[ ._-]Series\\b)");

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
        for (File f : new File[]{movies, tv, dlRadarr, dlSonarr}) {
            try { if (!f.exists()) f.mkdirs(); } catch (Throwable ignored) {}
        }
        MediaServiceManager mgr = MediaServiceManager.getInstance(app);

        if (portOpen(RADARR)) {
            String key = mgr.getServiceApiKey("radarr");
            if (key != null && !key.isEmpty()) {
                ensureRootFolder(RADARR, key, movies.getAbsolutePath(), "Radarr", log);
                fixClientDirectory(RADARR, key, "movieDirectory", dlRadarr.getAbsolutePath(), "Radarr", log);
            }
        }
        if (portOpen(SONARR)) {
            String key = mgr.getServiceApiKey("sonarr");
            if (key != null && !key.isEmpty()) {
                ensureRootFolder(SONARR, key, tv.getAbsolutePath(), "Sonarr", log);
                fixClientDirectory(SONARR, key, "tvDirectory", dlSonarr.getAbsolutePath(), "Sonarr", log);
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

    /** Points every Transmission download client at the download folder of this service. */
    private static void fixClientDirectory(int port, String key, String dirField, String dir, String name, StringBuilder log) {
        try {
            JSONArray arr = new JSONArray(http("GET", port, "/api/v3/downloadclient", key, null));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject cl = arr.optJSONObject(i);
                if (cl == null || !"Transmission".equalsIgnoreCase(cl.optString("implementation"))) continue;
                JSONArray fields = cl.optJSONArray("fields");
                if (fields == null) continue;
                boolean seen = false, change = false;
                for (int j = 0; j < fields.length(); j++) {
                    JSONObject f = fields.optJSONObject(j);
                    if (f == null || !dirField.equalsIgnoreCase(f.optString("name"))) continue;
                    seen = true;
                    if (!norm(f.optString("value", "")).equalsIgnoreCase(norm(dir))) {
                        f.put("value", dir);
                        change = true;
                    }
                }
                if (!seen) {
                    fields.put(new JSONObject().put("name", dirField).put("value", dir));
                    change = true;
                }
                if (!change) continue;
                http("PUT", port, "/api/v3/downloadclient/" + cl.optInt("id") + "?forceSave=true", key, cl.toString());
                append(log, "[OK] " + name + ": Transmission downloads to " + dir);
            }
        } catch (Throwable t) {
            append(log, "[WARN] " + name + " download client folder: " + t.getMessage());
        }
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

    // ------------------------------------------------------------------ completed downloads -> library

    /**
     * One pass over Transmission. A finished torrent that Radarr / Sonarr are not handling and have not imported is
     * handed to the right service, which moves (or hard-links) it into Movies / TV. Each torrent is tried at most
     * {@link #MAX_TRIES} times; a confirmed import refreshes the Jellyfin library.
     */
    public static synchronized void importCompleted(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!portOpen(9091)) return;
        boolean radarrUp = portOpen(RADARR), sonarrUp = portOpen(SONARR);
        if (!radarrUp && !sonarrUp) return;
        MediaStorageManager sm = MediaStorageManager.getInstance(app);
        MediaServiceManager mgr = MediaServiceManager.getInstance(app);
        if (sm == null || mgr == null) return;
        String radarrKey = radarrUp ? mgr.getServiceApiKey("radarr") : null;
        String sonarrKey = sonarrUp ? mgr.getServiceApiKey("sonarr") : null;

        JSONArray torrents;
        try {
            torrents = TransmissionApi.get(app).torrentGet(new String[]{
                    "id", "name", "hashString", "downloadDir", "percentDone", "leftUntilDone", "error", "doneDate"}, null);
        } catch (Throwable t) {
            return;
        }
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> done = new HashSet<>(sp.getStringSet("done", new HashSet<>()));
        Set<String> present = new HashSet<>();
        Set<String> radarrQueue = null, sonarrQueue = null;
        String dlRadarr = sm.getRadarrDownloadsDir().getAbsolutePath();
        String dlSonarr = sm.getSonarrDownloadsDir().getAbsolutePath();
        long now = System.currentTimeMillis();
        boolean imported = false;
        SharedPreferences.Editor ed = sp.edit();

        for (int i = 0; i < torrents.length(); i++) {
            JSONObject t = torrents.optJSONObject(i);
            if (t == null) continue;
            String hash = t.optString("hashString", "").toUpperCase(Locale.ROOT);
            if (hash.isEmpty()) continue;
            present.add(hash);
            if (done.contains(hash)) continue;
            if (t.optDouble("percentDone", 0) < 1.0 || t.optLong("leftUntilDone", 1) != 0) continue;
            if (t.optInt("error", 0) == 3) continue; // local error: the data is not readable
            long doneMs = t.optLong("doneDate", 0) * 1000L;
            if (doneMs > 0 && now - doneMs < GRACE_MS) continue;

            String dir = t.optString("downloadDir", "");
            String name = t.optString("name", "");
            boolean tvShow;
            if (covers(dlSonarr, dir)) tvShow = true;
            else if (covers(dlRadarr, dir)) tvShow = false;
            else tvShow = TV_NAME.matcher(name).find();
            int port = tvShow ? SONARR : RADARR;
            String key = tvShow ? sonarrKey : radarrKey;
            if (key == null || key.isEmpty()) continue;

            // Already imported by the service itself (its own completed-download handling)?
            if (wasImported(port, key, hash)) {
                done.add(hash);
                ed.remove("try_" + hash).remove("at_" + hash);
                imported = true;
                continue;
            }
            // Still tracked in the service's queue: it imports on its own.
            if (tvShow) {
                if (sonarrQueue == null) sonarrQueue = queueIds(SONARR, key);
                if (sonarrQueue.contains(hash)) continue;
            } else {
                if (radarrQueue == null) radarrQueue = queueIds(RADARR, key);
                if (radarrQueue.contains(hash)) continue;
            }

            int tries = sp.getInt("try_" + hash, 0);
            if (tries >= MAX_TRIES) {
                done.add(hash); // gave up: the service could not match it (unknown movie / series)
                ed.remove("try_" + hash).remove("at_" + hash);
                Log.i(TAG, "No import after " + MAX_TRIES + " tries: " + name);
                continue;
            }
            if (now - sp.getLong("at_" + hash, 0) < RETRY_MS) continue;

            String path = new File(dir, name).getAbsolutePath();
            try {
                JSONObject cmd = new JSONObject()
                        .put("name", tvShow ? "DownloadedEpisodesScan" : "DownloadedMoviesScan")
                        .put("path", path)
                        .put("downloadClientId", hash)
                        .put("importMode", "Auto");
                http("POST", port, "/api/v3/command", key, cmd.toString());
                Log.i(TAG, (tvShow ? "Sonarr" : "Radarr") + " asked to import: " + name);
            } catch (Throwable e) {
                Log.w(TAG, "import request failed for " + name + ": " + e.getMessage());
            }
            ed.putInt("try_" + hash, tries + 1).putLong("at_" + hash, now);
        }

        // Forget torrents that are gone from Transmission, so the set stays small.
        done.retainAll(present);
        ed.putStringSet("done", done).apply();

        if (imported && portOpen(JELLYFIN)) {
            try { JellyfinLibraryClient.refreshLibraries(app); } catch (Throwable ignored) {}
        }
    }

    private static boolean wasImported(int port, String key, String hash) {
        try {
            String r = http("GET", port, "/api/v3/history?page=1&pageSize=20&downloadId=" + hash, key, null);
            String t = r.trim();
            JSONArray recs = t.startsWith("[") ? new JSONArray(t) : new JSONObject(t).optJSONArray("records");
            if (recs == null) return false;
            for (int i = 0; i < recs.length(); i++) {
                JSONObject h = recs.optJSONObject(i);
                if (h == null || !hash.equalsIgnoreCase(h.optString("downloadId", ""))) continue;
                String ev = h.optString("eventType", "");
                if ("downloadFolderImported".equalsIgnoreCase(ev) || "movieFileImported".equalsIgnoreCase(ev)
                        || "episodeFileImported".equalsIgnoreCase(ev)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Set<String> queueIds(int port, String key) {
        Set<String> out = new HashSet<>();
        try {
            JSONObject q = new JSONObject(http("GET", port, "/api/v3/queue?page=1&pageSize=200", key, null));
            JSONArray recs = q.optJSONArray("records");
            if (recs != null) {
                for (int i = 0; i < recs.length(); i++) {
                    JSONObject r = recs.optJSONObject(i);
                    if (r != null) out.add(r.optString("downloadId", "").toUpperCase(Locale.ROOT));
                }
            }
        } catch (Throwable ignored) {}
        return out;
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
