package com.jellyarr.app.services;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trakt lists that feed Radarr (movies) and Sonarr (series): the watchlist, the user's own lists (public or private),
 * liked lists, any list by address, and Trakt's global lists (trending, popular, anticipated, most watched, box
 * office) and recommendations. Each list has its own source, filters, Radarr / Sonarr options, schedule and what
 * happens when a title leaves the list. Lists are stored as JSON in the app's private preferences.
 */
public final class TraktLists {
    private static final String TAG = "TraktLists";
    private static final Object LOCK = new Object();
    private static final int MAX_LOG = 40;

    private TraktLists() {}

    // ------------------------------------------------------------------ choices shown in the settings

    /** {value, label}: where the titles come from. */
    public static final String[][] SOURCES = {
            {"watchlist", "My watchlist"},
            {"personal", "One of my lists"},
            {"liked", "A list I liked"},
            {"url", "A list by its address"},
            {"recommendations", "Recommended for me"},
            {"trending", "Trending now"},
            {"popular", "Popular"},
            {"anticipated", "Most anticipated"},
            {"watched", "Most watched"},
            {"boxoffice", "Box office (movies)"},
    };
    public static final String[][] KINDS = {{"both", "Movies and series"}, {"movies", "Movies only"}, {"shows", "Series only"}};
    public static final String[][] PERIODS = {{"weekly", "This week"}, {"monthly", "This month"}, {"yearly", "This year"}, {"all", "All time"}};
    public static final String[][] INTERVALS = {{"30", "Every 30 minutes"}, {"60", "Every hour"}, {"360", "Every 6 hours"},
            {"1440", "Every day"}, {"0", "Only when I press RUN NOW"}};
    public static final String[][] ON_REMOVE = {{"none", "Do nothing"}, {"unmonitor", "Stop monitoring it"},
            {"delete", "Remove it from Radarr / Sonarr (keep files)"}, {"delete_files", "Remove it and delete its files"}};
    public static final String[][] FIRST_RUN = {{"all", "Add everything already in the list"}, {"new", "Only titles added from now on"}};
    public static final String[][] MIN_AVAIL = {{"announced", "Announced"}, {"inCinemas", "In cinemas"}, {"released", "Released"}};
    public static final String[][] MONITOR = {{"all", "All episodes"}, {"future", "Future episodes"}, {"missing", "Missing episodes"},
            {"existing", "Existing episodes"}, {"firstSeason", "First season"}, {"lastSeason", "Latest season"},
            {"pilot", "Pilot only"}, {"none", "None"}};
    public static final String[][] SERIES_TYPE = {{"standard", "Standard"}, {"anime", "Anime"}, {"daily", "Daily"}};

    // ------------------------------------------------------------------ storage

