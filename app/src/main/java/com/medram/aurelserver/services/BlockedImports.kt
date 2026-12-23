package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.services.ArrManualImport.Candidate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Finished downloads that Radarr / Sonarr hold back because the release is not named exactly like the title. They know which
 * title it was sent for, but a release found by its IMDb number, or one sent straight to the download client, waits for
 * somebody to confirm it. [run] confirms what is beyond doubt, and the Import screen gets the likeliest title for the rest.
 * The service checks and imports the files itself, with the command its own page uses for an import by hand.
 *
 * [picked] is the title the user picked a download for by hand (0 = none), see [ManualGrab.picked].
 */
internal class BlockedImports(private val service: String, private val api: Rest, private val picked: (String) -> Int = { 0 }) {
    private val tv = service == ArrManualImport.SONARR

    private val library = lazy { api.list(if (tv) "/series" else "/movie").map(TitleMatch::title).filter { it.id > 0 } }

    /** Every title of the library with all the names it is known by. The first look asks the service, unless they are [loaded]. */
    val titles: List<TitleMatch.Title> by library
    val loaded: Boolean get() = library.isInitialized()

    /** The queue, with the downloads the service has no title for. */
    fun queue(): JSONObject = JSONObject(api.call("GET", "/queue?page=1&pageSize=200" +
        if (tv) "&includeSeries=true&includeUnknownSeriesItems=true" else "&includeMovie=true&includeUnknownMovieItems=true", null))

    /** What the service finds in one finished download, matched to the title it was sent for when it knows it. */
    fun files(downloadId: String): List<Candidate> = candidates("downloadId=", downloadId)

    private fun candidates(by: String, value: String): List<Candidate> =
        ArrManualImport.parse(service, JSONArray(api.list("/manualimport?" + by + URLEncoder.encode(value, "UTF-8") + "&filterExistingFiles=true")))

    /** [c] as a file of [title], the one the user chose. */
    fun asTitle(c: Candidate, title: TitleMatch.Title): Candidate = asTitles(listOf(c to title)).single()

    /** Files as files of the titles given: the service finds the episodes itself, and says what it has against the import. */
    private fun asTitles(files: List<Pair<Candidate, TitleMatch.Title>>): List<Candidate> {
        if (files.isEmpty()) return emptyList()
        val ask = files.map { (c, title) ->
            val o = JSONObject().put("path", c.path).put(if (tv) "seriesId" else "movieId", title.id)
                .put("quality", c.raw.optJSONObject("quality") ?: JSONObject().put("quality", unknown()).put("revision", JSONObject().put("version", 1)))
                .put("languages", c.raw.optJSONArray("languages") ?: JSONArray().put(unknown()))
            for (key in arrayOf("downloadId", "releaseGroup", "releaseType", "indexerFlags")) if (!c.raw.isNull(key)) o.put(key, c.raw.get(key))
            o
        }
        val answers = JSONArray(api.call("POST", "/manualimport", JSONArray(ask).toString())).rows()
        return files.zip(answers) { (c, title), answer ->
            val raw = JSONObject(c.raw.toString())
            for (key in arrayOf("episodes", "rejections", "quality", "languages", "releaseGroup", "releaseType", "indexerFlags"))
                if (!answer.isNull(key)) raw.put(key, answer.get(key))
            raw.put(if (tv) "series" else "movie", JSONObject().put("id", title.id).put("title", title.title).put("year", title.year))
            ArrManualImport.parse(service, JSONArray().put(raw)).single()
        }
    }

    class Scan(val files: List<Candidate>, val waiting: Map<String, ArrManualImport.Waiting>)

    /**
     * What waits for an import in [folder] (with [all], also what the queue holds elsewhere). A held download is asked for by
     * its id: the service then answers with the title it was sent for, and knows the download as done after the import. A
     * file of no title gets the one it is named after, or the likeliest one as a proposal.
     */
    fun scan(folder: String, all: Boolean): Scan {
        val waiting = ArrManualImport.waiting(attempt { queue() })
        val found = LinkedHashMap<String, Candidate>()
        candidates("folder=", folder).associateByTo(found) { it.path }
        for (w in waiting.values) for (c in attempt { files(w.downloadId) }.orEmpty()) if (all || c.path in found) found[c.path] = c
        val open = found.values.filter { it.match == null }
        if (open.isNotEmpty()) attempt {
            val sure = HashSet<String>()
            val named = open.mapNotNull { c ->
                val exact = names(c).firstNotNullOfOrNull { TitleMatch.exact(it, titles) }?.also { sure.add(c.path) }
                (exact ?: names(c).firstNotNullOfOrNull { TitleMatch.likely(it, titles) })?.let { c to it }
            }
            for (c in asTitles(named)) found[c.path] = c.also { it.guess = it.path !in sure }
        }
        return Scan(found.values.sortedWith(ArrManualImport.ORDER), waiting)
    }

