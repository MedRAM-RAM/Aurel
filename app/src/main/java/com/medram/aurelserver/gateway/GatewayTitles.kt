package com.medram.aurelserver.gateway

import com.medram.aurelserver.discover.DiscoverRepository
import com.medram.aurelserver.discover.DiscoverRepository.Companion.picture
import com.medram.aurelserver.discover.LibItem
import com.medram.aurelserver.discover.LibState
import com.medram.aurelserver.discover.Title
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** What the gateway's API says about titles that are asked for or could be. JSON in, JSON out, nothing is fetched here. */
internal object GatewayTitles {

    private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

    private fun JSONArray?.texts(most: Int): JSONArray =
        JSONArray((0 until (this?.length() ?: 0)).mapNotNull { this?.optString(it)?.takeIf { t -> t.isNotBlank() } }.take(most))

    /** The day of a time or a date, empty when there is none. */
    private fun day(o: JSONObject, key: String): String = o.optString(key).take(10).takeIf { it.length == 10 && it[4] == '-' }.orEmpty()

    /** "available", "wanted" (asked for, not all here) or "none" (nobody waits for it). */
    fun state(here: LibItem?): String = when {
        here == null -> "none"
        here.state == LibState.AVAILABLE -> "available"
        here.state == LibState.WANTED && here.monitored -> "wanted"
        else -> "none"
    }

    fun brief(t: Title, here: LibItem?): JSONObject = JSONObject().put("imdb", t.imdb).put("type", t.type).put("name", t.name).put("poster", t.poster ?: "")
        .put("background", t.background ?: "").put("year", t.year).put("rating", t.rating).put("genres", JSONArray(t.genres))
        .put("description", t.description).put("state", state(here))

    /**
     * All about one title: [meta] is Cinemeta's record, [own] the one Radarr or Sonarr has (its library's when the title was
     * added, else what it found on the web). Either may be missing. [today] is a day like 2026-12-22.
     */
    fun details(type: String, imdb: String, meta: JSONObject?, own: JSONObject?, here: LibItem?, today: String): JSONObject {
        fun first(vararg of: String?) = of.firstOrNull { !it.isNullOrBlank() }.orEmpty()
        val images = own?.optJSONArray("images")
        val out = JSONObject().put("imdb", imdb).put("type", type).put("state", state(here)).put("added", (here?.id ?: 0) > 0)
            .put("name", first(meta?.optString("name"), own?.optString("title")))
            .put("year", first(meta?.optString("releaseInfo"), own?.optInt("year")?.takeIf { it > 0 }?.toString()))
            .put("description", first(meta?.optString("description"), own?.optString("overview")))
            .put("rating", first(meta?.optString("imdbRating"), own?.optJSONObject("ratings")?.optJSONObject("imdb")?.optDouble("value")?.takeIf { it > 0 }?.toString()))
            .put("minutes", own?.optInt("runtime")?.takeIf { it > 0 } ?: Regex("\\d+").find(meta?.optString("runtime").orEmpty())?.value?.toIntOrNull() ?: 0)
            .put("certification", own?.optString("certification").orEmpty())
            .put("genres", (meta?.optJSONArray("genres") ?: own?.optJSONArray("genres")).texts(6))
            .put("cast", meta?.optJSONArray("cast").texts(12))
            .put("directors", meta?.optJSONArray("director").texts(3))
            .put("trailer", first(meta?.let(DiscoverRepository::trailerOf), own?.optString("youTubeTrailerId")))
            .put("poster", first(meta?.optString("poster"), picture(images, "poster")))
            .put("background", first(meta?.optString("background"), picture(images, "fanart")))
            .put("logo", meta?.optString("logo").orEmpty())
            .put("status", own?.optString("status").orEmpty())
        if (type == "movie") {
            if (own != null) out.put("ready", own.optBoolean("isAvailable", true)).put("cinema", day(own, "inCinemas"))
                .put("home", listOf(day(own, "digitalRelease"), day(own, "physicalRelease")).filter { it.isNotEmpty() }.minOrNull().orEmpty())
        } else {
            out.put("next", own?.optString("nextAiring").orEmpty()).put("seasons", seasons(meta, own, today))
        }
        return out
    }

