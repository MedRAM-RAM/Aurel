package com.jellyarr.app.services

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Deciding what a downloaded file is: comparing a name read with [MediaNameParser] with TMDb / TVDB search results,
 * and turning a match into the "guess" the importer works from. No Android, no network: tested on the JVM.
 */
object ImportMatching {

    /** Same title (ignoring case, accents, punctuation and a leading "the") and, when both are known, the same year (±1). */
    @JvmStatic
    fun bestMatch(results: JSONArray?, p: MediaNameParser.Parsed, sonarr: Boolean): JSONObject? {
        val want = MediaNameParser.normalize(p.title)
        if (want.isEmpty() || results == null) return null
        var exactNoYear: JSONObject? = null
        var exactCount = 0
        for (i in 0 until minOf(results.length(), 20)) {
            val r = results.optJSONObject(i) ?: continue
            if (!titleMatches(r, want)) continue
            val ry = r.optInt("year", 0)
            if (p.year > 0 && ry > 0) {
                if (kotlin.math.abs(ry - p.year) <= 1) return r
                continue
            }
            exactCount++
            if (exactNoYear == null) exactNoYear = r
        }
        // without a year, only when the title is unambiguous
        return if (exactCount == 1) exactNoYear else null
    }

    private fun titleMatches(r: JSONObject, want: String): Boolean {
        if (want == MediaNameParser.normalize(r.optString("title"))) return true
        if (want == MediaNameParser.normalize(r.optString("originalTitle"))) return true
        if (want == MediaNameParser.normalize(r.optString("sortTitle"))) return true
        val alt = r.optJSONArray("alternateTitles") ?: return false
        return (0 until alt.length()).any { want == MediaNameParser.normalize(alt.optJSONObject(it)?.optString("title")) }
    }

    fun episodeLabel(title: String, season: Int, ep: Int, endEp: Int): String =
        title + String.format(Locale.ROOT, " S%02dE%02d", maxOf(season, 0), maxOf(ep, 0)) +
            if (endEp > ep) String.format(Locale.ROOT, "-E%02d", endEp) else ""

    fun guessFromLookup(lookup: JSONObject, sonarr: Boolean, season: Int, ep: Int, endEp: Int): JSONObject {
        val g = JSONObject().put("lookup", stripLookup(lookup))
        val id = lookup.optInt("id", 0)
        if (id > 0) g.put("id", id)
        val title = lookup.optString("title")
        val year = lookup.optInt("year", 0)
        if (sonarr) {
            g.put("season", season).put("episode", ep).put("endEpisode", endEp)
            g.put("label", episodeLabel(title, season, ep, endEp))
        } else {
            g.put("label", if (year > 0) "$title ($year)" else title)
        }
        return g
    }

    fun guessFromLibraryMovie(movie: JSONObject): JSONObject {
        val y = movie.optInt("year", 0)
        return JSONObject().put("id", movie.optInt("id"))
            .put("label", movie.optString("title") + if (y > 0) " ($y)" else "")
    }

    fun guessFromMatchedEpisodes(series: JSONObject, eps: JSONArray): JSONObject {
        val ids = JSONArray()
        var s = -1
        var first = -1
        var last = -1
        for (i in 0 until eps.length()) {
            val e = eps.optJSONObject(i) ?: continue
            ids.put(e.optInt("id"))
            s = e.optInt("seasonNumber", s)
            val n = e.optInt("episodeNumber", -1)
            if (first < 0 || n < first) first = n
            if (n > last) last = n
        }
        val end = if (last > first) last else -1
        return JSONObject().put("id", series.optInt("id")).put("episodeIds", ids)
            .put("season", s).put("episode", first).put("endEpisode", end)
            .put("label", episodeLabel(series.optString("title"), s, first, end))
    }

    /** Keeps the lookup small enough to store (images and long texts dropped; add works without them). */
    private fun stripLookup(lookup: JSONObject): JSONObject = JSONObject(lookup.toString()).apply {
        remove("overview")
        remove("alternateTitles")
        remove("ratings")
        remove("credits")
    }

    /** The movie, or every matched episode, already has a file in the library. */
    fun alreadyHasFile(sonarr: Boolean, matched: JSONObject, eps: JSONArray?): Boolean {
        if (!sonarr) return matched.optBoolean("hasFile", false) || matched.optJSONObject("movieFile") != null
        if (eps == null || eps.length() == 0) return false
        return (0 until eps.length()).all { i ->
            val e = eps.optJSONObject(i)
            e != null && (e.optBoolean("hasFile", false) || e.optInt("episodeFileId", 0) > 0)
        }
    }

    /** Radarr / Sonarr's permanent reasons for not importing a candidate, joined. */
    fun rejections(cand: JSONObject): String {
        val rej = cand.optJSONArray("rejections") ?: return ""
        return (0 until rej.length()).mapNotNull { rej.optJSONObject(it) }
            .filter { "permanent".equals(it.optString("type", "permanent"), ignoreCase = true) }
            .joinToString("; ") { it.optString("reason") }
    }

    private val SAMPLE = Regex("(?:.*[^a-z])?sample(?:[^a-z].*)?")

    @JvmStatic
    fun isSampleName(name: String): Boolean = SAMPLE.matches(name.lowercase(Locale.ROOT))

    fun isSample(cand: JSONObject): Boolean {
        val rej = cand.optJSONArray("rejections")
        if (rej != null && (0 until rej.length()).any {
                rej.optJSONObject(it)?.optString("reason")?.lowercase(Locale.ROOT)?.contains("sample") == true
            }
        ) return true
        return isSampleName(File(cand.optString("path")).name)
    }

    /**
     * Sonarr's season folder name from its naming settings ("Season {season}" -> "Season 1",
     * "Season {season:00}" -> "Season 01"); its specials folder for season 0. Null when the format holds anything
     * else (series title...), so the caller falls back to "Season 01".
     */
    @JvmStatic
    fun sonarrSeasonFolder(format: String?, specialsFormat: String?, season: Int): String? {
        val f = (if (season == 0) specialsFormat?.takeIf { it.isNotBlank() } ?: "Specials" else format)?.trim()
        if (f.isNullOrEmpty()) return null
        val out = Regex("\\{season(?::(0+))?\\}", RegexOption.IGNORE_CASE).replace(f) { m ->
            val pad = m.groupValues[1].length
            if (pad > 0) season.toString().padStart(pad, '0') else season.toString()
        }
        if (out.contains('{') || out.contains('}')) return null
        return OrganizePlanner.fileSafe(out)
    }
}
