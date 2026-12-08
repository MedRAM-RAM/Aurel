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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Watched history between Jellyfin and Trakt, run by the app.
 *
 * <ul>
 * <li>To Trakt, every minute: titles Jellyfin marks as played (in Jellyfin, or by the Stremio / Nuvio addon, which marks
 * them for the same user) are added to the Trakt history.</li>
 * <li>From Trakt, every 10 minutes when Trakt says something changed: titles watched elsewhere and present in the
 * library are marked as played in Jellyfin.</li>
 * </ul>
 * A local copy of what Trakt knows as watched keeps a play from being sent twice and stops the two directions from
 * feeding each other. The Jellyfin user is the first administrator, the same one the Stremio addon uses.
 */
public final class TraktSync {
    private static final String TAG = "TraktSync";
    private static final String JF = "http://127.0.0.1:8096";
    private static final long PULL_EVERY_MS = 10 * 60_000L;
    private static final Object LOCK = new Object();

    private TraktSync() {}

    private static SharedPreferences prefs(Context c) { return TraktApi.prefs(c); }

    public static boolean isPushEnabled(Context c) { return prefs(c).getBoolean("push", true); }
    public static void setPushEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("push", on).apply(); }
    public static boolean isPullEnabled(Context c) { return prefs(c).getBoolean("pull", true); }
    public static void setPullEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("pull", on).apply(); }

    /** Time of the last finished sync (ms), 0 when none. */
    public static long lastSyncAt(Context c) { return prefs(c).getLong("sync_at", 0); }
    /** One line about the last sync: what was sent / marked, or why it failed. */
    public static String lastResult(Context c) { return prefs(c).getString("sync_result", ""); }

    private static void result(Context c, String text) {
        prefs(c).edit().putLong("sync_at", System.currentTimeMillis()).putString("sync_result", text).apply();
    }

    // ------------------------------------------------------------------ the old Jellyfin plugin

    /** Removes the Jellyfin Trakt plugin that earlier versions installed (only when this app installed it). */
    public static void removeLegacyPlugin(Context c) {
        try {
            SharedPreferences old = c.getApplicationContext().getSharedPreferences("trakt_plugin", Context.MODE_PRIVATE);
            if (old.getAll().isEmpty()) return;
            File[] dirs = new File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/plugins").listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d.isDirectory() && d.getName().startsWith("Trakt_")) JellyfinSubtitlesPlugin.deleteTree(d);
                }
            }
            old.edit().clear().apply();
            Log.i(TAG, "removed the old Jellyfin Trakt plugin");
        } catch (Throwable t) {
            Log.w(TAG, "removeLegacyPlugin: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ keys

    /** Keys for a movie: "m:imdb:tt1", "m:tmdb:2". */
    static List<String> movieKeys(JSONObject ids) {
        List<String> k = new ArrayList<>();
        if (ids == null) return k;
        String imdb = str(ids, "imdb", "Imdb");
        String tmdb = str(ids, "tmdb", "Tmdb");
        if (imdb.startsWith("tt")) k.add("m:imdb:" + imdb);
        if (!tmdb.isEmpty() && !tmdb.equals("0")) k.add("m:tmdb:" + tmdb);
        return k;
    }

    /** Keys for a show: "imdb:tt1", "tvdb:2", "tmdb:3". */
    static List<String> showKeys(JSONObject ids) {
        List<String> k = new ArrayList<>();
        if (ids == null) return k;
        String imdb = str(ids, "imdb", "Imdb");
        String tvdb = str(ids, "tvdb", "Tvdb");
        String tmdb = str(ids, "tmdb", "Tmdb");
        if (imdb.startsWith("tt")) k.add("imdb:" + imdb);
        if (!tvdb.isEmpty() && !tvdb.equals("0")) k.add("tvdb:" + tvdb);
        if (!tmdb.isEmpty() && !tmdb.equals("0")) k.add("tmdb:" + tmdb);
        return k;
    }

    static String episodeKey(String showKey, int season, int episode) {
        return "e:" + showKey + ":" + season + ":" + episode;
    }

    private static String str(JSONObject o, String a, String b) {
        Object v = o.opt(a);
        if (v == null || v == JSONObject.NULL) v = o.opt(b);
        return v == null || v == JSONObject.NULL ? "" : String.valueOf(v).trim();
    }

    /** Every key of Trakt's /sync/watched/movies answer. */
    static Set<String> watchedMovieKeys(JSONArray arr) {
        Set<String> s = new HashSet<>();
        if (arr == null) return s;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i) == null ? null : arr.optJSONObject(i).optJSONObject("movie");
            if (m != null) s.addAll(movieKeys(m.optJSONObject("ids")));
        }
        return s;
    }

    /** Every episode key of Trakt's /sync/watched/shows answer, once per show id kind. */
    static Set<String> watchedEpisodeKeys(JSONArray arr) {
        Set<String> s = new HashSet<>();
        if (arr == null) return s;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            JSONObject show = e.optJSONObject("show");
            JSONArray seasons = e.optJSONArray("seasons");
            if (show == null || seasons == null) continue;
            List<String> keys = showKeys(show.optJSONObject("ids"));
            for (int k = 0; k < seasons.length(); k++) {
                JSONObject se = seasons.optJSONObject(k);
                if (se == null) continue;
                JSONArray eps = se.optJSONArray("episodes");
                if (eps == null) continue;
                for (int j = 0; j < eps.length(); j++) {
                    JSONObject ep = eps.optJSONObject(j);
                    if (ep == null) continue;
                    for (String sk : keys) s.add(episodeKey(sk, se.optInt("number"), ep.optInt("number")));
                }
            }
        }
        return s;
    }

    /** Jellyfin's "2026-12-06T16:48:20.1234567Z" as Trakt's "2026-12-06T16:48:20.000Z"; now when missing. */
    static String traktDate(String jf) {
        if (jf != null && jf.length() >= 19 && jf.charAt(10) == 'T') return jf.substring(0, 19) + ".000Z";
        return iso(System.currentTimeMillis()).substring(0, 19) + ".000Z";
    }

    static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    // ------------------------------------------------------------------ local copy of Trakt's watched list

    private static File knownFile(Context c) { return new File(c.getFilesDir(), "trakt_watched.json"); }

    private static Set<String> loadKnown(Context c) {
        Set<String> s = new HashSet<>();
        try (InputStream in = new java.io.FileInputStream(knownFile(c))) {
            JSONArray a = new JSONArray(new String(JellyfinSubtitlesPlugin.readAll(in), StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
        } catch (Throwable ignored) {}
        return s;
    }

    private static void saveKnown(Context c, Set<String> s) {
        try (OutputStream out = new FileOutputStream(knownFile(c))) {
            out.write(new JSONArray(s).toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.w(TAG, "saveKnown: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ Jellyfin

    static String jf(Context c, String method, String path, String body) throws Exception {
        String token = JellyfinLibraryClient.adminToken(c);
        HttpURLConnection conn = (HttpURLConnection) new URL(JF + path).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(60000);
        conn.setRequestMethod(method);
        JellyfinLibraryClient.authorize(conn, token);
        conn.setRequestProperty("Accept", "application/json");
        try {
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                int q = path.indexOf('?');
                throw new Exception("Jellyfin HTTP " + code + " (" + method + " " + (q < 0 ? path : path.substring(0, q)) + ")");
            }
            InputStream in = conn.getInputStream();
            if (in == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    /** The first Jellyfin administrator (the Stremio addon marks titles for this user too). */
    public static String userId(Context c) throws Exception {
        JSONArray users = new JSONArray(jf(c, "GET", "/Users", null));
        String first = null;
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.getJSONObject(i);
            if (first == null) first = u.optString("Id");
            JSONObject pol = u.optJSONObject("Policy");
            if (pol != null && pol.optBoolean("IsAdministrator")) return u.optString("Id");
        }
        if (first == null || first.isEmpty()) throw new Exception("No Jellyfin user");
        return first;
    }

    /** Jellyfin's own "counts as watched after" share (percent), or -1. Blocking. */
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

    private static List<JSONObject> items(Context c, String uid, String query) throws Exception {
        return items(c, uid, query, 0);
    }

    /** {@code max} > 0: stop after that many (the query sorts the newest first). */
    private static List<JSONObject> items(Context c, String uid, String query, int max) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        int start = 0, page = max > 0 ? Math.min(500, max) : 500;
        while (true) {
            JSONObject res = new JSONObject(jf(c, "GET", "/Users/" + uid + "/Items?Recursive=true&EnableImages=false"
                    + "&EnableUserData=true&Fields=ProviderIds&StartIndex=" + start + "&Limit=" + page + query, null));
            JSONArray a = res.optJSONArray("Items");
            if (a == null || a.length() == 0) break;
            for (int i = 0; i < a.length(); i++) out.add(a.getJSONObject(i));
            start += a.length();
            if (a.length() < page || (max > 0 && out.size() >= max)) break;
        }
        return out;
    }

    // ------------------------------------------------------------------ runs

    /** Called every minute by the app. Does nothing when Trakt is not connected or Jellyfin is not running. */
    public static void tick(Context c) {
        try {
            if (!TraktApi.isConnected(c) || (!isPushEnabled(c) && !isPullEnabled(c))) return;
            if (!JellyfinLibraryClient.isReachable()) return;
            run(c, false);
        } catch (Throwable t) {
            Log.w(TAG, "tick: " + t.getMessage());
        }
    }

    /** Sync now (both directions, pull forced). Returns the result line. Blocking. */
    public static String syncNow(Context c) {
        if (!TraktApi.isConnected(c)) return "Trakt is not connected.";
        return run(c, true);
    }

    private static String run(Context c, boolean force) {
        synchronized (LOCK) {
            try {
                String uid = userId(c);
                Set<String> known = loadKnown(c);
                int marked = 0, sent = 0;
                boolean pullDue = force || known.isEmpty()
                        || System.currentTimeMillis() - prefs(c).getLong("pull_checked", 0) > PULL_EVERY_MS;
                if (pullDue) {
                    String acts = TraktApi.get(c, "/sync/last_activities");
                    JSONObject a = new JSONObject(acts);
                    JSONObject am = a.optJSONObject("movies"), ae = a.optJSONObject("episodes");
                    String stamp = (am == null ? "" : am.optString("watched_at")) + "|" + (ae == null ? "" : ae.optString("watched_at"));
                    if (stamp.equals("|")) stamp = a.optString("all", acts);
                    boolean changed = force || known.isEmpty() || !stamp.equals(prefs(c).getString("pull_stamp", ""));
                    if (changed) {
                        Set<String> fresh = new HashSet<>();
                        JSONArray movies = new JSONArray(TraktApi.get(c, "/sync/watched/movies"));
                        JSONArray shows = new JSONArray(TraktApi.get(c, "/sync/watched/shows"));
                        fresh.addAll(watchedMovieKeys(movies));
                        fresh.addAll(watchedEpisodeKeys(shows));
                        known = fresh;
                        if (isPullEnabled(c)) marked = pull(c, uid, known);
                        saveKnown(c, known);
                        prefs(c).edit().putString("pull_stamp", stamp).apply();
                    }
                    prefs(c).edit().putLong("pull_checked", System.currentTimeMillis()).apply();
                }
                int[] seen = {0};
                if (isPushEnabled(c)) sent = push(c, uid, known, force, seen);
                String r = "OK · " + seen[0] + " played in Jellyfin · " + sent + " sent to Trakt · " + marked + " marked in Jellyfin";
                if (force || sent > 0 || marked > 0 || !lastResult(c).startsWith("OK")) result(c, r);
                else prefs(c).edit().putLong("sync_at", System.currentTimeMillis()).apply();
                return r;
            } catch (Throwable t) {
                String r = "Failed: " + t.getMessage();
                result(c, r);
                return r;
            }
        }
    }

    /** Marks in Jellyfin what Trakt knows as watched. Returns how many were marked. */
    private static int pull(Context c, String uid, Set<String> known) throws Exception {
        int marked = 0;
        for (JSONObject m : items(c, uid, "&IncludeItemTypes=Movie&IsPlayed=false")) {
            for (String k : movieKeys(m.optJSONObject("ProviderIds"))) {
                if (known.contains(k)) {
                    jf(c, "POST", "/Users/" + uid + "/PlayedItems/" + m.optString("Id"), "");
                    marked++;
                    break;
                }
            }
        }
        // shows: only those Trakt has watched episodes of
        Set<String> watchedShows = new HashSet<>();
        for (String k : known) {
            if (k.startsWith("e:")) {
                String[] p = k.split(":");
                if (p.length >= 5) watchedShows.add(p[1] + ":" + p[2]);
            }
        }
        if (watchedShows.isEmpty()) return marked;
        for (JSONObject s : items(c, uid, "&IncludeItemTypes=Series")) {
            List<String> keys = showKeys(s.optJSONObject("ProviderIds"));
            boolean any = false;
            for (String k : keys) if (watchedShows.contains(k)) { any = true; break; }
            if (!any) continue;
            JSONObject eps = new JSONObject(jf(c, "GET", "/Shows/" + s.optString("Id") + "/Episodes?userId=" + uid + "&Fields=ProviderIds", null));
            JSONArray arr = eps.optJSONArray("Items");
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.getJSONObject(i);
                JSONObject ud = e.optJSONObject("UserData");
                if (ud != null && ud.optBoolean("Played")) continue;
                int sn = e.optInt("ParentIndexNumber", -1), en = e.optInt("IndexNumber", -1);
                if (sn < 0 || en < 0) continue;
                for (String k : keys) {
                    if (known.contains(episodeKey(k, sn, en))) {
                        jf(c, "POST", "/Users/" + uid + "/PlayedItems/" + e.optString("Id"), "");
                        marked++;
                        break;
                    }
                }
            }
        }
        return marked;
    }

    /** Sends to Trakt what Jellyfin marked as played and Trakt does not have yet. Returns how many were sent. */
    private static int push(Context c, String uid, Set<String> known, boolean full, int[] seen) throws Exception {
        // Newest plays first. A full pass (first run, SYNC NOW, once an hour) reads every played title; otherwise the
        // last 150 are enough: what Trakt already has is skipped by the local copy of its watched list.
        full = full || !prefs(c).getBoolean("push_full_done", false)
                || System.currentTimeMillis() - prefs(c).getLong("push_full_at", 0) > 3600_000L;
        String q = "&IncludeItemTypes=Movie,Episode&IsPlayed=true&SortBy=DatePlayed&SortOrder=Descending";
        List<JSONObject> played = items(c, uid, q, full ? 0 : 150);
        seen[0] = played.size();
        JSONArray movies = new JSONArray();
        Map<String, JSONObject> shows = new LinkedHashMap<>();
        Map<String, List<String>> seriesKeys = new HashMap<>();
        List<String> newKeys = new ArrayList<>();
        int count = 0;
        for (JSONObject it : played) {
            JSONObject ud = it.optJSONObject("UserData");
            String when = traktDate(ud == null ? null : ud.optString("LastPlayedDate", null));
            if ("Movie".equals(it.optString("Type"))) {
                List<String> keys = movieKeys(it.optJSONObject("ProviderIds"));
                if (keys.isEmpty() || containsAny(known, keys)) continue;
                JSONObject ids = new JSONObject();
                JSONObject p = it.optJSONObject("ProviderIds");
                String imdb = str(p, "Imdb", "imdb"), tmdb = str(p, "Tmdb", "tmdb");
                if (imdb.startsWith("tt")) ids.put("imdb", imdb);
                if (!tmdb.isEmpty()) ids.put("tmdb", Long.parseLong(tmdb));
                movies.put(new JSONObject().put("watched_at", when).put("ids", ids));
                newKeys.addAll(keys);
                count++;
            } else {
                String seriesId = it.optString("SeriesId", "");
                int sn = it.optInt("ParentIndexNumber", -1), en = it.optInt("IndexNumber", -1);
                if (seriesId.isEmpty() || sn < 0 || en < 0) continue;
                List<String> sk = seriesKeys.get(seriesId);
                JSONObject sids;
                if (sk == null) {
                    JSONObject series = new JSONObject(jf(c, "GET", "/Users/" + uid + "/Items/" + seriesId, null));
                    sids = series.optJSONObject("ProviderIds");
                    sk = showKeys(sids);
                    seriesKeys.put(seriesId, sk);
                    if (!sk.isEmpty()) {
                        JSONObject ids = new JSONObject();
                        String imdb = str(sids, "Imdb", "imdb"), tvdb = str(sids, "Tvdb", "tvdb"), tmdb = str(sids, "Tmdb", "tmdb");
                        if (imdb.startsWith("tt")) ids.put("imdb", imdb);
                        if (!tvdb.isEmpty()) ids.put("tvdb", Long.parseLong(tvdb));
                        if (!tmdb.isEmpty()) ids.put("tmdb", Long.parseLong(tmdb));
                        shows.put(seriesId, new JSONObject().put("ids", ids).put("seasons", new JSONArray()));
                    }
                }
                if (sk.isEmpty()) continue;
                boolean have = false;
                for (String k : sk) if (known.contains(episodeKey(k, sn, en))) { have = true; break; }
                if (have) continue;
                JSONObject show = shows.get(seriesId);
                JSONArray seasons = show.getJSONArray("seasons");
                JSONObject season = null;
                for (int i = 0; i < seasons.length(); i++) if (seasons.getJSONObject(i).optInt("number") == sn) season = seasons.getJSONObject(i);
                if (season == null) {
                    season = new JSONObject().put("number", sn).put("episodes", new JSONArray());
                    seasons.put(season);
                }
                season.getJSONArray("episodes").put(new JSONObject().put("number", en).put("watched_at", when));
                for (String k : sk) newKeys.add(episodeKey(k, sn, en));
                count++;
            }
        }
        if (count > 0) {
            JSONArray showArr = new JSONArray();
            for (JSONObject s : shows.values()) if (s.getJSONArray("seasons").length() > 0) showArr.put(s);
            JSONObject body = new JSONObject().put("movies", movies).put("shows", showArr);
            JSONObject res = new JSONObject(TraktApi.post(c, "/sync/history", body.toString()));
            JSONObject added = res.optJSONObject("added");
            if (added != null) count = added.optInt("movies") + added.optInt("episodes");
            known.addAll(newKeys);
            saveKnown(c, known);
        }
        if (full) prefs(c).edit().putBoolean("push_full_done", true).putLong("push_full_at", System.currentTimeMillis()).apply();
        return count;
    }

    /** Trakt ids of a Jellyfin ProviderIds object (tvdb only for shows). */
    static JSONObject traktIds(JSONObject p, boolean show) throws Exception {
        JSONObject ids = new JSONObject();
        if (p == null) return ids;
        String imdb = str(p, "Imdb", "imdb"), tmdb = str(p, "Tmdb", "tmdb"), tvdb = str(p, "Tvdb", "tvdb");
        if (imdb.startsWith("tt")) ids.put("imdb", imdb);
        try { if (!tmdb.isEmpty() && !tmdb.equals("0")) ids.put("tmdb", Long.parseLong(tmdb)); } catch (NumberFormatException ignored) {}
        try { if (show && !tvdb.isEmpty() && !tvdb.equals("0")) ids.put("tvdb", Long.parseLong(tvdb)); } catch (NumberFormatException ignored) {}
        return ids;
    }

    /** Adds keys to the local copy of Trakt's watched list (a scrobble Trakt counted as a watch). */
    static void addKnown(Context c, List<String> keys) {
        if (keys == null || keys.isEmpty()) return;
        synchronized (LOCK) {
            Set<String> k = loadKnown(c);
            if (k.addAll(keys)) saveKnown(c, k);
        }
    }

    private static boolean containsAny(Set<String> s, List<String> keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }
}
