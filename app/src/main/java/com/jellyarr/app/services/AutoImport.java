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
 * <p>A pass (every 10 minutes while Radarr / Sonarr run, or CHECK in the Media tab):
 * <ol>
 *   <li>Radarr and Sonarr are asked to process their finished downloads (RefreshMonitoredDownloads).</li>
 *   <li>Their download folders are scanned with their own Manual Import. A file is looked at only when it is not
 *       part of an unfinished torrent in Transmission (finished torrents, and files Transmission does not know, are)
 *       and when Radarr / Sonarr have not imported it already (their import history).</li>
 *   <li>A file they match is imported (copy: the download stays for seeding and is deleted later by the downloads
 *       cleanup). A file they do not match is identified from its name ({@link MediaNameParser}): when the movie /
 *       series has the same title (and year) and is not in the library yet, it is added (no search) and imported.</li>
 *   <li>Every import is checked: the app waits for Radarr / Sonarr's import command and looks whether the movie /
 *       episode now has a file. When it does not, the app copies the file into the movie / season folder itself and
 *       asks Radarr / Sonarr to rescan it.</li>
 *   <li>Anything else (already in the library, refused, not identified, or the copy failed) waits in the Media tab.</li>
 * </ol>
 */
public final class AutoImport {

    private static final String TAG = "AutoImport";
    private static final String PREFS = "jellyarr_auto_import";
    private static final String K_ENABLED = "enabled";
    private static final String K_PENDING = "pending";
    private static final String K_IGNORED = "ignored";
    private static final String K_ADDED = "added_by_us";
    private static final String K_LAST_RUN = "last_run";
    private static final String K_LAST_SUMMARY = "last_summary";

    /** A file written to in the last minute (being copied in by hand) is left for the next pass. */
    private static final long QUIET_MS = 60_000L;
    private static final String K_IMPORTED = "imported";
    /** Longest wait for Radarr / Sonarr to finish copying one file. */
    private static final long COMMAND_TIMEOUT_MS = 20 * 60_000L;
    private static final long MIN_VIDEO_BYTES = 20L * 1024 * 1024;

    private static final Object LOCK = new Object();

    /** Told when the pending list changes (the Media tab refreshes its notice). Called on a background thread. */
    public interface Listener {
        void onPendingChanged();
    }

    private static volatile Listener listener;
    private static volatile String status = "";

    /** What a running pass is doing ("Copying Dune (2021)..."), empty when idle. */
    public static String status() {
        return status;
    }

    private static void setStatus(String s) {
        status = s == null ? "" : s;
        notifyChanged();
    }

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
            MediaStorageManager sm = MediaStorageManager.getInstance(c);
            boolean radarrUp = RadarrApi.isPortOpen();
            boolean sonarrUp = isPortOpen(8989);
            try {
                setStatus("Checking downloads…");
                List<String> busy = unfinishedTorrentPaths(c);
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
                Map<String, Long> imported = importedPaths(c);
                if (radarrUp) {
                    Set<String> importing = importingDownloads(c, false);
                    for (File dir : new File[]{sm.getRadarrDownloadsDir(), new File(sm.getDownloadsDir(), "torrents/radarr")}) {
                        scanFolder(c, "radarr", dir, null, busy, imported, importing, pend, stillThere, sum);
                    }
                    for (File dir : looseRoots(sm)) {
                        scanFolder(c, "radarr", dir, p -> !inCategoryFolder(sm, p) && !looksLikeEpisode(p, dir), busy, imported, importing, pend, stillThere, sum);
                    }
                }
                if (sonarrUp) {
                    Set<String> importing = importingDownloads(c, true);
                    for (File dir : new File[]{sm.getSonarrDownloadsDir(), new File(sm.getDownloadsDir(), "torrents/sonarr")}) {
                        scanFolder(c, "sonarr", dir, null, busy, imported, importing, pend, stillThere, sum);
                    }
                    for (File dir : looseRoots(sm)) {
                        scanFolder(c, "sonarr", dir, p -> !inCategoryFolder(sm, p) && looksLikeEpisode(p, dir), busy, imported, importing, pend, stillThere, sum);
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
                    .putLong(K_LAST_RUN, System.currentTimeMillis())
                    .putString(K_LAST_SUMMARY, sum.text(pend.size()))
                    .apply();
            if (sum.any()) Log.i(TAG, sum.text(pend.size()));
            setStatus("");
        }
    }

    /**
     * Files already in the library: Radarr / Sonarr's import history (the source path of each import) plus the files
     * this class imported. Path -> time of the import (ms). Used here and by the downloads cleanup.
     */
    public static Map<String, Long> importedPaths(Context ctx) {
        Context c = ctx.getApplicationContext();
        Map<String, Long> out = new HashMap<>();
        JSONObject own = readObject(c, K_IMPORTED);
        for (Iterator<String> it = own.keys(); it.hasNext(); ) {
            String k = it.next();
            out.put(k, own.optLong(k));
        }
        for (int svc = 0; svc < 2; svc++) {
            try {
                boolean sonarr = svc == 1;
                if (sonarr ? !isPortOpen(8989) : !RadarrApi.isPortOpen()) continue;
                JSONArray h = sonarr ? SonarrApi.get(c).recentImports(250) : RadarrApi.get(c).recentImports(250);
                for (int i = 0; i < h.length(); i++) {
                    JSONObject r = h.optJSONObject(i);
                    JSONObject d = r == null ? null : r.optJSONObject("data");
                    String dropped = d == null ? "" : d.optString("droppedPath", "");
                    if (dropped.isEmpty()) continue;
                    long when = parseIso(r.optString("date"));
                    Long prev = out.get(dropped);
                    if (prev == null || when > prev) out.put(dropped, when);
                }
            } catch (Throwable t) {
                Log.d(TAG, "history: " + t.getMessage());
            }
        }
        return out;
    }

    private static void recordImported(Context c, String path) {
        try {
            JSONObject o = readObject(c, K_IMPORTED);
            o.put(path, System.currentTimeMillis());
            // forget files that are gone
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                if (!new File(it.next()).exists()) it.remove();
            }
            prefs(c).edit().putString(K_IMPORTED, o.toString()).apply();
        } catch (Throwable ignored) {
            // only used to clean up later
        }
    }