    /** The seasons with how many episodes there are, how many have been shown and how many are here. Specials are left out. */
    private fun seasons(meta: JSONObject?, own: JSONObject?, today: String): JSONArray {
        val shown = meta?.optJSONArray("videos").objects().groupBy { it.optInt("season") }
        val known = own?.optJSONArray("seasons").objects().associateBy { it.optInt("seasonNumber") }
        val added = (own?.optInt("id") ?: 0) > 0
        val out = JSONArray()
        for (n in (shown.keys + known.keys).filter { it > 0 }.sorted()) {
            val episodes = shown[n].orEmpty()
            val counts = known[n]?.optJSONObject("statistics")
            val aired = episodes.count { day(it, "released").let { d -> d.isNotEmpty() && d <= today } }
            out.put(
                JSONObject().put("number", n)
                    .put("total", maxOf(episodes.size, counts?.optInt("totalEpisodeCount") ?: 0))
                    .put("aired", if (episodes.isEmpty()) counts?.optInt("episodeCount") ?: 0 else aired)
                    .put("have", if (added) counts?.optInt("episodeFileCount") ?: 0 else 0)
                    .put("wanted", added && own?.optBoolean("monitored") == true && known[n]?.optBoolean("monitored") == true)
                    .put("year", episodes.mapNotNull { day(it, "released").take(4).ifEmpty { null } }.minOrNull().orEmpty()),
            )
        }
        return out
    }

    /** What a service is downloading. The episodes of one download, a whole season for one, are one entry. */
    fun queue(records: JSONArray?, service: String): List<JSONObject> {
        val movie = service == "radarr"
        return records.objects().groupBy { it.optString("downloadId").ifEmpty { "#" + it.optInt("id") } }.values.map { all ->
            val r = all.first()
            val title = r.optJSONObject(if (movie) "movie" else "series")
            val episodes = all.mapNotNull { it.optJSONObject("episode") }
                .sortedWith(compareBy({ it.optInt("seasonNumber") }, { it.optInt("episodeNumber") }))
            val size = all.maxOf { it.optDouble("size", 0.0) }
            val left = all.maxOf { it.optDouble("sizeleft", 0.0) }
            val warning = all.any { it.optString("trackedDownloadStatus").let { s -> s == "warning" || s == "error" } }
            JSONObject().put("id", r.optInt("id")).put("service", service).put("type", if (movie) "movie" else "series")
                .put("imdb", title?.optString("imdbId").orEmpty())
                .put("title", title?.optString("title")?.ifEmpty { null } ?: r.optString("title"))
                .put("sub", if (movie) title?.optInt("year")?.takeIf { it > 0 }?.toString().orEmpty() else episodesText(episodes))
                .put("season", episodes.firstOrNull()?.optInt("seasonNumber") ?: 0)
                .put("episodes", JSONArray(episodes.map { it.optInt("episodeNumber") }))
                .put("poster", picture(title?.optJSONArray("images"), "poster").orEmpty())
                .put("progress", if (size > 0) Math.round(((size - left) / size * 1000).coerceIn(0.0, 1000.0)) / 10.0 else 0.0)
                .put("size", size).put("left", left)
                .put("status", r.optString("status")).put("state", r.optString("trackedDownloadState"))
                .put("timeleft", r.optString("timeleft")).put("warning", warning)
        }
    }

    /** "S01E02 Name" for one episode, "S01E01-E10" for a run of them, "S01E01 +2" for some. */
    private fun episodesText(all: List<JSONObject>): String {
        val one = all.firstOrNull() ?: return ""
        fun number(e: JSONObject) = "S%02dE%02d".format(Locale.US, e.optInt("seasonNumber"), e.optInt("episodeNumber"))
        if (all.size == 1) return (number(one) + " " + one.optString("title")).trim()
        val last = all.last()
        val run = one.optInt("seasonNumber") == last.optInt("seasonNumber") && last.optInt("episodeNumber") - one.optInt("episodeNumber") == all.size - 1
        return if (run) number(one) + "-E%02d".format(Locale.US, last.optInt("episodeNumber")) else number(one) + " +" + (all.size - 1)
    }

