package com.jellyarr.app.services;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Live Trakt scrobble: every 15 s the app looks at what is playing and tells Trakt (start, pause, stop with the real
 * progress), so Trakt shows "watching now" and keeps the progress of an unfinished title.
 * <ul>
 * <li>Played in Jellyfin itself: Jellyfin's sessions of the Trakt user (the first administrator).</li>
 * <li>Played in Stremio / Nuvio through the Jellyarr addon: the addon saves the position in Jellyfin every 30 s, so a
 * title whose position was saved in the last 75 s is playing.</li>
 * </ul>
 * A stop at 80 % or more is a watch for Trakt: it goes into the local copy of Trakt's watched list so the history sync
 * does not send it a second time.
 */
public final class TraktScrobble {
    private static final String TAG = "TraktScrobble";
    static final long EVERY_S = 15;
    static final long ADDON_ACTIVE_MS = 75_000L;
    static final long RESTART_MS = 5 * 60_000L;

    private TraktScrobble() {}

    static final class Play {
        String id, title = "", source;
        JSONObject body;
        List<String> keys = new ArrayList<>();
        double progress;
        boolean paused;
        long sentAt;
    }

    private static ScheduledExecutorService ex;
    private static final Map<String, Play> playing = new HashMap<>();
    private static final Map<String, Long> endedInJellyfin = new HashMap<>();
    private static final Map<String, Play> templates = new HashMap<>();
    private static String uid;
    private static long uidAt;

    public static boolean isEnabled(Context c) { return TraktApi.prefs(c).getBoolean("scrobble", true); }
    public static void setEnabled(Context c, boolean on) { TraktApi.prefs(c).edit().putBoolean("scrobble", on).apply(); }

    /** What is being scrobbled now, or what was last, for the settings page. */
    public static String status(Context c) { return TraktApi.prefs(c).getString("scrobble_status", ""); }

    private static void setStatus(Context c, String s) { TraktApi.prefs(c).edit().putString("scrobble_status", s).apply(); }