    public static JSONArray all(Context c) {
        try {
            return new JSONArray(TraktApi.prefs(c).getString("lists", "[]"));
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static void saveAll(Context c, JSONArray a) {
        TraktApi.prefs(c).edit().putString("lists", a.toString()).apply();
    }

    /** A new list with the defaults. */
    public static JSONObject newList() {
        try {
            return new JSONObject()
                    .put("id", Long.toHexString(System.nanoTime()))
                    .put("name", "Watchlist")
                    .put("enabled", true)
                    .put("source", "watchlist")
                    .put("kind", "both")
                    .put("period", "weekly")
                    .put("limit", 20)
                    .put("year_from", 0).put("year_to", 0).put("min_rating", 0)
                    .put("genres_in", "").put("genres_out", "").put("languages", "")
                    .put("skip_watched", true)
                    .put("interval", 60)
                    .put("on_remove", "none")
                    .put("first_run", "all")
                    .put("radarr", new JSONObject().put("quality", 0).put("root", "").put("min_avail", "released")
                            .put("monitored", true).put("search", true).put("tags", new JSONArray()))
                    .put("sonarr", new JSONObject().put("quality", 0).put("root", "").put("type", "standard")
                            .put("monitor", "all").put("season_folder", true).put("search", true).put("tags", new JSONArray()));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** Saves {@code list} (new or changed), keeping its run state. */
    public static void save(Context c, JSONObject list) {
        synchronized (LOCK) {
            JSONArray a = all(c), out = new JSONArray();
            boolean found = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject l = a.optJSONObject(i);
                if (l == null) continue;
                if (l.optString("id").equals(list.optString("id"))) {
                    try {
                        JSONObject st = l.optJSONObject("state");
                        if (st != null && !list.has("state")) list.put("state", st);
                    } catch (Throwable ignored) {}
                    out.put(list);
                    found = true;
                } else {
                    out.put(l);
                }
            }
            if (!found) out.put(list);
            saveAll(c, out);
        }
    }

    public static void delete(Context c, String id) {
        synchronized (LOCK) {
            JSONArray a = all(c), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject l = a.optJSONObject(i);
                if (l != null && !l.optString("id").equals(id)) out.put(l);
            }
            saveAll(c, out);
        }
    }

    public static JSONObject find(Context c, String id) {
        JSONArray a = all(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject l = a.optJSONObject(i);
            if (l != null && l.optString("id").equals(id)) return l;
        }
        return null;
    }

    // ------------------------------------------------------------------ Trakt

    /** One title from a Trakt list. */
    public static final class Item {
        public String type;      // "movie" or "show"
        public String title = "";
        public int year;
        public int rating;       // 0..100
        public String language = "";
        public List<String> genres = new ArrayList<>();
        public long tmdb, tvdb;
        public String imdb = "";

        /** "m:tmdb:1" for a movie, "s:tvdb:2" for a series (imdb when the other id is missing). */
        public String key() {
            if ("movie".equals(type)) return tmdb > 0 ? "m:tmdb:" + tmdb : "m:imdb:" + imdb;
            return tvdb > 0 ? "s:tvdb:" + tvdb : "s:imdb:" + imdb;
        }

        public String label() { return title + (year > 0 ? " (" + year + ")" : ""); }
    }

    /** Reads one element of a Trakt answer: {movie:{...}}, {show:{...}} or a bare movie / show of {@code type}. */
    static Item parse(JSONObject o, String type) {
        if (o == null) return null;
        JSONObject m = o.optJSONObject("movie"), s = o.optJSONObject("show");
        JSONObject x;
        Item it = new Item();
        if (m != null) { x = m; it.type = "movie"; }
        else if (s != null) { x = s; it.type = "show"; }
        else if (o.has("ids") && type != null) { x = o; it.type = type; }
        else return null;
        it.title = x.optString("title", "");
        it.year = x.optInt("year", 0);
        it.rating = (int) Math.round(x.optDouble("rating", 0) * 10);
        it.language = x.optString("language", "");
        JSONArray g = x.optJSONArray("genres");
        if (g != null) for (int i = 0; i < g.length(); i++) it.genres.add(g.optString(i).toLowerCase(Locale.ROOT));
        JSONObject ids = x.optJSONObject("ids");
        if (ids != null) {
            it.tmdb = ids.optLong("tmdb", 0);
            it.tvdb = ids.optLong("tvdb", 0);
            it.imdb = ids.optString("imdb", "");
            if ("null".equals(it.imdb)) it.imdb = "";
        }
        if (it.tmdb <= 0 && it.tvdb <= 0 && it.imdb.isEmpty()) return null;
        return it;
    }

    static List<Item> parseAll(JSONArray a, String type) {
        List<Item> out = new ArrayList<>();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            Item it = parse(a.optJSONObject(i), type);
            if (it != null) out.add(it);
        }
        return out;
    }

    private static final Pattern LIST_URL = Pattern.compile("trakt\\.tv/users/([^/?#]+)/lists/([^/?#]+)");

    /** {user, slug} of an address like https://trakt.tv/users/someone/lists/my-list, or null. */
    static String[] parseListUrl(String url) {
        if (url == null) return null;
        Matcher m = LIST_URL.matcher(url.trim());
        return m.find() ? new String[]{m.group(1), m.group(2)} : null;
    }

    /** The titles of a list as Trakt gives them (before filters). Blocking. */
    public static List<Item> fetch(Context c, JSONObject l) throws Exception {
        String src = l.optString("source", "watchlist");
        String kind = l.optString("kind", "both");
        boolean movies = !"shows".equals(kind), shows = !"movies".equals(kind);
        int limit = Math.max(1, Math.min(100, l.optInt("limit", 20)));
        String ext = "extended=full";
        List<Item> out = new ArrayList<>();
        switch (src) {
            case "watchlist":
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/sync/watchlist/movies?" + ext)), "movie"));
                if (shows) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/sync/watchlist/shows?" + ext)), "show"));
                break;
            case "personal":
            case "liked":
            case "url": {
                String user = l.optString("list_user", ""), slug = l.optString("list_slug", "");
                if ("url".equals(src)) {
                    String[] us = parseListUrl(l.optString("list_url", ""));
                    if (us == null) throw new Exception("The list address is not a Trakt list address.");
                    user = us[0];
                    slug = us[1];
                }
                if (slug.isEmpty()) throw new Exception("Choose a list.");
                if (user.isEmpty()) user = "me";
                String base = "/users/" + android.net.Uri.encode(user) + "/lists/" + android.net.Uri.encode(slug) + "/items/";
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, base + "movies?" + ext)), "movie"));
                if (shows) out.addAll(parseAll(new JSONArray(TraktApi.get(c, base + "shows?" + ext)), "show"));
                break;
            }
            case "recommendations":
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/recommendations/movies?limit=" + limit + "&" + ext)), "movie"));
                if (shows) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/recommendations/shows?limit=" + limit + "&" + ext)), "show"));
                break;
            case "boxoffice":
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/movies/boxoffice?" + ext)), "movie"));
                break;
            case "watched": {
                String period = l.optString("period", "weekly");
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/movies/watched/" + period + "?limit=" + limit + "&" + ext)), "movie"));
                if (shows) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/shows/watched/" + period + "?limit=" + limit + "&" + ext)), "show"));
                break;
            }
            default: { // trending, popular, anticipated
                if (movies) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/movies/" + src + "?limit=" + limit + "&" + ext)), "movie"));
                if (shows) out.addAll(parseAll(new JSONArray(TraktApi.get(c, "/shows/" + src + "?limit=" + limit + "&" + ext)), "show"));
            }
        }
        return out;
    }

    private static Set<String> csv(String s) {
        Set<String> out = new HashSet<>();
        if (s == null) return out;
        for (String p : s.split(",")) {
            String t = p.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    /** Why {@code it} is left out by the list's filters, or null when it passes. */
    static String filteredOut(JSONObject l, Item it, Set<String> watchedKeys) {
        int yf = l.optInt("year_from", 0), yt = l.optInt("year_to", 0);
        if (yf > 0 && it.year > 0 && it.year < yf) return "older than " + yf;
        if (yt > 0 && it.year > yt) return "newer than " + yt;
        int minR = l.optInt("min_rating", 0);
        if (minR > 0 && it.rating < minR) return "rated " + it.rating + "% (< " + minR + "%)";
        Set<String> gin = csv(l.optString("genres_in", "")), gout = csv(l.optString("genres_out", ""));
        if (!gin.isEmpty()) {
            boolean any = false;
            for (String g : it.genres) if (gin.contains(g)) { any = true; break; }
            if (!any) return "genre not wanted";
        }
        for (String g : it.genres) if (gout.contains(g)) return "genre " + g + " excluded";
        Set<String> langs = csv(l.optString("languages", ""));
        if (!langs.isEmpty() && !it.language.isEmpty() && !langs.contains(it.language.toLowerCase(Locale.ROOT))) return "language " + it.language;
        if (l.optBoolean("skip_watched", true) && watchedKeys != null && !watchedKeys.isEmpty()) {
            if ("movie".equals(it.type)) {
                if ((it.tmdb > 0 && watchedKeys.contains("m:tmdb:" + it.tmdb)) || (!it.imdb.isEmpty() && watchedKeys.contains("m:imdb:" + it.imdb))) return "already watched";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ choices from Trakt / Radarr / Sonarr for the settings

    /** The user's own lists: {name, slug, privacy}. Blocking. */
    public static List<String[]> myLists(Context c) throws Exception {
        List<String[]> out = new ArrayList<>();
        JSONArray a = new JSONArray(TraktApi.get(c, "/users/me/lists"));
        for (int i = 0; i < a.length(); i++) {
            JSONObject l = a.getJSONObject(i);
            JSONObject ids = l.optJSONObject("ids");
            out.add(new String[]{l.optString("name"), ids == null ? "" : ids.optString("slug"), l.optString("privacy", "")});
        }
        return out;
    }

    /** Lists the user liked: {name, owner, slug}. Blocking. */
    public static List<String[]> likedLists(Context c) throws Exception {
        List<String[]> out = new ArrayList<>();
        JSONArray a = new JSONArray(TraktApi.get(c, "/users/likes/lists?limit=100"));
        for (int i = 0; i < a.length(); i++) {
            JSONObject l = a.getJSONObject(i).optJSONObject("list");
            if (l == null) continue;
            JSONObject ids = l.optJSONObject("ids");
            JSONObject user = l.optJSONObject("user");
            String owner = "";
            if (user != null) {
                JSONObject uids = user.optJSONObject("ids");
                owner = uids != null ? uids.optString("slug", user.optString("username")) : user.optString("username");
            }
            out.add(new String[]{l.optString("name"), owner, ids == null ? "" : ids.optString("slug")});
        }
        return out;
    }

    // ------------------------------------------------------------------ runs

    /** Called every few minutes by the app: runs every enabled list whose time has come. */
    public static void tick(Context c) {
        try {
            if (!TraktApi.isConnected(c)) return;
            JSONArray a = all(c);
            long now = System.currentTimeMillis();
            for (int i = 0; i < a.length(); i++) {
                JSONObject l = a.optJSONObject(i);
                if (l == null || !l.optBoolean("enabled", true)) continue;
                int every = l.optInt("interval", 60);
                if (every <= 0) continue;
                JSONObject st = l.optJSONObject("state");
                long last = st == null ? 0 : st.optLong("last_run", 0);
                if (now - last >= every * 60_000L) run(c, l.optString("id"), false);
            }
        } catch (Throwable t) {
            Log.w(TAG, "tick: " + t.getMessage());
        }
    }

    /**
     * Runs one list. With {@code preview} nothing is added or removed: the answer says what would happen.
     * Returns the lines of the report. Blocking.
     */
    public static List<String> run(Context c, String id, boolean preview) {
        synchronized (LOCK) {
            List<String> report = new ArrayList<>();
            JSONObject l = find(c, id);
            if (l == null) { report.add("This list no longer exists."); return report; }
            try {
                JSONObject st = l.optJSONObject("state");
                if (st == null) st = new JSONObject();
                boolean firstRun = !st.has("seen");
                Set<String> seen = toSet(st.optJSONArray("seen"));
                JSONObject added = st.optJSONObject("added");
                if (added == null) added = new JSONObject();

                List<Item> items = fetch(c, l);
                Set<String> watched = new HashSet<>();
                if (l.optBoolean("skip_watched", true)) {
                    try { watched = TraktSync.watchedMovieKeys(new JSONArray(TraktApi.get(c, "/sync/watched/movies"))); } catch (Throwable ignored) {}
                }
                Map<String, Item> current = new LinkedHashMap<>();
                for (Item it : items) current.put(it.key(), it);

                RadarrApi radarr = null;
                SonarrApi sonarr = null;
                Set<Long> haveMovies = new HashSet<>(), haveShows = new HashSet<>();
                Set<String> haveImdb = new HashSet<>();
                int addedCount = 0, skipped = 0, failed = 0, removed = 0;

                for (Item it : current.values()) {
                    String key = it.key();
                    if (firstRun && "new".equals(l.optString("first_run", "all")) && !preview) { seen.add(key); continue; }
                    if (seen.contains(key)) continue;     // handled in an earlier run
                    String why = filteredOut(l, it, watched);
                    if (why != null) { report.add("– " + it.label() + ": " + why); skipped++; if (!preview) seen.add(key); continue; }
                    try {
                        if ("movie".equals(it.type)) {
                            if (radarr == null) {
                                radarr = RadarrApi.get(c);
                                JSONArray ms = radarr.movies();
                                for (int i = 0; i < ms.length(); i++) {
                                    JSONObject m = ms.getJSONObject(i);
                                    haveMovies.add(m.optLong("tmdbId", 0));
                                    haveImdb.add(m.optString("imdbId", ""));
                                }
                            }
                            if ((it.tmdb > 0 && haveMovies.contains(it.tmdb)) || (!it.imdb.isEmpty() && haveImdb.contains(it.imdb))) {
                                report.add("= " + it.label() + ": already in Radarr");
                                if (!preview) seen.add(key);
                                continue;
                            }
                            if (preview) { report.add("+ " + it.label() + " → Radarr"); addedCount++; continue; }
                            JSONObject r = l.optJSONObject("radarr");
                            JSONArray found = radarr.lookup(it.tmdb > 0 ? "tmdb:" + it.tmdb : "imdb:" + it.imdb);
                            if (found.length() == 0) throw new Exception("Radarr did not find it");
                            JSONObject lookup = found.getJSONObject(0);
                            lookup.put("tags", r.optJSONArray("tags") == null ? new JSONArray() : r.optJSONArray("tags"));
                            String root = r.optString("root", "");
                            int q = r.optInt("quality", 0);
                            if (root.isEmpty() || q <= 0) {
                                JSONArray roots = radarr.rootFolders(), qs = radarr.qualityProfiles();
                                if (root.isEmpty() && roots.length() > 0) root = roots.getJSONObject(0).optString("path");
                                if (q <= 0 && qs.length() > 0) q = qs.getJSONObject(0).optInt("id");
                            }
                            JSONObject made = radarr.addMovie(lookup, root, q, r.optBoolean("monitored", true),
                                    r.optString("min_avail", "released"), r.optBoolean("search", true));
                            added.put(key, new JSONObject().put("app", "radarr").put("id", made.optInt("id")));
                            haveMovies.add(it.tmdb);
                            report.add("+ " + it.label() + " → Radarr");
                            addedCount++;
                        } else {
                            if (sonarr == null) {
                                sonarr = SonarrApi.get(c);
                                JSONArray ss = sonarr.series();
                                for (int i = 0; i < ss.length(); i++) {
                                    JSONObject s = ss.getJSONObject(i);
                                    haveShows.add(s.optLong("tvdbId", 0));
                                    haveImdb.add(s.optString("imdbId", ""));
                                }
                            }
                            if ((it.tvdb > 0 && haveShows.contains(it.tvdb)) || (!it.imdb.isEmpty() && haveImdb.contains(it.imdb))) {
                                report.add("= " + it.label() + ": already in Sonarr");
                                if (!preview) seen.add(key);
                                continue;
                            }
                            if (preview) { report.add("+ " + it.label() + " → Sonarr"); addedCount++; continue; }
                            JSONObject s = l.optJSONObject("sonarr");
                            JSONArray found = sonarr.lookup(it.tvdb > 0 ? "tvdb:" + it.tvdb : "imdb:" + it.imdb);
                            if (found.length() == 0) throw new Exception("Sonarr did not find it");
                            JSONObject lookup = found.getJSONObject(0);
                            lookup.put("tags", s.optJSONArray("tags") == null ? new JSONArray() : s.optJSONArray("tags"));
                            String root = s.optString("root", "");
                            int q = s.optInt("quality", 0);
                            if (root.isEmpty() || q <= 0) {
                                JSONArray roots = sonarr.rootFolders(), qs = sonarr.qualityProfiles();
                                if (root.isEmpty() && roots.length() > 0) root = roots.getJSONObject(0).optString("path");
                                if (q <= 0 && qs.length() > 0) q = qs.getJSONObject(0).optInt("id");
                            }
                            JSONObject made = sonarr.addSeries(lookup, root, q, s.optString("monitor", "all"),
                                    s.optBoolean("season_folder", true), s.optString("type", "standard"), s.optBoolean("search", true));
                            added.put(key, new JSONObject().put("app", "sonarr").put("id", made.optInt("id")));
                            haveShows.add(it.tvdb);
                            report.add("+ " + it.label() + " → Sonarr");
                            addedCount++;
                        }
                        seen.add(key);
                    } catch (Throwable t) {
                        report.add("! " + it.label() + ": " + t.getMessage());
                        failed++;
                    }
                }

                // titles that left the list
                String onRemove = l.optString("on_remove", "none");
                List<String> gone = new ArrayList<>();
                java.util.Iterator<String> keys = added.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (!current.containsKey(k)) gone.add(k);
                }
                for (String k : gone) {
                    JSONObject a = added.getJSONObject(k);
                    if ("none".equals(onRemove)) continue;
                    if (preview) { report.add("× " + k + ": would be " + onRemove); continue; }
                    try {
                        boolean files = "delete_files".equals(onRemove);
                        if ("radarr".equals(a.optString("app"))) {
                            RadarrApi ra = radarr != null ? radarr : RadarrApi.get(c);
                            if ("unmonitor".equals(onRemove)) {
                                JSONObject m = ra.movie(a.optInt("id"));
                                m.put("monitored", false);
                                ra.putMovie(m);
                            } else {
                                ra.deleteMovie(a.optInt("id"), files, false);
                            }
                        } else {
                            SonarrApi so = sonarr != null ? sonarr : SonarrApi.get(c);
                            if ("unmonitor".equals(onRemove)) {
                                JSONObject s = so.series(a.optInt("id"));
                                s.put("monitored", false);
                                so.putSeries(s);
                            } else {
                                so.deleteSeries(a.optInt("id"), files);
                            }
                        }
                        report.add("× " + k + ": " + onRemove);
                        added.remove(k);
                        seen.remove(k);
                        removed++;
                    } catch (Throwable t) {
                        report.add("! " + k + ": " + t.getMessage());
                        failed++;
                    }
                }

                String summary = (preview ? "Preview: " : "") + current.size() + " in the list · "
                        + addedCount + (preview ? " would be added" : " added") + " · " + skipped + " filtered"
                        + (removed > 0 ? " · " + removed + " removed" : "") + (failed > 0 ? " · " + failed + " failed" : "");
                report.add(0, summary);
                if (!preview) {
                    st.put("seen", new JSONArray(seen));
                    st.put("added", added);
                    st.put("last_run", System.currentTimeMillis());
                    st.put("last_result", summary);
                    JSONArray log = st.optJSONArray("log");
                    JSONArray nl = new JSONArray();
                    for (String line : report) if (!line.startsWith("=")) nl.put(line);
                    if (log != null) for (int i = 0; i < log.length() && nl.length() < MAX_LOG; i++) nl.put(log.optString(i));
                    st.put("log", nl);
                    l.put("state", st);
                    save(c, l);
                }
            } catch (Throwable t) {
                report.add(0, "Failed: " + t.getMessage());
                if (!preview) {
                    try {
                        JSONObject st = l.optJSONObject("state");
                        if (st == null) st = new JSONObject();
                        st.put("last_run", System.currentTimeMillis());
                        st.put("last_result", "Failed: " + t.getMessage());
                        l.put("state", st);
                        save(c, l);
                    } catch (Throwable ignored) {}
                }
            }
            return report;
        }
    }

    private static Set<String> toSet(JSONArray a) {
        Set<String> s = new HashSet<>();
        if (a != null) for (int i = 0; i < a.length(); i++) s.add(a.optString(i));
        return s;
    }

    /** Label of a choice value. */
    public static String label(String[][] choices, String value) {
        for (String[] c : choices) if (c[0].equals(value)) return c[1];
        return value;
    }

    /** {id, name} of Radarr's / Sonarr's quality profiles, root folders and tags, for the settings. Blocking. */
    public static Map<String, List<String[]>> arrChoices(Context c, boolean radarr) throws Exception {
        Map<String, List<String[]>> m = new HashMap<>();
        JSONArray q, r, t;
        if (radarr) {
            RadarrApi a = RadarrApi.get(c);
            q = a.qualityProfiles(); r = a.rootFolders(); t = a.tags();
        } else {
            SonarrApi a = SonarrApi.get(c);
            q = a.qualityProfiles(); r = a.rootFolders(); t = a.tags();
        }
        List<String[]> ql = new ArrayList<>(), rl = new ArrayList<>(), tl = new ArrayList<>();
        for (int i = 0; i < q.length(); i++) ql.add(new String[]{String.valueOf(q.getJSONObject(i).optInt("id")), q.getJSONObject(i).optString("name")});
        for (int i = 0; i < r.length(); i++) rl.add(new String[]{r.getJSONObject(i).optString("path"), r.getJSONObject(i).optString("path")});
        for (int i = 0; i < t.length(); i++) tl.add(new String[]{String.valueOf(t.getJSONObject(i).optInt("id")), t.getJSONObject(i).optString("label")});
        m.put("quality", ql);
        m.put("root", rl);
        m.put("tags", tl);
        return m;
    }
}