    /** The releases a service found, in its own order (best first), with what they can be told apart by. Links stay on the server. */
    fun releases(found: JSONArray?): JSONArray = JSONArray(found.objects().filter { it.optString("guid").isNotEmpty() }.map { r ->
        val quality = r.optJSONObject("quality")?.optJSONObject("quality")
        val episodes = (r.optJSONArray("episodeNumbers")?.takeIf { it.length() > 0 } ?: r.optJSONArray("mappedEpisodeNumbers"))
        JSONObject().put("guid", r.optString("guid")).put("indexerId", r.optInt("indexerId")).put("site", r.optString("indexer")).put("title", r.optString("title"))
            .put("quality", quality?.optString("name").orEmpty()).put("lines", quality?.optInt("resolution") ?: 0).put("source", quality?.optString("source").orEmpty())
            .put("size", r.optLong("size")).put("hours", r.optDouble("ageHours", r.optDouble("age", 0.0) * 24).let { if (it.isFinite()) it.toLong() else 0L })
            .put("protocol", r.optString("protocol")).put("score", r.optInt("customFormatScore"))
            .put("languages", JSONArray(r.optJSONArray("languages").objects().map { it.optString("name") }.filter { it.isNotEmpty() && it != "Unknown" }))
            .put("whole", r.optBoolean("fullSeason")).put("episodes", episodes ?: JSONArray())
            .put("fits", !r.optBoolean("rejected"))
            // Radarr and Sonarr tell why as plain texts, newer ones as objects.
            .put("why", JSONArray((0 until (r.optJSONArray("rejections")?.length() ?: 0)).mapNotNull { n -> r.optJSONArray("rejections")?.let { a -> a.optJSONObject(n)?.optString("reason") ?: a.optString(n) }?.ifEmpty { null } }.take(4)))
            .apply { for (key in listOf("seeders", "leechers")) if (!r.isNull(key) && r.has(key)) put(key, r.optInt(key)) }
    })

    /** The titles somebody waits for: films without a file and series that lack episodes, the ones asked for last first. */
    fun wanted(movies: JSONArray?, series: JSONArray?): JSONArray {
        fun entry(o: JSONObject, service: String) = JSONObject().put("service", service).put("type", if (service == "radarr") "movie" else "series")
            .put("imdb", o.optString("imdbId")).put("title", o.optString("title")).put("year", o.optInt("year").takeIf { it > 0 }?.toString().orEmpty())
            .put("poster", picture(o.optJSONArray("images"), "poster").orEmpty()).put("added", o.optString("added")).put("status", o.optString("status"))
        val films = movies.objects().filter { it.optBoolean("monitored") && !it.optBoolean("hasFile") }.map {
            entry(it, "radarr").put("ready", it.optBoolean("isAvailable", true)).put("cinema", day(it, "inCinemas"))
                .put("home", listOf(day(it, "digitalRelease"), day(it, "physicalRelease")).filter { d -> d.isNotEmpty() }.minOrNull().orEmpty())
        }
        val shows = series.objects().filter { it.optBoolean("monitored") }.mapNotNull {
            val counts = it.optJSONObject("statistics")
            val have = counts?.optInt("episodeFileCount") ?: 0
            val aired = counts?.optInt("episodeCount") ?: 0
            if (have >= aired && !(aired == 0 && it.optString("status") != "ended")) return@mapNotNull null
            entry(it, "sonarr").put("have", have).put("aired", aired).put("next", it.optString("nextAiring"))
        }
        return JSONArray((films + shows).filter { it.optString("imdb").startsWith("tt") }.sortedByDescending { it.optString("added") }.take(100))
    }
}
