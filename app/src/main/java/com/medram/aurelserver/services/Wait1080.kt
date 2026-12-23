package com.medram.aurelserver.services

import com.medram.aurelserver.ui.F
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * "720p only when there is no 1080p" in time: the 720p release of a new title often comes out minutes to hours before the
 * 1080p one, and Radarr / Sonarr take the first release their profile allows. Their own delay profile holds a release back
 * until it is [HOURS] old, but lets the best quality of the profile through at once: a 1080p release never waits, and a
 * 720p one is taken only when no 1080p came. Releases that are older than that do not wait at all.
 *
 * Only titles on the app's own profile wait. The delay profile asks for a tag, and the service itself puts the tag on and
 * takes it off with an auto tag that looks at the title's quality profile, whoever added the title. Other profiles and the
 * user's own delay profiles stay as they are. The services never make a search wait that somebody started by hand.
 */
internal object Wait1080 {
    /** YTS: 1080p follows 720p within 4.5 hours for 99 films in 100, 8 at most. Other sites are slower. */
    const val HOURS = 12

    private const val TAG = "aurel-1080p-first"
    private const val AUTO_TAG = "Aurel Server: 1080p first"
    private const val HOUR_MS = 3_600_000L

    /** True when what came out [time] ago (in ms) may still wait. */
    fun fresh(time: Long): Boolean = time < HOURS * HOUR_MS

    /** True for a 720p release in the queue of a service that is held back. */
    fun holds(record: JSONObject): Boolean = record.optString("status").equals("delay", true) &&
        record.optJSONObject("quality")?.optJSONObject("quality")?.optInt("resolution") == 720

    /** How many titles of [queue] have such a release. */
    fun held(queue: JSONObject): Int = queue.optJSONArray("records").rows().filter(::holds).distinctBy { it.optInt("seriesId", it.optInt("movieId")) }.size

    /** The titles of [app] on quality profile [profile] wait for their 1080p release from now on, or no longer. */
    fun set(arr: Rest, app: String, profile: Int, on: Boolean) {
        fun JSONObject.tagged(tag: Int) = optJSONArray("tags").let { a -> (0 until (a?.length() ?: 0)).any { a!!.optInt(it) == tag } }

        val known = arr.list("/tag").firstOrNull { it.optString("label") == TAG }?.getInt("id")
        if (!on) {
            if (known != null) for (d in arr.list("/delayprofile")) if (d.tagged(known)) arr.call("DELETE", "/delayprofile/${d.getInt("id")}", null)
            return
        }
        val tag = known ?: JSONObject(arr.call("POST", "/tag", JSONObject().put("label", TAG).toString())).getInt("id")
        val tags = JSONArray().put(tag)

        /** Creates what [mine] finds nothing for, else brings it up to date; the rest of it is left as it is. */
        fun save(path: String, wanted: JSONObject, mine: (JSONObject) -> Boolean) {
            val old = arr.list(path).firstOrNull(mine)
            if (old == null) arr.call("POST", path, wanted.toString())
            else {
                for (key in wanted.keys()) old.put(key, wanted.get(key))
                arr.call("PUT", "$path/${old.getInt("id")}", old.toString())
            }
        }
        val isProfile = JSONObject().put("name", "Quality profile").put("implementation", "QualityProfileSpecification")
            .put("negate", false).put("required", true)
            .put("fields", JSONArray().put(JSONObject().put("name", "value").put("value", profile)))
        save("/autotagging", JSONObject().put("name", AUTO_TAG).put("removeTagsAutomatically", true).put("tags", tags)
            .put("specifications", JSONArray().put(isProfile))) { it.optString("name") == AUTO_TAG }
        save("/delayprofile", JSONObject().put("enableUsenet", true).put("enableTorrent", true).put("preferredProtocol", "torrent")
            .put("usenetDelay", 0).put("torrentDelay", HOURS * 60).put("bypassIfHighestQuality", true).put("tags", tags)) { it.tagged(tag) }

        // The auto tag looks at a title when it is added or changed: those that are there already are tagged here.
        val path = if (app == "radarr") "/movie" else "/series"
        val here = arr.list(path).filter { it.optInt("qualityProfileId") == profile && !it.tagged(tag) }.map { it.getInt("id") }
        if (here.isNotEmpty()) arr.call("PUT", "$path/editor", JSONObject().put(if (app == "radarr") "movieIds" else "seriesIds", JSONArray(here))
            .put("tags", tags).put("applyTags", "add").toString())
    }

    private val looked: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    /**
     * In the last hour before a held 720p release is taken, the sites are asked once more: its 1080p release may have come
     * out while the phone was offline. A search by command takes the best there is at once, 720p when there still is no other.
     */
    fun lastLook(arr: Rest, app: String, profile: Int, now: Long = System.currentTimeMillis()) {
        val (title, item) = if (app == "radarr") "movie" to "movieId" else "series" to "episodeId"
        val queue = JSONObject(arr.call("GET", "/queue?page=1&pageSize=200&include" + (if (app == "radarr") "Movie" else "Series") + "=true", null))
        val ids = queue.optJSONArray("records").rows().filter { r ->
            holds(r) && r.optJSONObject(title)?.optInt("qualityProfileId") == profile &&
                F.parseIso(r.optString("estimatedCompletionTime")).let { it > 0 && it - now < HOUR_MS }
        }.filter { looked.add("$app ${it.optInt(item)} ${it.optString("title")}") }.map { it.optInt(item) }.filter { it > 0 }.distinct()
        if (ids.isEmpty()) return
        val search = if (app == "radarr") JSONObject().put("name", "MoviesSearch").put("movieIds", JSONArray(ids))
        else JSONObject().put("name", "EpisodeSearch").put("episodeIds", JSONArray(ids))
        arr.call("POST", "/command", search.toString())
    }
}