    public static synchronized void start(Context c) {
        if (ex != null) return;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "trakt-scrobble");
            t.setDaemon(true);
            return t;
        });
        ex.scheduleWithFixedDelay(() -> {
            try { tick(app); } catch (Throwable t) { Log.w(TAG, "tick: " + t.getMessage()); }
        }, 20, EVERY_S, TimeUnit.SECONDS);
    }

    /** Percent of {@code pos} in {@code runtime} (ticks), 0..100. */
    static double percent(long pos, long runtime) {
        if (runtime <= 0 || pos <= 0) return 0;
        return Math.max(0, Math.min(100, Math.round(pos * 10000.0 / runtime) / 100.0));
    }

    static long parseDate(String s) {
        if (s == null || s.length() < 19) return 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(s.substring(0, 19)).getTime();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void tick(Context c) throws Exception {
        if (!isEnabled(c) || !TraktApi.isConnected(c)) {
            playing.clear();
            return;
        }
        if (!JellyfinLibraryClient.isReachable()) return;
        long now = System.currentTimeMillis();
        if (uid == null || now - uidAt > 10 * 60_000L) { uid = TraktSync.userId(c); uidAt = now; }

        Map<String, Play> cur = new HashMap<>();
        JSONArray sessions = new JSONArray(TraktSync.jf(c, "GET", "/Sessions?ActiveWithinSeconds=120", null));
        for (int i = 0; i < sessions.length(); i++) {
            JSONObject s = sessions.optJSONObject(i);
            if (s == null || !uid.equalsIgnoreCase(s.optString("UserId"))) continue;
            JSONObject npi = s.optJSONObject("NowPlayingItem");
            if (npi == null) continue;
            String type = npi.optString("Type");
            if (!"Movie".equals(type) && !"Episode".equals(type)) continue;
            Play p = build(c, npi.optString("Id"));
            if (p == null) continue;
            JSONObject ps = s.optJSONObject("PlayState");
            p.progress = percent(ps == null ? 0 : ps.optLong("PositionTicks"), npi.optLong("RunTimeTicks"));
            p.paused = ps != null && ps.optBoolean("IsPaused");
            p.source = "jellyfin";
            cur.put(p.id, p);
        }

        JSONObject recent = new JSONObject(TraktSync.jf(c, "GET", "/Users/" + uid + "/Items?Recursive=true&IncludeItemTypes=Movie,Episode"
                + "&SortBy=DatePlayed&SortOrder=Descending&Limit=5&EnableUserData=true&EnableImages=false", null));
        JSONArray items = recent.optJSONArray("Items");
        for (Iterator<Map.Entry<String, Long>> it = endedInJellyfin.entrySet().iterator(); it.hasNext(); ) {
            if (now - it.next().getValue() > 5 * 60_000L) it.remove();
        }
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("Id");
            JSONObject ud = item.optJSONObject("UserData");
            if (ud == null || ud.optBoolean("Played") || cur.containsKey(id) || endedInJellyfin.containsKey(id)) continue;
            if (now - parseDate(ud.optString("LastPlayedDate", null)) > ADDON_ACTIVE_MS) continue;
            long pos = ud.optLong("PlaybackPositionTicks");
            if (pos <= 0) continue;
            Play p = build(c, id);
            if (p == null) continue;
            p.progress = percent(pos, item.optLong("RunTimeTicks"));
            p.source = "addon";
            cur.put(id, p);
        }

        for (Play p : cur.values()) {
            Play old = playing.get(p.id);
            p.sentAt = old == null ? 0 : old.sentAt;
            boolean changed = old == null || old.paused != p.paused;
            if (changed || (!p.paused && now - p.sentAt > RESTART_MS)) {
                if (send(c, p.paused ? "pause" : "start", p)) p.sentAt = now;
            }
        }
        for (Play old : playing.values()) {
            if (cur.containsKey(old.id)) continue;
            if ("jellyfin".equals(old.source)) endedInJellyfin.put(old.id, now);
            send(c, "stop", old);
            if (old.progress >= 80) TraktSync.addKnown(c, old.keys);
        }
        playing.clear();
        playing.putAll(cur);
    }

    private static boolean send(Context c, String action, Play p) {
        try {
            JSONObject body = new JSONObject(p.body.toString()).put("progress", p.progress);
            TraktApi.post(c, "/scrobble/" + action, body.toString());
            String what = "start".equals(action) ? "Watching" : "pause".equals(action) ? "Paused" : "Stopped";
            setStatus(c, what + ": " + p.title + " · " + Math.round(p.progress) + "% · " + ("addon".equals(p.source) ? "Stremio / Nuvio" : "Jellyfin"));
            return true;
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            if (m.contains("HTTP 409")) return true; // Trakt already has this scrobble
            Log.w(TAG, action + ": " + m);
            setStatus(c, "Failed: " + m);
            return false;
        }
    }

    /** What Trakt needs to know about a Jellyfin movie or episode, or null when it has no usable id. */
    private static Play build(Context c, String id) throws Exception {
        Play t = templates.get(id);
        if (t == null) {
            JSONObject it = new JSONObject(TraktSync.jf(c, "GET", "/Users/" + uid + "/Items/" + id, null));
            t = new Play();
            t.id = id;
            if ("Movie".equals(it.optString("Type"))) {
                JSONObject p = it.optJSONObject("ProviderIds");
                JSONObject ids = TraktSync.traktIds(p, false);
                if (ids.length() == 0) return null;
                t.body = new JSONObject().put("movie", new JSONObject().put("ids", ids));
                t.keys.addAll(TraktSync.movieKeys(p));
                t.title = it.optString("Name") + (it.optInt("ProductionYear") > 0 ? " (" + it.optInt("ProductionYear") + ")" : "");
            } else {
                int sn = it.optInt("ParentIndexNumber", -1), en = it.optInt("IndexNumber", -1);
                String sid = it.optString("SeriesId", "");
                if (sn < 0 || en < 0 || sid.isEmpty()) return null;
                JSONObject series = new JSONObject(TraktSync.jf(c, "GET", "/Users/" + uid + "/Items/" + sid, null));
                JSONObject p = series.optJSONObject("ProviderIds");
                JSONObject ids = TraktSync.traktIds(p, true);
                if (ids.length() == 0) return null;
                t.body = new JSONObject().put("show", new JSONObject().put("ids", ids))
                        .put("episode", new JSONObject().put("season", sn).put("number", en));
                for (String k : TraktSync.showKeys(p)) t.keys.add(TraktSync.episodeKey(k, sn, en));
                t.title = series.optString("Name") + String.format(Locale.US, " S%02dE%02d", sn, en);
            }
            if (templates.size() > 200) templates.clear();
            templates.put(id, t);
        }
        Play p = new Play();
        p.id = t.id;
        p.title = t.title;
        p.body = t.body;
        p.keys = t.keys;
        return p;
    }
}
