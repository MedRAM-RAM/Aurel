package com.jellyarr.app.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.jellyarr.app.MediaStorageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Makes sure finished downloads end up in the library.
 *
 * <p>Every pass (every 10 minutes while Radarr / Sonarr run):
 * <ol>
 *   <li>Radarr and Sonarr are asked to process their finished downloads (RefreshMonitoredDownloads).</li>
 *   <li>Their download folders are scanned with their own Manual Import. A video file that has been sitting there
 *       unchanged since the previous pass and that they match themselves is imported (forced).</li>
 *   <li>A file they cannot match is identified from its name ({@link MediaNameParser}): when the movie / series is
 *       found on TMDb / TVDB with the same title (and year) and is not in the library yet, it is added (no search)
 *       and the file is imported into it.</li>
 *   <li>Anything else (the title is already in the library, Radarr / Sonarr reject the file, or the name could not
 *       be identified) is kept in a list shown in the Media tab, and is moved only once the user confirms.</li>
 * </ol>
 * Files that are still downloading (in an unfinished torrent, ".part", or still growing) are never touched.
 */
public final class AutoImport {

    private static final String TAG = "AutoImport";
    private static final String PREFS = "jellyarr_auto_import";
    private static final String K_ENABLED = "enabled";
    private static final String K_PENDING = "pending";
    private static final String K_SEEN = "seen";
    private static final String K_IGNORED = "ignored";
    private static final String K_ADDED = "added_by_us";
    private static final String K_LAST_RUN = "last_run";
    private static final String K_LAST_SUMMARY = "last_summary";

    /** A file must stay the same size for this long before it is touched. */
    static final long SETTLE_MS = 8 * 60_000L;
    private static final long MIN_VIDEO_BYTES = 20L * 1024 * 1024;
    /** Automatic imports of one file before it is handed to the user. */
    private static final int MAX_TRIES = 2;
    private static final String K_TRIES = "tries";

    private static final Object LOCK = new Object();

    /** Told when the pending list changes (the Media tab refreshes its notice). Called on a background thread. */
    public interface Listener {
        void onPendingChanged();
    }

    private static volatile Listener listener;

    public static void setListener(Listener l) {
        listener = l;
    }

    private AutoImport() {}

