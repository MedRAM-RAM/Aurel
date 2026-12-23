package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * The manual import of Radarr and Sonarr, as plain data: what their `GET /manualimport` answers for a folder
 * ([parse]), the file entry their `ManualImport` command takes ([toImportFile]), and the queue items that wait
 * for an import ([waiting]). Nothing here moves or deletes a file: Radarr / Sonarr do the import themselves.
 */
object ArrManualImport {

    const val RADARR = "radarr"
    const val SONARR = "sonarr"

    class Episode(@JvmField val id: Int, @JvmField val season: Int, @JvmField val number: Int, @JvmField val title: String) {
        fun label(): String = String.format(Locale.ROOT, "S%02dE%02d", season, number)
    }

    /** What a file is matched to: a movie, or a series with its episodes. */
    class Match(
        @JvmField val id: Int,
        @JvmField val title: String,
        @JvmField val year: Int,
        @JvmField val episodes: List<Episode> = emptyList(),
    ) {
        fun label(service: String): String {
            val name = if (year > 0) "$title ($year)" else title
            if (service != SONARR) return name
            if (episodes.isEmpty()) return name
            return name + " · " + episodes.joinToString(", ") { it.label() }
        }
    }

    class Rejection(@JvmField val reason: String, @JvmField val permanent: Boolean)

    class Candidate(
        @JvmField val service: String,
        @JvmField val path: String,
        @JvmField val relativePath: String,
        @JvmField val size: Long,
        @JvmField val quality: String,
        @JvmField val downloadId: String,
        @JvmField val match: Match?,
        @JvmField val rejections: List<Rejection>,
        /** The candidate as the service sent it: quality, languages, release group... go back unchanged. */
        @JvmField val raw: JSONObject,
    ) {
        val name: String get() = relativePath.ifEmpty { File(path).name }

        /** The match is the app's own proposal ([TitleMatch.likely]): it waits for the user's yes. */
        @JvmField var guess = false

        /** Ready to import as it is: matched (with episodes for TV) and nothing rejected. */
        val ready: Boolean get() = isMatched(match) && rejections.isEmpty() && !guess

        fun isMatched(m: Match?): Boolean = m != null && m.id > 0 && (service != SONARR || m.episodes.isNotEmpty())
    }

    @JvmStatic
    fun parse(service: String, arr: JSONArray?): List<Candidate> {
        if (arr == null) return emptyList()
        val out = ArrayList<Candidate>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val path = o.optString("path", "")
            if (path.isEmpty()) continue
            out.add(Candidate(
                service = service,
                path = path,
                relativePath = o.optString("relativePath", "").ifEmpty { o.optString("name", "") },
                size = o.optLong("size", 0L),
                quality = qualityName(o.optJSONObject("quality")),
                downloadId = o.optString("downloadId", "").takeIf { it != "null" } ?: "",
                match = if (service == SONARR) seriesMatch(o) else movieMatch(o),
                rejections = rejections(o.optJSONArray("rejections")),
                raw = o,
            ))
        }
        return out.sortedWith(ORDER)
    }

    /** What can be imported as it is comes first. */
    val ORDER: Comparator<Candidate> = compareBy({ !it.ready }, { it.name.lowercase(Locale.ROOT) })

    private fun qualityName(q: JSONObject?): String {
        val inner = q?.optJSONObject("quality") ?: return ""
        return inner.optString("name", "")
    }

    private fun movieMatch(o: JSONObject): Match? {
        val m = o.optJSONObject("movie") ?: return null
        val id = m.optInt("id", 0)
        if (id <= 0) return null
        return Match(id, m.optString("title", ""), m.optInt("year", 0))
    }

    private fun seriesMatch(o: JSONObject): Match? {
        val s = o.optJSONObject("series") ?: return null
        val id = s.optInt("id", 0)
        if (id <= 0) return null
        return Match(id, s.optString("title", ""), s.optInt("year", 0), episodes(o.optJSONArray("episodes")))
    }

    @JvmStatic
    fun episodes(arr: JSONArray?): List<Episode> {
        if (arr == null) return emptyList()
        val out = ArrayList<Episode>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val id = e.optInt("id", 0)
            if (id > 0) out.add(Episode(id, e.optInt("seasonNumber", 0), e.optInt("episodeNumber", 0), e.optString("title", "")))
        }
        return out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    private fun rejections(arr: JSONArray?): List<Rejection> {
        if (arr == null) return emptyList()
        val out = ArrayList<Rejection>()
        for (i in 0 until arr.length()) {
            val r = arr.opt(i)
            when (r) {
                is JSONObject -> out.add(Rejection(r.optString("reason", "").ifEmpty { r.optString("message", "") },
                    "permanent".equals(r.optString("type", "permanent"), ignoreCase = true)))
                is String -> out.add(Rejection(r, true))
            }
        }
        return out.filter { it.reason.isNotBlank() }
    }

    /**
     * The entry of the `ManualImport` command for [c], matched to [match] (the user's choice, or the service's).
     * Null when there is nothing to import it as (no movie, or a series without episodes).
     */
    @JvmStatic
    fun toImportFile(c: Candidate, match: Match?): JSONObject? {
        if (!c.isMatched(match)) return null
        val m = match!!
        val f = JSONObject()
        f.put("path", c.path)
        if (c.service == SONARR) {
            f.put("seriesId", m.id)
            val ids = JSONArray()
            m.episodes.forEach { ids.put(it.id) }
            f.put("episodeIds", ids)
            for (k in arrayOf("quality", "languages", "releaseGroup", "releaseType", "downloadId", "indexerFlags")) copy(c.raw, f, k)
        } else {
            f.put("movieId", m.id)
            for (k in arrayOf("quality", "languages", "releaseGroup", "downloadId", "indexerFlags")) copy(c.raw, f, k)
        }
        return f
    }

    private fun copy(from: JSONObject, to: JSONObject, key: String) {
        if (from.has(key) && !from.isNull(key)) to.put(key, from.get(key))
    }

    /** A download in the queue that finished but was not imported, with the reason the service gives. */
    class Waiting(@JvmField val downloadId: String, @JvmField val title: String, @JvmField val state: String, @JvmField val messages: List<String>)

    private val WAITING_STATES = setOf("importblocked", "importpending", "failedpending", "importfailed")

    /** Queue items (`GET /queue` records) that wait for an import, keyed by download id. */
    @JvmStatic
    fun waiting(queue: JSONObject?): Map<String, Waiting> {
        val recs = queue?.optJSONArray("records") ?: return emptyMap()
        val out = LinkedHashMap<String, Waiting>()
        for (i in 0 until recs.length()) {
            val r = recs.optJSONObject(i) ?: continue
            val state = r.optString("trackedDownloadState", "")
            if (state.lowercase(Locale.ROOT) !in WAITING_STATES) continue
            val id = r.optString("downloadId", "")
            if (id.isEmpty()) continue
            val msgs = ArrayList<String>()
            val sm = r.optJSONArray("statusMessages")
            if (sm != null) for (j in 0 until sm.length()) {
                val m = sm.optJSONObject(j) ?: continue
                val list = m.optJSONArray("messages")
                if (list != null) for (k in 0 until list.length()) list.optString(k, "").takeIf { it.isNotBlank() }?.let { msgs.add(it) }
            }
            r.optString("errorMessage", "").takeIf { it.isNotBlank() }?.let { msgs.add(it) }
            out[id.uppercase(Locale.ROOT)] = Waiting(id, r.optString("title", ""), state, msgs.distinct())
        }
        return out
    }
}