    private static long parseIso(String s) {
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return f.parse(s.length() > 19 ? s.substring(0, 19) : s).getTime();
        } catch (Throwable t) {
            return System.currentTimeMillis();
        }
    }

    /** downloadIds that Radarr / Sonarr are importing right now (left alone this pass). */
    private static Set<String> importingDownloads(Context c, boolean sonarr) {
        Set<String> out = new HashSet<>();
        try {
            JSONObject q = sonarr ? SonarrApi.get(c).queue(1, 200) : RadarrApi.get(c).queue(1, 200);
            JSONArray recs = q.optJSONArray("records");
            for (int i = 0; recs != null && i < recs.length(); i++) {
                JSONObject r = recs.optJSONObject(i);
                if (r != null && "importing".equalsIgnoreCase(r.optString("trackedDownloadState"))) {
                    out.add(r.optString("downloadId").toUpperCase(Locale.ROOT));
                }
            }
        } catch (Throwable t) {
            Log.d(TAG, "queue: " + t.getMessage());
        }
        return out;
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

    /** Folders where Transmission puts torrents that have no Radarr / Sonarr category (and the old default, Downloads). */
    private static List<File> looseRoots(MediaStorageManager sm) {
        List<File> out = new ArrayList<>();
        for (File f : new File[]{sm.getTransmissionDownloadsDir(), sm.getTorrents(), sm.getDownloadsDir()}) {
            boolean dup = false;
            for (File o : out) if (o.getAbsolutePath().equals(f.getAbsolutePath())) dup = true;
            if (!dup) out.add(f);
        }
        return out;
    }

    /** Inside a category folder (they are scanned on their own). */
    private static boolean inCategoryFolder(MediaStorageManager sm, String path) {
        File dl = sm.getDownloadsDir();
        for (File f : new File[]{sm.getRadarrDownloadsDir(), sm.getSonarrDownloadsDir(),
                new File(dl, "torrents/radarr"), new File(dl, "torrents/sonarr")}) {
            if (path.startsWith(f.getAbsolutePath() + "/")) return true;
        }
        return false;
    }

    private static boolean looksLikeEpisode(String path, File root) {
        File f = new File(path);
        File parent = f.getParentFile();
        String parentName = parent != null && !parent.equals(root) ? parent.getName() : null;
        return MediaNameParser.parse(f.getName(), parentName).episode;
    }

    private static void scanFolder(Context c, String svc, File dir, java.util.function.Predicate<String> accept, List<String> busy, Map<String, Long> imported,
                                   Set<String> importing, Map<String, JSONObject> pend, Set<String> stillThere, Summary sum) {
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
            if (accept != null && !accept.test(path)) continue;
            if (path.toLowerCase(Locale.ROOT).endsWith(".part") || isUnder(path, busy)) continue;
            if (size < MIN_VIDEO_BYTES || isSample(cand)) continue;
            if (imported.containsKey(path) && !knownButEmpty(cand, sonarr)) continue; // already in the library; the download is kept for seeding
            String dl = cand.optString("downloadId", "").toUpperCase(Locale.ROOT);
            if (!dl.isEmpty() && importing.contains(dl)) continue; // Radarr / Sonarr are on it right now
            stillThere.add(path);
            if (f.lastModified() > 0 && now - f.lastModified() < QUIET_MS) continue;
            if (ignored.has(path) && ignored.optLong(path) == size) continue;
            if (pend.containsKey(path) && pend.get(path).optLong("size") == size) continue; // waiting for the user
            try {
                setStatus((sonarr ? "Sonarr: " : "Radarr: ") + f.getName());
                handle(c, svc, dir, cand, path, size, pend, sum);
            } catch (Throwable t) {
                Log.w(TAG, svc + " " + f.getName() + ": " + t.getMessage());
            }
        }
    }

    /**
     * Radarr / Sonarr know this file's movie / episodes, yet they have no file: an import that was recorded but
     * did not leave a file in the library (an empty movie folder). It is tried again.
     */
    private static boolean knownButEmpty(JSONObject cand, boolean sonarr) {
        JSONObject matched = cand.optJSONObject(sonarr ? "series" : "movie");
        JSONArray eps = cand.optJSONArray("episodes");
        if (matched == null || matched.optInt("id") <= 0) return false;
        if (sonarr && (eps == null || eps.length() == 0)) return false;
        return !alreadyHasFile(sonarr, matched, eps);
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
            if (rej.isEmpty() || isAddedByUs(c, svc, matched.optInt("id"))) {
                // Radarr / Sonarr know it but left it there: force the import
                String err = importWithGuess(c, entry, g, false);
                if (err == null) {
                    sum.imported++;
                    pend.remove(path);
                    return;
                }
                rej = err;
            }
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

    /** Folders of torrents that are not finished yet (for the organizer's list). */
    public static List<String> unfinishedPaths(Context ctx) {
        return unfinishedTorrentPaths(ctx.getApplicationContext());
    }

    /**
     * The organizer's "Radarr / Sonarr" engine for one file: the same identification, adding and checked import as
     * the automatic pass, but with the file's own move / copy choice. Returns null when the file is in the library,
     * otherwise why not (Radarr / Sonarr's own words).
     */
    public static String organizeOne(Context ctx, File file, boolean episode) {
        Context c = ctx.getApplicationContext();
        synchronized (LOCK) {
            try {
                String svc = episode ? "sonarr" : "radarr";
                if (episode ? !isPortOpen(8989) : !RadarrApi.isPortOpen()) {
                    return (episode ? "Sonarr" : "Radarr") + " is not running.";
                }
                File dir = file.getParentFile();
                if (dir == null) return "Cannot read the folder.";
                JSONArray cands = episode ? SonarrApi.get(c).manualImportCandidates(dir.getAbsolutePath())
                        : RadarrApi.get(c).manualImportCandidates(dir.getAbsolutePath());
                JSONObject cand = null;
                for (int i = 0; i < cands.length(); i++) {
                    JSONObject o = cands.optJSONObject(i);
                    if (o != null && file.getAbsolutePath().equals(o.optString("path"))) cand = o;
                }
                if (cand == null) return (episode ? "Sonarr" : "Radarr") + " did not list this file.";
                MediaStorageManager sm = MediaStorageManager.getInstance(c);
                File root = dir;
                for (File r : new File[]{sm.getRadarrDownloadsDir(), sm.getSonarrDownloadsDir(), sm.getDownloadsDir()}) {
                    if (file.getAbsolutePath().startsWith(r.getAbsolutePath() + "/")) { root = r; break; }
                }
                Map<String, JSONObject> tmp = new java.util.LinkedHashMap<>();
                Summary sum = new Summary();
                handle(c, svc, root, cand, file.getAbsolutePath(), file.length(), tmp, sum);
                JSONObject waiting = tmp.get(file.getAbsolutePath());
                if (waiting == null) return null;
                String why = waiting.optString("reason", "");
                return why.isEmpty() ? "Not imported." : why;
            } catch (Throwable t) {
                return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
        }
    }

    /**
     * Imports the file described by {@code entry} into {@code g}: adds the movie / series first when it is not in the
     * library, has Radarr / Sonarr copy it, checks that it arrived and falls back to copying it itself. Returns null
     * when the file is in the library, {@link #RETRY} when a just-added series is not ready yet, otherwise a message.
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
        JSONArray epIds = null;
        if (sonarr) {
            epIds = g.optJSONArray("episodeIds");
            if (epIds == null || epIds.length() == 0) {
                epIds = episodeIds(c, id, g.optInt("season", -1), g.optInt("episode", -1), g.optInt("endEpisode", -1));
            }
            if (epIds == null) return userConfirmed ? "Sonarr is still loading the episodes of this series. Try again in a minute." : RETRY;
            if (epIds.length() == 0) return "Episode not found in this series.";
            g.put("episodeIds", epIds);
            file.put("seriesId", id);
            file.put("episodeIds", epIds);
        } else {
            file.put("movieId", id);
        }
        String path = entry.optString("path");
        String name = new File(path).getName();
        String before = fileState(c, sonarr, id, epIds);

        // 1. Radarr / Sonarr copy it (the download stays for seeding; the cleanup deletes it later)
        setStatus((sonarr ? "Sonarr" : "Radarr") + " → " + g.optString("label"));
        String arrError = null;
        try {
            JSONObject cmd = new JSONObject().put("name", "ManualImport").put("files", new JSONArray().put(file)).put("importMode", "copy");
            JSONObject started = sonarr ? SonarrApi.get(c).startCommand(cmd) : RadarrApi.get(c).startCommand(cmd);
            arrError = waitForCommand(c, sonarr, started.optInt("id", 0));
        } catch (Throwable t) {
            arrError = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        }
        if (imported(c, sonarr, id, epIds, before)) {
            recordImported(c, path);
            Log.i(TAG, "imported by " + svc + ": " + name + " -> " + g.optString("label"));
            return null;
        }
        Log.w(TAG, svc + " did not import " + name + (arrError != null ? ": " + arrError : ""));

        String svcName = sonarr ? "Sonarr" : "Radarr";
        boolean hadFile = sonarr ? before.matches(".*=[1-9].*") : !before.equals("-") && !before.equals("?");
        if (hadFile) {
            // replacing a file is left to Radarr / Sonarr: a second copy in the folder would show up twice
            return svcName + ": " + (arrError != null ? arrError : "the file was not imported (it already has one).");
        }

        // 2. Radarr / Sonarr did not: the app copies the file into the movie / season folder and has it rescanned
        setStatus("Copying → " + g.optString("label"));
        String copyError = copyIntoLibrary(c, sonarr, id, g, path);
        if (copyError == null && imported(c, sonarr, id, epIds, before)) {
            recordImported(c, path);
            removeFromQueue(c, sonarr, entry.optString("downloadId"));
            Log.i(TAG, "copied by the app: " + name + " -> " + g.optString("label"));
            return null;
        }
        return svcName + ": " + (arrError != null ? arrError : "the file was not imported.")
                + (copyError != null ? " · Copy: " + copyError : " · " + svcName + " did not register the copied file.");
    }

    /** Waits for a command; null when it completed, otherwise its message. */
    private static String waitForCommand(Context c, boolean sonarr, int cmdId) throws Exception {
        if (cmdId <= 0) return "the import could not be started.";
        long until = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
        while (System.currentTimeMillis() < until) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
            JSONObject st = sonarr ? SonarrApi.get(c).commandStatus(cmdId) : RadarrApi.get(c).commandStatus(cmdId);
            String s = st.optString("status", "").toLowerCase(Locale.ROOT);
            if (s.equals("completed")) return null;
            if (s.equals("failed") || s.equals("aborted") || s.equals("cancelled") || s.equals("orphaned")) {
                String msg = st.optString("exception", "");
                if (msg.isEmpty()) msg = st.optString("message", s);
                int nl = msg.indexOf('\n');
                return nl > 0 ? msg.substring(0, nl) : msg;
            }
        }
        return "the import took too long.";
    }

    /** A fingerprint of the files of the movie / episodes, to tell whether an import changed it. */
    private static String fileState(Context c, boolean sonarr, int id, JSONArray epIds) {
        try {
            if (!sonarr) {
                JSONObject m = RadarrApi.get(c).movie(id);
                JSONObject mf = m.optJSONObject("movieFile");
                return m.optBoolean("hasFile") && mf != null ? mf.optInt("id") + ":" + mf.optString("path") : "-";
            }
            Set<Integer> want = new HashSet<>();
            for (int i = 0; epIds != null && i < epIds.length(); i++) want.add(epIds.optInt(i));
            JSONArray all = SonarrApi.get(c).episodes(id);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < all.length(); i++) {
                JSONObject e = all.optJSONObject(i);
                if (e == null || !want.contains(e.optInt("id"))) continue;
                sb.append(e.optInt("id")).append('=').append(e.optBoolean("hasFile") ? e.optInt("episodeFileId") : 0).append(';');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** True when every target now has a file and it is not the one it had before. */
    private static boolean imported(Context c, boolean sonarr, int id, JSONArray epIds, String before) {
        String after = fileState(c, sonarr, id, epIds);
        if (after.equals("?") || after.equals(before)) return false;
        if (!sonarr) return !after.equals("-");
        return !after.contains("=0;");
    }

    /**
     * The fallback: copies the download into Radarr / Sonarr's folder for it ("Title (Year)/Title (Year).mkv" or
     * "Series/Season 01/Series - S01E05.mkv"), checks the size, then has Radarr / Sonarr rescan that movie / series
     * (they register the file and rename it to their format). Returns null on success.
     */
    private static String copyIntoLibrary(Context c, boolean sonarr, int id, JSONObject g, String srcPath) {
        File src = new File(srcPath);
        if (!src.canRead()) return "cannot read " + src.getName();
        try {
            String ext = src.getName().contains(".") ? src.getName().substring(src.getName().lastIndexOf('.')) : ".mkv";
            File dir;
            String base;
            if (!sonarr) {
                JSONObject m = RadarrApi.get(c).movie(id);
                String mp = m.optString("path", "");
                if (mp.isEmpty()) return "Radarr has no folder for this movie.";
                dir = new File(mp);
                int y = m.optInt("year", 0);
                base = safeName(m.optString("title", "Movie")) + (y > 0 ? " (" + y + ")" : "");
            } else {
                JSONObject se = SonarrApi.get(c).series(id);
                String sp = se.optString("path", "");
                if (sp.isEmpty()) return "Sonarr has no folder for this series.";
                int season = Math.max(0, g.optInt("season", 1));
                dir = new File(sp, season == 0 ? "Specials" : String.format(Locale.ROOT, "Season %02d", season));
                int ep = g.optInt("episode", 1);
                int endEp = g.optInt("endEpisode", -1);
                base = safeName(se.optString("title", "Series")) + String.format(Locale.ROOT, " - S%02dE%02d", season, Math.max(ep, 0))
                        + (endEp > ep ? String.format(Locale.ROOT, "-E%02d", endEp) : "");
            }
            if (!dir.isDirectory() && !dir.mkdirs()) return "cannot create " + dir.getAbsolutePath();
            File dst = new File(dir, base + ext);
            if (!(dst.exists() && dst.length() == src.length())) {
                File tmp = new File(dir, "." + base + ext + ".partial");
                copyFile(src, tmp);
                if (tmp.length() != src.length()) {
                    tmp.delete();
                    return "the copy is incomplete (storage full?)";
                }
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) {
                    tmp.delete();
                    return "cannot rename the copy";
                }
            }
            JSONObject cmd = sonarr ? new JSONObject().put("name", "RescanSeries").put("seriesId", id)
                    : new JSONObject().put("name", "RescanMovie").put("movieId", id);
            JSONObject started = sonarr ? SonarrApi.get(c).startCommand(cmd) : RadarrApi.get(c).startCommand(cmd);
            String err = waitForCommand(c, sonarr, started.optInt("id", 0));
            return err == null ? null : "rescan: " + err;
        } catch (Throwable t) {
            return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        byte[] buf = new byte[1 << 20];
        try (java.io.InputStream in = new java.io.FileInputStream(src);
             java.io.OutputStream out = new java.io.FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    private static String safeName(String s) {
        String t = s.replaceAll("[\\\\/:*?\"<>|\\x00]", " ").replaceAll("\\s+", " ").trim();
        while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
        return t.isEmpty() ? "Unknown" : t;
    }

    /** A download that was imported by hand would stay "import blocked" in the queue: removed (kept in Transmission). */
    private static void removeFromQueue(Context c, boolean sonarr, String downloadId) {
        if (downloadId == null || downloadId.isEmpty()) return;
        try {
            JSONObject q = sonarr ? SonarrApi.get(c).queue(1, 200) : RadarrApi.get(c).queue(1, 200);
            JSONArray recs = q.optJSONArray("records");
            for (int i = 0; recs != null && i < recs.length(); i++) {
                JSONObject r = recs.optJSONObject(i);
                if (r == null || !downloadId.equalsIgnoreCase(r.optString("downloadId"))) continue;
                if (sonarr) SonarrApi.get(c).removeQueueItem(r.optInt("id"), false, false, true);
                else RadarrApi.get(c).removeQueueItem(r.optInt("id"), false, false);
            }
        } catch (Throwable t) {
            Log.d(TAG, "queue cleanup: " + t.getMessage());
        }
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
