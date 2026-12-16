package com.medram.aurelserver.services

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which players watched from Aurel Server in the last day, for the anonymous usage stats: the Stremio & Nuvio addon
 * (it asks the app for a Jellyfin token on every request), the Jellyfin apps seen in Jellyfin's sessions, and the
 * known video players on this phone (only with the notification access the Trakt feature already uses).
 * Only player names leave the phone: never titles, users, devices or addresses.
 */
object PlaybackStats {
    private const val PREFS = "playback_stats"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    const val ADDON = "addon"

    /** The device id the addon signs in to Jellyfin with (same since the Jellyarr days). */
    private const val ADDON_DEVICE = "jellyarr-bridge"

    /** The app's own Jellyfin clients: browsing the library from the app is not watching. */
    private val OWN_DEVICES = setOf("fishbowl-library")
    private val OWN_CLIENTS = setOf("aurel server")

    /** Package fragments of known players, matched in order; anything else is not counted. */
    private val PLAYERS = listOf(
        "stremio" to "Stremio", "nuvio" to "Nuvio", "jellyfin" to "Jellyfin", "findroid" to "Findroid",
        "org.videolan" to "VLC", "com.mxtech" to "MX Player", "justplayer" to "Just Player", "is.xyz.mpv" to "mpv",
        "org.xbmc.kodi" to "Kodi", "moonfin" to "Moonfin", "wholphin" to "Wholphin", "streamyfin" to "Streamyfin",
    )

    @Volatile private var addonSavedAt = 0L

    /** Called on every addon request: kept in memory, written at most once a minute. */
    @JvmStatic
    fun addonUsed(c: Context) {
        val now = System.currentTimeMillis()
        if (now - addonSavedAt < 60_000) return
        addonSavedAt = now
        try { record(c, listOf(ADDON), now) } catch (_: Throwable) {}
    }

    /** Client names in a Jellyfin /Sessions answer; the addon is named [ADDON], the app's own clients are left out. */
    @JvmStatic
    fun clientsFromSessions(json: String): List<String> {
        val arr = try { JSONArray(json) } catch (_: Throwable) { return emptyList() }
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val device = s.optString("DeviceId")
            val client = s.optString("Client").trim()
            when {
                device == ADDON_DEVICE -> out.add(ADDON)
                device in OWN_DEVICES || client.lowercase() in OWN_CLIENTS || client.isEmpty() -> {}
                else -> out.add(client.take(24))
            }
        }
        return out.toList()
    }

    /** The player's name for a package, or null when it is not a known video player. */
    @JvmStatic
    fun playerName(pkg: String): String? {
        val p = pkg.lowercase()
        return PLAYERS.firstOrNull { p.contains(it.first) }?.second
    }

    private fun load(c: Context): JSONObject =
        try { JSONObject(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("seen", "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }

    @Synchronized
    private fun record(c: Context, names: Collection<String>, now: Long) {
        if (names.isEmpty()) return
        val o = load(c)
        for (n in names) o.put(n, now)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("seen", prune(o, now).toString()).apply()
    }

    /** Drops names not seen for a day. */
    @JvmStatic
    fun prune(o: JSONObject, now: Long): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) { val t = o.optLong(k); if (now - t < DAY_MS) out.put(k, t) }
        return out
    }

    /**
     * Looks once (from the stats thread) and returns what was seen in the last day: [ADDON], Jellyfin client names,
     * and phone players as "phone:<name>".
     */
    @JvmStatic
    fun poll(c: Context): Pair<List<String>, List<String>> {
        val now = System.currentTimeMillis()
        try {
            JellyfinLibraryClient.recentSessionsJson(c, 600)?.let { record(c, clientsFromSessions(it), now) }
        } catch (_: Throwable) {}
        try {
            if (ExternalPlayback.hasAccess(c)) {
                record(c, ExternalPlayback.snapshots(c).mapNotNull { playerName(it.pkg) }.map { "phone:$it" }, now)
            }
        } catch (_: Throwable) {}
        val o = prune(load(c), now)
        val all = o.keys().asSequence().toList().sorted()
        return all.filter { !it.startsWith("phone:") } to all.filter { it.startsWith("phone:") }.map { it.removePrefix("phone:") }
    }
}