    // ------------------------------------------------------------------ settings

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(K_ENABLED, true);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(K_ENABLED, on).apply();
    }

    public static long lastRun(Context c) {
        return prefs(c).getLong(K_LAST_RUN, 0L);
    }

    public static String lastSummary(Context c) {
        return prefs(c).getString(K_LAST_SUMMARY, "");
    }

    // ------------------------------------------------------------------ pending list

    /** A file waiting for the user: what it is thought to be, and why it was not moved by itself. */
    public static final class Pending {
        public String path;
        public String service;      // radarr | sonarr
        public String name;
        public long size;
        /** existing: matches something already in the library; rejected: Radarr/Sonarr refused it; unknown: not identified. */
        public String kind;
        public String reason;
        /** What it is thought to be ("Dune Part Two (2024)", "Breaking Bad S02E05"), or empty. */
        public String guessLabel = "";
        JSONObject json;

        public boolean hasGuess() {
            return json != null && json.optJSONObject("guess") != null;
        }
    }

    public static List<Pending> pending(Context c) {
        List<Pending> out = new ArrayList<>();
        JSONArray a = readArray(c, K_PENDING);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Pending p = new Pending();
            p.path = o.optString("path");
            p.service = o.optString("service");
            p.name = o.optString("name");
            p.size = o.optLong("size");
            p.kind = o.optString("kind");
            p.reason = o.optString("reason");
            JSONObject g = o.optJSONObject("guess");
            if (g != null) p.guessLabel = g.optString("label");
            p.json = o;
            out.add(p);
        }
        return out;
    }

    public static int pendingCount(Context c) {
        return readArray(c, K_PENDING).length();
    }

    private static void savePending(Context c, Map<String, JSONObject> byPath) {
        JSONArray a = new JSONArray();
        for (JSONObject o : byPath.values()) a.put(o);
        String before = prefs(c).getString(K_PENDING, "[]");
        prefs(c).edit().putString(K_PENDING, a.toString()).apply();
        if (!before.equals(a.toString())) notifyChanged();
    }

    private static Map<String, JSONObject> pendingMap(Context c) {
        Map<String, JSONObject> m = new java.util.LinkedHashMap<>();
        JSONArray a = readArray(c, K_PENDING);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) m.put(o.optString("path"), o);
        }
        return m;
    }

    private static void notifyChanged() {
        Listener l = listener;
        if (l != null) {
            try {
                l.onPendingChanged();
            } catch (Throwable ignored) {
                // UI gone
            }
        }
    }

    /** Never offered again (until the file changes size). */
    public static void ignore(Context c, String path) {
        synchronized (LOCK) {
            Map<String, JSONObject> m = pendingMap(c);
            JSONObject o = m.remove(path);
            if (o != null) {
                JSONObject ig = readObject(c, K_IGNORED);
                try {
                    ig.put(path, o.optLong("size"));
                } catch (Throwable ignored) {
                    // keep going
                }
                prefs(c).edit().putString(K_IGNORED, ig.toString()).apply();
            }
            savePending(c, m);
        }
    }

    /**
     * Moves a waiting file into what it was identified as (adding the movie / series first when needed).
     * Returns null on success, otherwise a message for the user.
     */
    public static String confirm(Context c, String path) {
        synchronized (LOCK) {
            Map<String, JSONObject> m = pendingMap(c);
            JSONObject o = m.get(path);
            if (o == null) return "This file is no longer waiting.";
            JSONObject g = o.optJSONObject("guess");
            if (g == null) return "Not identified yet: choose what it is first.";
            try {
                String err = importWithGuess(c, o, g, true);
                if (err != null) return err;
                m.remove(path);
                savePending(c, m);
                return null;
            } catch (Throwable t) {
                return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
        }
    }

    /**
     * The user picked what the file is from a search result ({@link #search}). Season / episode are used for
     * Sonarr (-1 keeps what was read from the name). Returns null on success, otherwise a message for the user.
     */
    public static String assign(Context c, String path, JSONObject lookup, int season, int episode) {
        synchronized (LOCK) {
            Map<String, JSONObject> m = pendingMap(c);
            JSONObject o = m.get(path);
            if (o == null) return "This file is no longer waiting.";
            try {
                boolean sonarr = "sonarr".equals(o.optString("service"));
                JSONObject old = o.optJSONObject("guess");
                int s = season >= 0 ? season : old != null ? old.optInt("season", -1) : -1;
                int e = episode >= 0 ? episode : old != null ? old.optInt("episode", -1) : -1;
                int endE = episode >= 0 ? -1 : old != null ? old.optInt("endEpisode", -1) : -1;
                if (sonarr && (s < 0 || e < 0)) return "Enter the season and episode numbers.";
                JSONObject g = guessFromLookup(lookup, sonarr, s, e, endE);
                o.put("guess", g);
                String err = importWithGuess(c, o, g, true);
                if (err != null) {
                    savePending(c, m);
                    return err;
                }
                m.remove(path);
                savePending(c, m);
                return null;
            } catch (Throwable t) {
                return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
        }
    }

    /** TMDb (Radarr) or TVDB (Sonarr) search, for the "Choose" dialog. */
    public static JSONArray search(Context c, String service, String term) throws Exception {
        return "sonarr".equals(service) ? SonarrApi.get(c).lookup(term) : RadarrApi.get(c).lookup(term);
    }

    // ------------------------------------------------------------------ the pass

    /** One pass over Radarr and Sonarr. Safe to call from any background thread; passes never overlap. */
    public static void run(Context ctx) {
        Context c = ctx.getApplicationContext();
        synchronized (LOCK) {
            Summary sum = new Summary();
            Map<String, JSONObject> pend = pendingMap(c);
            Set<String> stillThere = new HashSet<>();
            JSONObject seen = readObject(c, K_SEEN);
            JSONObject nextSeen = new JSONObject();
            List<String> busy = unfinishedTorrentPaths(c);
            MediaStorageManager sm = MediaStorageManager.getInstance(c);
            boolean radarrUp = RadarrApi.isPortOpen();
            boolean sonarrUp = isPortOpen(8989);
            try {
                if (radarrUp) {
                    try {
                        RadarrApi.get(c).simpleCommand("RefreshMonitoredDownloads");
                    } catch (Throwable ignored) {
                        // older Radarr: the scan below still covers it
                    }
                }
                if (sonarrUp) {
                    try {
                        SonarrApi.get(c).simpleCommand("RefreshMonitoredDownloads");
                    } catch (Throwable ignored) {
                        // idem
                    }
                }
                if (radarrUp) {
                    for (File dir : new File[]{sm.getRadarrDownloadsDir(), new File(sm.getDownloadsDir(), "torrents/radarr")}) {
                        scanFolder(c, "radarr", dir, busy, seen, nextSeen, pend, stillThere, sum);
                    }
                }
                if (sonarrUp) {
                    for (File dir : new File[]{sm.getSonarrDownloadsDir(), new File(sm.getDownloadsDir(), "torrents/sonarr")}) {
                        scanFolder(c, "sonarr", dir, busy, seen, nextSeen, pend, stillThere, sum);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "pass failed: " + t);
            }
            // drop waiting entries whose file is gone (imported by Radarr/Sonarr themselves, or deleted)
            for (Iterator<Map.Entry<String, JSONObject>> it = pend.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, JSONObject> en = it.next();
                String svc = en.getValue().optString("service");
                boolean scanned = ("radarr".equals(svc) && radarrUp) || ("sonarr".equals(svc) && sonarrUp);
                if (!new File(en.getKey()).exists() || (scanned && !stillThere.contains(en.getKey()))) it.remove();
            }
            savePending(c, pend);
            prefs(c).edit()
                    .putString(K_SEEN, nextSeen.toString())
                    .putLong(K_LAST_RUN, System.currentTimeMillis())
                    .putString(K_LAST_SUMMARY, sum.text(pend.size()))
                    .apply();
            if (sum.any()) Log.i(TAG, sum.text(pend.size()));
        }
    }

    private static final class Summary {
        int imported;
        int added;
        int waiting;

        boolean any() {
            return imported + added + waiting > 0;
        }

        String text(int pendingTotal) {
            return "Imported " + imported + ", added " + added + ", waiting " + pendingTotal;
        }
    }

    private static void scanFolder(Context c, String svc, File dir, List<String> busy, JSONObject seen, JSONObject nextSeen,
                                   Map<String, JSONObject> pend, Set<String> stillThere, Summary sum) {
        if (dir == null || !dir.isDirectory()) return;
        String[] list = dir.list();
        if (list == null || list.length == 0) return;
        boolean sonarr = "sonarr".equals(svc);
        JSONArray cands;
        try {
            cands = sonarr ? SonarrApi.get(c).manualImportCandidates(dir.getAbsolutePath())
                    : RadarrApi.get(c).manualImportCandidates(dir.getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, svc + " scan " + dir + ": " + t.getMessage());
            return;
        }
        JSONObject ignored = readObject(c, K_IGNORED);
        long now = System.currentTimeMillis();
        for (int i = 0; i < cands.length(); i++) {
            JSONObject cand = cands.optJSONObject(i);
            if (cand == null) continue;
            String path = cand.optString("path", "");
            if (path.isEmpty()) continue;
            File f = new File(path);
            long size = f.length() > 0 ? f.length() : cand.optLong("size", 0);
            if (path.toLowerCase(Locale.ROOT).endsWith(".part") || isUnder(path, busy)) continue;
            if (size < MIN_VIDEO_BYTES || isSample(cand)) continue;
            stillThere.add(path);
            // settle: same size as last pass and seen for a while
            JSONObject prev = seen.optJSONObject(path);
            long first = prev != null && prev.optLong("size") == size ? prev.optLong("first", now) : now;
            try {
                nextSeen.put(path, new JSONObject().put("size", size).put("first", first));
            } catch (Throwable ignoredE) {
                // keep going
            }
            if (now - first < SETTLE_MS) continue;
            if (ignored.has(path) && ignored.optLong(path) == size) continue;
            if (pend.containsKey(path) && pend.get(path).optLong("size") == size) continue; // waiting for the user
            try {
                handle(c, svc, dir, cand, path, size, pend, sum);
            } catch (Throwable t) {
                Log.w(TAG, svc + " " + f.getName() + ": " + t.getMessage());
            }
        }
    }

    private static void handle(Context c, String svc, File scanRoot, JSONObject cand, String path, long size,
                               Map<String, JSONObject> pend, Summary sum) throws Exception {
        boolean sonarr = "sonarr".equals(svc);
        File f = new File(path);
        JSONObject entry = new JSONObject();
        entry.put("path", path);
        entry.put("service", svc);
        entry.put("name", f.getName());
        entry.put("size", size);
        copyKey(cand, entry, "quality");
        copyKey(cand, entry, "languages");
        copyKey(cand, entry, "releaseGroup");
        copyKey(cand, entry, "downloadId");

        JSONObject matched = cand.optJSONObject(sonarr ? "series" : "movie");
        JSONArray eps = cand.optJSONArray("episodes");
        boolean matchedFully = matched != null && matched.optInt("id") > 0 && (!sonarr || (eps != null && eps.length() > 0));
        if (matchedFully) {
            String rej = rejections(cand);
            if (!rej.isEmpty() && alreadyHasFile(sonarr, matched, eps)) {
                // the copy a seeding torrent keeps after Radarr / Sonarr imported it ("not an upgrade"): nothing to do
                pend.remove(path);
                return;
            }
            JSONObject g = sonarr ? guessFromMatchedEpisodes(matched, eps) : guessFromLibraryMovie(matched);
            if ((rej.isEmpty() || isAddedByUs(c, svc, matched.optInt("id"))) && takeTry(c, path)) {
                // Radarr / Sonarr know it but left it there: force the import
                String err = importWithGuess(c, entry, g, false);
                if (err == null) {
                    sum.imported++;
                    pend.remove(path);
                    return;
                }
                rej = err;
            }
            if (rej.isEmpty()) rej = "Imported twice, but the file is still here.";
            waitFor(entry, g, "rejected", rej, pend, sum);
            return;
        }

        // Not matched by Radarr / Sonarr: read the name
        File parent = f.getParentFile();
        String parentName = parent != null && !parent.equals(scanRoot) ? parent.getName() : null;
        MediaNameParser.Parsed p = MediaNameParser.parse(f.getName(), parentName);
        if (sonarr && matched != null && matched.optInt("id") > 0) {
            // the series is known, the episode is not: confirm with the numbers read from the name
            JSONObject g = p.episode && p.episodeNum > 0 ? guessFromLookup(matched, true, p.season, p.episodeNum, p.endEpisode) : null;
            waitFor(entry, g, g == null ? "unknown" : "existing",
                    g == null ? "The episode number could not be read from the name." : "Sonarr found the series but not the episode.", pend, sum);
            return;
        }
        if (!p.hasTitle()) {
            waitFor(entry, null, "unknown", "The name could not be read.", pend, sum);
            return;
        }
        if (sonarr != p.episode) {
            waitFor(entry, null, "unknown", p.episode ? "The name looks like an episode, not a movie." : "The name looks like a movie, not an episode.", pend, sum);
            return;
        }
        if (sonarr && p.episodeNum <= 0) {
            waitFor(entry, null, "unknown", "The episode number could not be read from the name.", pend, sum);
            return;
        }

        JSONArray results = search(c, svc, p.title + (p.year > 0 ? " " + p.year : ""));
        if (results.length() == 0 && p.year > 0) results = search(c, svc, p.title);
        JSONObject best = bestMatch(results, p, sonarr);
        if (best == null) {
            JSONObject loose = results.length() > 0 ? results.optJSONObject(0) : null;
            JSONObject g = loose == null ? null : guessFromLookup(loose, sonarr, p.season, p.episodeNum, p.endEpisode);
            waitFor(entry, g, "unknown", "Not sure what this is.", pend, sum);
            return;
        }
        JSONObject g = guessFromLookup(best, sonarr, p.season, p.episodeNum, p.endEpisode);
        int libId = libraryId(c, sonarr, best);
        if (libId > 0 && !isAddedByUs(c, svc, libId)) {
            g.put("id", libId);
            waitFor(entry, g, "existing", "Already in your library: confirm to move it there.", pend, sum);
            return;
        }
        if (libId > 0) g.put("id", libId);
        if (!takeTry(c, path)) {
            waitFor(entry, g, "rejected", "Imported twice, but the file is still here.", pend, sum);
            return;
        }
        boolean wasNew = libId <= 0;
        String err = importWithGuess(c, entry, g, false);
        if (err == null) {
            if (wasNew) sum.added++;
            sum.imported++;
            pend.remove(path);
        } else if (err.equals(RETRY)) {
            // a series that was just added: its episodes are not loaded yet, the next pass imports it
            pend.remove(path);
        } else {
            waitFor(entry, g, "rejected", err, pend, sum);
        }
    }

    private static void waitFor(JSONObject entry, JSONObject guess, String kind, String reason,
                                Map<String, JSONObject> pend, Summary sum) throws Exception {
        if (guess != null) entry.put("guess", guess);
        entry.put("kind", kind);
        entry.put("reason", reason);
        entry.put("since", System.currentTimeMillis());
        pend.put(entry.optString("path"), entry);
        sum.waiting++;
    }

    // ------------------------------------------------------------------ matching

    /** Same title (ignoring case, accents, punctuation and a leading "the") and, when both are known, the same year (±1). */
    static JSONObject bestMatch(JSONArray results, MediaNameParser.Parsed p, boolean sonarr) {
        String want = MediaNameParser.normalize(p.title);
        if (want.isEmpty() || results == null) return null;
        JSONObject exactNoYear = null;
        int exactCount = 0;
        for (int i = 0; i < results.length() && i < 20; i++) {
            JSONObject r = results.optJSONObject(i);
            if (r == null || !titleMatches(r, want)) continue;
            int ry = r.optInt("year", 0);
            if (p.year > 0 && ry > 0) {
                if (Math.abs(ry - p.year) <= 1) return r;
                continue;
            }
            exactCount++;
            if (exactNoYear == null) exactNoYear = r;
        }
        // without a year, only when the title is unambiguous
        if (exactCount == 1) return exactNoYear;
        return null;
    }

    private static boolean titleMatches(JSONObject r, String want) {
        if (want.equals(MediaNameParser.normalize(r.optString("title")))) return true;
        if (want.equals(MediaNameParser.normalize(r.optString("originalTitle")))) return true;
        if (want.equals(MediaNameParser.normalize(r.optString("sortTitle")))) return true;
        JSONArray alt = r.optJSONArray("alternateTitles");
        for (int i = 0; alt != null && i < alt.length(); i++) {
            JSONObject a = alt.optJSONObject(i);
            if (a != null && want.equals(MediaNameParser.normalize(a.optString("title")))) return true;
        }
        return false;
    }

    private static JSONObject guessFromLookup(JSONObject lookup, boolean sonarr, int season, int ep, int endEp) throws Exception {
        JSONObject g = new JSONObject();
        g.put("lookup", stripLookup(lookup));
        int id = lookup.optInt("id", 0);
        if (id > 0) g.put("id", id);
        String title = lookup.optString("title");
        int year = lookup.optInt("year", 0);
        if (sonarr) {
            g.put("season", season);
            g.put("episode", ep);
            g.put("endEpisode", endEp);
            g.put("label", title + String.format(Locale.ROOT, " S%02dE%02d", Math.max(season, 0), Math.max(ep, 0))
                    + (endEp > ep ? String.format(Locale.ROOT, "-E%02d", endEp) : ""));
        } else {
            g.put("label", year > 0 ? title + " (" + year + ")" : title);
        }
        return g;
    }

    private static JSONObject guessFromLibraryMovie(JSONObject movie) throws Exception {
        JSONObject g = new JSONObject();
        g.put("id", movie.optInt("id"));
        int y = movie.optInt("year", 0);
        g.put("label", movie.optString("title") + (y > 0 ? " (" + y + ")" : ""));
        return g;
    }

    private static JSONObject guessFromMatchedEpisodes(JSONObject series, JSONArray eps) throws Exception {
        JSONObject g = new JSONObject();
        g.put("id", series.optInt("id"));
        JSONArray ids = new JSONArray();
        int s = -1;
        int first = -1;
        int last = -1;
        for (int i = 0; i < eps.length(); i++) {
            JSONObject e = eps.optJSONObject(i);
            if (e == null) continue;
            ids.put(e.optInt("id"));
            s = e.optInt("seasonNumber", s);
            int n = e.optInt("episodeNumber", -1);
            if (first < 0 || n < first) first = n;
            if (n > last) last = n;
        }
        g.put("episodeIds", ids);
        g.put("season", s);
        g.put("episode", first);
        g.put("endEpisode", last > first ? last : -1);
        g.put("label", series.optString("title") + String.format(Locale.ROOT, " S%02dE%02d", Math.max(s, 0), Math.max(first, 0))
                + (last > first ? String.format(Locale.ROOT, "-E%02d", last) : ""));
        return g;
    }

    /** Keeps the lookup small enough to store (images and long texts dropped; add works without them). */
    private static JSONObject stripLookup(JSONObject lookup) throws Exception {
        JSONObject o = new JSONObject(lookup.toString());
        o.remove("overview");
        o.remove("alternateTitles");
        o.remove("ratings");
        o.remove("credits");
        o.remove("seasons_unused");
        return o;
    }

    /** The id of this title in the library (0 when not there). */
    private static int libraryId(Context c, boolean sonarr, JSONObject lookup) throws Exception {
        if (lookup.optInt("id", 0) > 0) return lookup.optInt("id");
        if (sonarr) {
            int tvdb = lookup.optInt("tvdbId", 0);
            JSONArray all = SonarrApi.get(c).series();
            for (int i = 0; i < all.length(); i++) {
                JSONObject s = all.optJSONObject(i);
                if (s != null && tvdb > 0 && s.optInt("tvdbId") == tvdb) return s.optInt("id");
            }
        } else {
            int tmdb = lookup.optInt("tmdbId", 0);
            JSONArray all = RadarrApi.get(c).movies();
            for (int i = 0; i < all.length(); i++) {
                JSONObject m = all.optJSONObject(i);
                if (m != null && tmdb > 0 && m.optInt("tmdbId") == tmdb) return m.optInt("id");
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------ importing

    private static final String RETRY = "retry-later";

    /**
     * Imports the file described by {@code entry} into {@code g}: adds the movie / series first when it is not in the
     * library. Returns null when the import was queued, {@link #RETRY} when a just-added series is not ready yet,
     * otherwise a message.
     */
    private static String importWithGuess(Context c, JSONObject entry, JSONObject g, boolean userConfirmed) throws Exception {
        boolean sonarr = "sonarr".equals(entry.optString("service"));
        String svc = entry.optString("service");
        int id = g.optInt("id", 0);
        JSONObject lookup = g.optJSONObject("lookup");
        if (id <= 0 && lookup != null) id = libraryId(c, sonarr, lookup);
        if (id <= 0) {
            if (lookup == null) return "Nothing to add.";
            id = sonarr ? addSeries(c, lookup) : addMovie(c, lookup);
            if (id <= 0) return "Could not add it to " + (sonarr ? "Sonarr." : "Radarr.");
            markAddedByUs(c, svc, id);
        }
        g.put("id", id);
        JSONObject file = new JSONObject();
        file.put("path", entry.optString("path"));
        copyKey(entry, file, "quality");
        copyKey(entry, file, "languages");
        copyKey(entry, file, "releaseGroup");
        copyKey(entry, file, "downloadId");
        if (!file.has("languages")) file.put("languages", new JSONArray());
        if (sonarr) {
            JSONArray epIds = g.optJSONArray("episodeIds");
            if (epIds == null || epIds.length() == 0) {
                epIds = episodeIds(c, id, g.optInt("season", -1), g.optInt("episode", -1), g.optInt("endEpisode", -1));
            }
            if (epIds == null) return userConfirmed ? "Sonarr is still loading the episodes of this series. Try again in a minute." : RETRY;
            if (epIds.length() == 0) return "Episode not found in this series.";
            file.put("seriesId", id);
            file.put("episodeIds", epIds);
            JSONArray files = new JSONArray().put(file);
            SonarrApi.get(c).manualImport(files, "auto");
        } else {
            file.put("movieId", id);
            JSONArray files = new JSONArray().put(file);
            RadarrApi.get(c).manualImport(files, "auto");
        }
        Log.i(TAG, "import queued: " + new File(entry.optString("path")).getName() + " -> " + g.optString("label"));
        return null;
    }

    /** Episode ids of season/ep..endEp, null when the series has no episodes loaded yet, empty when not found. */
    private static JSONArray episodeIds(Context c, int seriesId, int season, int ep, int endEp) throws Exception {
        if (season < 0 || ep <= 0) return new JSONArray();
        JSONArray all = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            all = SonarrApi.get(c).episodes(seriesId);
            if (all.length() > 0) break;
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (all == null || all.length() == 0) return null;
        int last = Math.max(ep, endEp);
        JSONArray ids = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.optJSONObject(i);
            if (e == null || e.optInt("seasonNumber", -1) != season) continue;
            int n = e.optInt("episodeNumber", -1);
            if (n >= ep && n <= last) ids.put(e.optInt("id"));
        }
        return ids;
    }

    private static int addMovie(Context c, JSONObject lookup) throws Exception {
        RadarrApi api = RadarrApi.get(c);
        String root = firstRoot(api.rootFolders(), MediaStorageManager.getInstance(c).getMoviesDir());
        int profile = commonProfile(api.movies(), api.qualityProfiles());
        JSONObject added = api.addMovie(lookup, root, profile, true, "announced", false);
        int id = added.optInt("id", 0);
        return id > 0 ? id : libraryId(c, false, lookup);
    }

    private static int addSeries(Context c, JSONObject lookup) throws Exception {
        SonarrApi api = SonarrApi.get(c);
        String root = firstRoot(api.rootFolders(), MediaStorageManager.getInstance(c).getTvDir());
        int profile = commonProfile(api.series(), api.qualityProfiles());
        // nothing monitored and no search: only the file that is here is imported
        api.addSeries(lookup, root, profile, "none", true, lookup.optString("seriesType", "standard"), false);
        return libraryId(c, true, lookup);
    }

    private static String firstRoot(JSONArray roots, File fallback) {
        for (int i = 0; roots != null && i < roots.length(); i++) {
            JSONObject r = roots.optJSONObject(i);
            if (r != null && !r.optString("path").isEmpty()) return r.optString("path");
        }
        return fallback.getAbsolutePath();
    }

    /** The quality profile most of the library uses, else the first one. */
    private static int commonProfile(JSONArray items, JSONArray profiles) {
        Map<Integer, Integer> count = new HashMap<>();
        int best = -1;
        int bestN = 0;
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            int q = o.optInt("qualityProfileId", -1);
            if (q <= 0) continue;
            int n = count.containsKey(q) ? count.get(q) + 1 : 1;
            count.put(q, n);
            if (n > bestN) {
                bestN = n;
                best = q;
            }
        }
        if (best > 0) return best;
        JSONObject first = profiles != null && profiles.length() > 0 ? profiles.optJSONObject(0) : null;
        return first != null ? first.optInt("id", 1) : 1;
    }

    // ------------------------------------------------------------------ helpers

    /** Counts an automatic import of {@code path}; false once it was tried {@link #MAX_TRIES} times. */
    private static boolean takeTry(Context c, String path) {
        JSONObject o = readObject(c, K_TRIES);
        int n = o.optInt(path, 0);
        if (n >= MAX_TRIES) return false;
        try {
            o.put(path, n + 1);
            // forget files that are gone
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                if (!new File(it.next()).exists()) it.remove();
            }
        } catch (Throwable ignored) {
            // keep going
        }
        prefs(c).edit().putString(K_TRIES, o.toString()).apply();
        return true;
    }

    private static boolean isAddedByUs(Context c, String svc, int id) {
        JSONObject o = readObject(c, K_ADDED);
        JSONArray a = o.optJSONArray(svc);
        for (int i = 0; a != null && i < a.length(); i++) if (a.optInt(i) == id) return true;
        return false;
    }

    private static void markAddedByUs(Context c, String svc, int id) {
        try {
            JSONObject o = readObject(c, K_ADDED);
            JSONArray a = o.optJSONArray(svc);
            if (a == null) a = new JSONArray();
            a.put(id);
            while (a.length() > 200) a.remove(0);
            o.put(svc, a);
            prefs(c).edit().putString(K_ADDED, o.toString()).apply();
        } catch (Throwable ignored) {
            // only a hint
        }
    }

    /** The movie, or every matched episode, already has a file in the library. */
    private static boolean alreadyHasFile(boolean sonarr, JSONObject matched, JSONArray eps) {
        if (!sonarr) return matched.optBoolean("hasFile", false) || matched.optJSONObject("movieFile") != null;
        if (eps == null || eps.length() == 0) return false;
        for (int i = 0; i < eps.length(); i++) {
            JSONObject e = eps.optJSONObject(i);
            if (e == null || !(e.optBoolean("hasFile", false) || e.optInt("episodeFileId", 0) > 0)) return false;
        }
        return true;
    }

    private static String rejections(JSONObject cand) {
        JSONArray rej = cand.optJSONArray("rejections");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; rej != null && i < rej.length(); i++) {
            JSONObject r = rej.optJSONObject(i);
            if (r == null || !"permanent".equalsIgnoreCase(r.optString("type", "permanent"))) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(r.optString("reason"));
        }
        return sb.toString();
    }

    private static boolean isSample(JSONObject cand) {
        JSONArray rej = cand.optJSONArray("rejections");
        for (int i = 0; rej != null && i < rej.length(); i++) {
            JSONObject r = rej.optJSONObject(i);
            if (r != null && r.optString("reason").toLowerCase(Locale.ROOT).contains("sample")) return true;
        }
        String n = new File(cand.optString("path")).getName().toLowerCase(Locale.ROOT);
        return n.matches("(?:.*[^a-z])?sample(?:[^a-z].*)?");
    }

    /** Folders / files of torrents that are not finished yet. */
    private static List<String> unfinishedTorrentPaths(Context c) {
        List<String> out = new ArrayList<>();
        try {
            if (!isPortOpen(9091)) return out;
            JSONArray ts = TransmissionApi.get(c).torrentGet(new String[]{"name", "downloadDir", "percentDone", "leftUntilDone"}, null);
            for (int i = 0; i < ts.length(); i++) {
                JSONObject t = ts.optJSONObject(i);
                if (t == null) continue;
                if (t.optLong("leftUntilDone", 0) > 0 || t.optDouble("percentDone", 1.0) < 1.0) {
                    out.add(new File(t.optString("downloadDir"), t.optString("name")).getAbsolutePath());
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "torrent list: " + t.getMessage());
        }
        return out;
    }

    private static boolean isUnder(String path, List<String> prefixes) {
        for (String p : prefixes) {
            if (path.equals(p) || path.startsWith(p + "/") || path.startsWith(p + ".")) return true;
        }
        return false;
    }

    private static boolean isPortOpen(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 700);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
                // closed
            }
        }
    }

    private static void copyKey(JSONObject from, JSONObject to, String key) throws Exception {
        if (from.has(key) && !from.isNull(key)) to.put(key, from.get(key));
    }

    private static JSONArray readArray(Context c, String k) {
        try {
            return new JSONArray(prefs(c).getString(k, "[]"));
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static JSONObject readObject(Context c, String k) {
        try {
            return new JSONObject(prefs(c).getString(k, "{}"));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }
}