    /** The titles of the library [c] may be, the likeliest first; those with nothing in common are left out. */
    fun likeliest(c: Candidate): List<TitleMatch.Title> = titles.map { t -> t to names(c).maxOf { TitleMatch.likeness(it, t) } }
        .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }

    /** What a file is named: its folder has the whole release name when the file itself does not. */
    private fun names(c: Candidate): List<String> = File(c.path).let { listOfNotNull(it.parentFile?.name, it.name) }

    private fun <T> attempt(block: () -> T): T? = try { block() } catch (t: Exception) { Log.w(TAG, "$service: ${t.message}"); null }

    /** Imports the finished downloads whose title is certain, of those [due] lets through. Returns their names. */
    fun run(due: (String) -> Boolean = { true }): List<String> {
        val blocked = queue().optJSONArray("records").rows()
            .filter { it.optString("trackedDownloadState").equals("importBlocked", true) && it.optString("downloadId").isNotEmpty() }
            .distinctBy { it.optString("downloadId") }
        val done = ArrayList<String>()
        for (record in blocked) {
            val id = record.optString("downloadId")
            if (!due(id)) continue
            attempt {
                val files = certain(id, record).mapNotNull { ArrManualImport.toImportFile(it, it.match) }
                if (files.isNotEmpty()) {
                    api.call("POST", "/command", JSONObject().put("name", "ManualImport").put("importMode", "auto").put("files", JSONArray(files)).toString())
                    done.add(record.optString("title"))
                }
            }
        }
        return done
    }

    /** The files of a held download that may be imported without asking; none when the title or a film's file is in doubt. */
    private fun certain(id: String, record: JSONObject): List<Candidate> {
        val known = record.optInt(if (tv) "seriesId" else "movieId")
        val name = record.optString("title")
        val hand = picked(id)
        val title = when {
            hand > 0 -> titles.firstOrNull { it.id == hand }
            known > 0 -> titles.firstOrNull { it.id == known }?.takeIf { TitleMatch.akin(name, it) || !tv && fromYts(record) && TitleMatch.sameTime(name, it) }
            else -> TitleMatch.exact(name, titles)
        } ?: return emptyList()
        val videos = files(id).filterNot { c -> c.rejections.any { it.reason.equals("Sample", true) } }
            .map { if (it.match?.id == title.id) it else asTitle(it, title) }
        // One film is one file. Of a season, what the service accepts is imported, as it does by itself.
        return if (tv) videos.filter { it.ready } else videos.singleOrNull()?.takeIf { it.ready }.let(::listOfNotNull)
    }

    /** YTS files every release under the film's IMDb number: the number is right when the name is another one. */
    private fun fromYts(record: JSONObject) = record.optString("indexer").lowercase(Locale.ROOT).let { "yts" in it || "yify" in it }

    companion object {
        private const val TAG = "BlockedImports"
        private const val AGAIN_MS = 60 * 60_000L

        private fun unknown() = JSONObject().put("id", 0).put("name", "Unknown")

        /** When a download was last looked at. One that is still held an hour later is looked at again. */
        private val seen = ConcurrentHashMap<String, Long>()

        fun of(ctx: Context, service: String) = BlockedImports(service,
            if (service == ArrManualImport.SONARR) SonarrApi.get(ctx) else RadarrApi.get(ctx)) { ManualGrab.picked(ctx, service, it) }

        /** One pass over the queue of [service]. Blocking; the service must run. */
        fun pass(ctx: Context, service: String) {
            val now = System.currentTimeMillis()
            val names = of(ctx, service).run { id ->
                val key = "$service:$id"
                (now - (seen[key] ?: 0L) >= AGAIN_MS).also { if (it) seen[key] = now }
            }
            for (name in names) Log.i(TAG, "$service imports $name")
        }
    }
}
