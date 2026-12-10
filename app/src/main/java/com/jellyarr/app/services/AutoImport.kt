package com.jellyarr.app.services

import com.jellyarr.app.notifications.NotificationCenter
import android.content.Context
import android.util.Log
import com.jellyarr.app.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

/**
 * Makes sure finished downloads end up in the library.
 *
 * A pass (every 10 minutes while Radarr / Sonarr run, or CHECK in the Media tab):
 *  1. Radarr and Sonarr are asked to process their finished downloads (RefreshMonitoredDownloads).
 *  2. Their download folders are scanned with their own Manual Import. A file is looked at only when it is not part
 *     of an unfinished torrent and Radarr / Sonarr have not imported it already (their import history).
 *  3. A file they match is imported ("copy": the download stays for seeding and is deleted later by the downloads
 *     cleanup). A file they do not match is identified from its name ([MediaNameParser]): when the movie / series has
 *     the same title (and year) and is not in the library yet, it is added (no search) and imported ([ArrImporter]).
 *  4. Anything else (already in the library, refused, not identified, or the copy failed) waits in the Media tab.
 *
 * Passes never overlap. The user's own actions (confirm, choose, ignore) do not wait for a pass: they only lock the
 * file they act on.
 */
object AutoImport {

    private const val TAG = "AutoImport"

    /** A file written to in the last minute (being copied in by hand) is left for the next pass. */
    private const val QUIET_MS = 60_000L
    private const val MIN_VIDEO_BYTES = 20L * 1024 * 1024

    private val passLock = Any()

    /** Files an import is running for right now (a pass, a confirm or the organizer). */
    private val busyFiles: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Told when the pending list changes (the Media tab refreshes its notice). Called on a background thread. */
    fun interface Listener {
        fun onPendingChanged()
    }

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var status: String = ""

    /** What a running pass is doing ("Copying Dune (2021)..."), empty when idle. */
    @JvmStatic
    fun status(): String = status

    internal fun setStatus(s: String?) {
        status = s ?: ""
        notifyChanged()
    }

    @JvmStatic
    fun setListener(l: Listener?) {
        listener = l
    }

    private fun notifyChanged() {
        try {
            listener?.onPendingChanged()
        } catch (_: Throwable) {
            // UI gone
        }
    }

    // ---------------------------------------------------------------- settings

    @JvmStatic
    fun isEnabled(c: Context): Boolean = false // off since 4.59.0: Radarr / Sonarr import on their own

    @JvmStatic
    fun setEnabled(c: Context, on: Boolean) {
        ImportStore.prefs(c).edit().putBoolean(ImportStore.K_ENABLED, on).apply()
    }

    @JvmStatic
    fun lastRun(c: Context): Long = ImportStore.prefs(c).getLong(ImportStore.K_LAST_RUN, 0L)

    @JvmStatic
    fun lastSummary(c: Context): String = ImportStore.prefs(c).getString(ImportStore.K_LAST_SUMMARY, "") ?: ""

    // ---------------------------------------------------------------- pending list

    /** A file waiting for the user: what it is thought to be, and why it was not moved by itself. */
    class Pending internal constructor(o: JSONObject) {
        @JvmField val path: String = o.optString("path")
        /** radarr | sonarr */
        @JvmField val service: String = o.optString("service")
        @JvmField val name: String = o.optString("name")
        @JvmField val size: Long = o.optLong("size")
        /** existing: already in the library; rejected: Radarr/Sonarr refused it; unknown: not identified. */
        @JvmField val kind: String = o.optString("kind")
        @JvmField val reason: String = o.optString("reason")
        /** What it is thought to be ("Dune Part Two (2024)", "Breaking Bad S02E05"), or empty. */
        @JvmField val guessLabel: String = o.optJSONObject("guess")?.optString("label").orEmpty()
        private val guessed = o.optJSONObject("guess") != null

        fun hasGuess(): Boolean = guessed
    }

    @JvmStatic
    fun pending(c: Context): List<Pending> = ImportStore.pendingList(c).map(::Pending)

    @JvmStatic
    fun pendingCount(c: Context): Int = ImportStore.pendingList(c).size

    private fun editPending(c: Context, edit: (MutableMap<String, JSONObject>) -> Unit) {
        if (ImportStore.editPending(c, edit)) notifyChanged()
    }

    /** Never offered again (until the file changes size). */
    @JvmStatic
    fun ignore(c: Context, path: String) {
        var size = -1L
        editPending(c) { m -> m.remove(path)?.let { size = it.optLong("size") } }
        if (size >= 0) ImportStore.ignore(c, path, size)
    }

    /**
     * Moves a waiting file into what it was identified as (adding the movie / series first when needed).
     * Returns null on success, otherwise a message for the user.
     */
    @JvmStatic
    fun confirm(c: Context, path: String): String? {
        val o = ImportStore.pending(c, path) ?: return "This file is no longer waiting."
        val g = o.optJSONObject("guess") ?: return "Not identified yet: choose what it is first."
        return withFile(path) {
            val err = ArrImporter.importWithGuess(c.applicationContext, o, g, true, "copy")
            if (err == null) editPending(c) { it.remove(path) }
            err
        }
    }

    /**
     * The user picked what the file is from a search result ([search]). Season / episode are used for Sonarr
     * (-1 keeps what was read from the name). Returns null on success, otherwise a message for the user.
     */
    @JvmStatic
    fun assign(c: Context, path: String, lookup: JSONObject, season: Int, episode: Int): String? {
        val o = ImportStore.pending(c, path) ?: return "This file is no longer waiting."
        val sonarr = o.optString("service") == "sonarr"
        val old = o.optJSONObject("guess")
        val s = if (season >= 0) season else old?.optInt("season", -1) ?: -1
        val e = if (episode >= 0) episode else old?.optInt("episode", -1) ?: -1
        val endE = if (episode >= 0) -1 else old?.optInt("endEpisode", -1) ?: -1
        if (sonarr && (s < 0 || e < 0)) return "Enter the season and episode numbers."
        val g = ImportMatching.guessFromLookup(lookup, sonarr, s, e, endE)
        o.put("guess", g)
        return withFile(path) {
            val err = ArrImporter.importWithGuess(c.applicationContext, o, g, true, "copy")
            editPending(c) { m -> if (err == null) m.remove(path) else if (m.containsKey(path)) m[path] = o }
            err
        }
    }

    /** Runs [block] for one file unless an import of that file is already running. */
    private fun withFile(path: String, block: () -> String?): String? {
        if (!busyFiles.add(path)) return "This file is being imported right now."
        return try {
            block()
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        } finally {
            busyFiles.remove(path)
        }
    }

    /** TMDb (Radarr) or TVDB (Sonarr) search, for the "Choose" dialog. */
    @JvmStatic
    @Throws(Exception::class)
    fun search(c: Context, service: String, term: String): JSONArray =
        if (service == "sonarr") SonarrApi.get(c).lookup(term) else RadarrApi.get(c).lookup(term)

    /** Kept for the tests and older callers: see [ImportMatching.bestMatch]. */
    @JvmStatic
    fun bestMatch(results: JSONArray?, p: MediaNameParser.Parsed, sonarr: Boolean): JSONObject? =
        ImportMatching.bestMatch(results, p, sonarr)

    // ---------------------------------------------------------------- the pass

    private class Summary {
        var imported = 0
        var added = 0
        var waiting = 0
        fun any() = imported + added + waiting > 0
        fun text(pendingTotal: Int) = "Imported $imported, added $added, waiting $pendingTotal"
    }

    /** One pass over Radarr and Sonarr. Safe to call from any background thread; passes never overlap. */
    @JvmStatic
    fun run(ctx: Context) {
        val c = ctx.applicationContext
        synchronized(passLock) {
            val sum = Summary()
            val stillThere = HashSet<String>()
            val sm = MediaStorageManager.getInstance(c)
            val radarrUp = RadarrApi.isPortOpen()
            val sonarrUp = isPortOpen(8989)
            try {
                setStatus("Checking downloads…")
                val busy = unfinishedTorrentPaths(c)
                if (radarrUp) runCatching { RadarrApi.get(c).simpleCommand("RefreshMonitoredDownloads") }
                if (sonarrUp) runCatching { SonarrApi.get(c).simpleCommand("RefreshMonitoredDownloads") }
                val imported = importedPaths(c)
                if (radarrUp) {
                    val importing = importingDownloads(c, false)
                    for (dir in listOf(sm.radarrDownloadsDir, File(sm.downloadsDir, "torrents/radarr"))) {
                        scanFolder(c, "radarr", dir, null, busy, imported, importing, stillThere, sum)
                    }
                    for (dir in looseRoots(sm)) {
                        scanFolder(c, "radarr", dir, { !inCategoryFolder(sm, it) && !looksLikeEpisode(it, dir) },
                            busy, imported, importing, stillThere, sum)
                    }
                }
                if (sonarrUp) {
                    val importing = importingDownloads(c, true)
                    for (dir in listOf(sm.sonarrDownloadsDir, File(sm.downloadsDir, "torrents/sonarr"))) {
                        scanFolder(c, "sonarr", dir, null, busy, imported, importing, stillThere, sum)
                    }
                    for (dir in looseRoots(sm)) {
                        scanFolder(c, "sonarr", dir, { !inCategoryFolder(sm, it) && looksLikeEpisode(it, dir) },
                            busy, imported, importing, stillThere, sum)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "pass failed: $t")
            }
            // drop waiting entries whose file is gone (imported by Radarr/Sonarr themselves, or deleted)
            editPending(c) { m ->
                val it = m.entries.iterator()
                while (it.hasNext()) {
                    val en = it.next()
                    val svc = en.value.optString("service")
                    val scanned = (svc == "radarr" && radarrUp) || (svc == "sonarr" && sonarrUp)
                    if (!File(en.key).exists() || (scanned && en.key !in stillThere && en.key !in busyFiles)) it.remove()
                }
            }
            val total = pendingCount(c)
            ImportStore.prefs(c).edit()
                .putLong(ImportStore.K_LAST_RUN, System.currentTimeMillis())
                .putString(ImportStore.K_LAST_SUMMARY, sum.text(total))
                .apply()
            if (sum.any()) Log.i(TAG, sum.text(total))
            if (sum.imported + sum.added > 0) NotificationCenter.post(c, NotificationCenter.IMPORT, "Files imported", "${sum.imported + sum.added}")
            setStatus("")
        }
    }

    /**
     * Files already in the library: Radarr / Sonarr's import history (the source path of each import) plus the files
     * this app imported or found already imported. Path -> time of the import (ms). Used here and by the cleanup.
     */
    @JvmStatic
    fun importedPaths(ctx: Context): Map<String, Long> {
        val c = ctx.applicationContext
        val out = HashMap(ImportStore.ownImported(c))
        for (sonarr in listOf(false, true)) {
            try {
                if (if (sonarr) !isPortOpen(8989) else !RadarrApi.isPortOpen()) continue
                val h = if (sonarr) SonarrApi.get(c).recentImports(250) else RadarrApi.get(c).recentImports(250)
                for (i in 0 until h.length()) {
                    val r = h.optJSONObject(i) ?: continue
                    val dropped = r.optJSONObject("data")?.optString("droppedPath", "").orEmpty()
                    if (dropped.isEmpty()) continue
                    val whenMs = parseIso(r.optString("date"))
                    val prev = out[dropped]
                    if (prev == null || whenMs > prev) out[dropped] = whenMs
                }
            } catch (t: Throwable) {
                Log.d(TAG, "history: " + t.message)
            }
        }
        return out
    }

    private fun parseIso(s: String): Long = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT)
        f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(if (s.length > 19) s.substring(0, 19) else s)!!.time
    } catch (_: Throwable) {
        System.currentTimeMillis()
    }

    /** downloadIds that Radarr / Sonarr are importing right now (left alone this pass). */
    private fun importingDownloads(c: Context, sonarr: Boolean): Set<String> {
        val out = HashSet<String>()
        try {
            val q = if (sonarr) SonarrApi.get(c).queue(1, 200) else RadarrApi.get(c).queue(1, 200)
            val recs = q.optJSONArray("records") ?: return out
            for (i in 0 until recs.length()) {
                val r = recs.optJSONObject(i) ?: continue
                if ("importing".equals(r.optString("trackedDownloadState"), ignoreCase = true)) {
                    out.add(r.optString("downloadId").uppercase(Locale.ROOT))
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "queue: " + t.message)
        }
        return out
    }

    /** Folders where Transmission puts torrents without a Radarr / Sonarr category (and the old default, Downloads). */
    private fun looseRoots(sm: MediaStorageManager): List<File> =
        listOf(sm.transmissionDownloadsDir, sm.torrents, sm.downloadsDir).distinctBy { it.absolutePath }

    /** Inside a category folder (those are scanned on their own). */
    private fun inCategoryFolder(sm: MediaStorageManager, path: String): Boolean {
        val dl = sm.downloadsDir
        return listOf(sm.radarrDownloadsDir, sm.sonarrDownloadsDir, File(dl, "torrents/radarr"), File(dl, "torrents/sonarr"))
            .any { path.startsWith(it.absolutePath + "/") }
    }

    private fun looksLikeEpisode(path: String, root: File): Boolean {
        val f = File(path)
        val parent = f.parentFile
        return MediaNameParser.parse(f.name, if (parent != null && parent != root) parent.name else null).episode
    }

    /**
     * Radarr / Sonarr know this file's movie / episodes, yet they have no file: an import that was recorded but
     * did not leave a file in the library (an empty movie folder). It is tried again.
     */
    private fun knownButEmpty(cand: JSONObject, sonarr: Boolean): Boolean {
        val matched = cand.optJSONObject(if (sonarr) "series" else "movie") ?: return false
        val eps = cand.optJSONArray("episodes")
        if (matched.optInt("id") <= 0) return false
        if (sonarr && (eps == null || eps.length() == 0)) return false
        return !ImportMatching.alreadyHasFile(sonarr, matched, eps)
    }

    private fun scanFolder(
        c: Context, svc: String, dir: File?, accept: ((String) -> Boolean)?, busy: List<String>, imported: Map<String, Long>,
        importing: Set<String>, stillThere: MutableSet<String>, sum: Summary,
    ) {
        if (dir == null || !dir.isDirectory || dir.list().isNullOrEmpty()) return
        val sonarr = svc == "sonarr"
        val cands = try {
            if (sonarr) SonarrApi.get(c).manualImportCandidates(dir.absolutePath)
            else RadarrApi.get(c).manualImportCandidates(dir.absolutePath)
        } catch (t: Throwable) {
            Log.w(TAG, "$svc scan $dir: " + t.message)
            return
        }
        val now = System.currentTimeMillis()
        for (i in 0 until cands.length()) {
            val cand = cands.optJSONObject(i) ?: continue
            val path = cand.optString("path", "")
            if (path.isEmpty()) continue
            val f = File(path)
            val size = if (f.length() > 0) f.length() else cand.optLong("size", 0)
            if (accept != null && !accept(path)) continue
            if (path.lowercase(Locale.ROOT).endsWith(".part") || isUnder(path, busy)) continue
            if (size < MIN_VIDEO_BYTES || ImportMatching.isSample(cand)) continue
            if (imported.containsKey(path) && !knownButEmpty(cand, sonarr)) continue // already in the library; the download is kept for seeding
            val dl = cand.optString("downloadId", "").uppercase(Locale.ROOT)
            if (dl.isNotEmpty() && dl in importing) continue // Radarr / Sonarr are on it right now
            stillThere.add(path)
            if (f.lastModified() > 0 && now - f.lastModified() < QUIET_MS) continue
            if (ImportStore.isIgnored(c, path, size)) continue
            if (ImportStore.pending(c, path)?.optLong("size") == size) continue // waiting for the user
            if (!busyFiles.add(path)) continue // the user is importing it right now
            try {
                setStatus((if (sonarr) "Sonarr: " else "Radarr: ") + f.name)
                val waiting = handle(c, svc, dir, cand, path, size, sum, "copy")
                editPending(c) { m -> if (waiting == null) m.remove(path) else m[path] = waiting }
            } catch (t: Throwable) {
                Log.w(TAG, "$svc ${f.name}: " + t.message)
            } finally {
                busyFiles.remove(path)
            }
        }
    }

    /** Handles one candidate. Returns null when it needs nothing more, else the entry to keep waiting. */
    private fun handle(
        c: Context, svc: String, scanRoot: File, cand: JSONObject, path: String, size: Long,
        sum: Summary, mode: String,
    ): JSONObject? {
        val sonarr = svc == "sonarr"
        val f = File(path)
        val entry = JSONObject().put("path", path).put("service", svc).put("name", f.name).put("size", size)
        for (k in listOf("quality", "languages", "releaseGroup", "downloadId")) {
            if (cand.has(k) && !cand.isNull(k)) entry.put(k, cand.get(k))
        }
        fun waitFor(guess: JSONObject?, kind: String, reason: String): JSONObject {
            if (guess != null) entry.put("guess", guess)
            entry.put("kind", kind).put("reason", reason).put("since", System.currentTimeMillis())
            sum.waiting++
            return entry
        }

        val matched = cand.optJSONObject(if (sonarr) "series" else "movie")
        val eps = cand.optJSONArray("episodes")
        val matchedFully = matched != null && matched.optInt("id") > 0 && (!sonarr || (eps != null && eps.length() > 0))
        if (matchedFully) {
            var rej = ImportMatching.rejections(cand)
            if (rej.isNotEmpty() && ImportMatching.alreadyHasFile(sonarr, matched!!, eps)) {
                // the copy a seeding torrent keeps after Radarr / Sonarr imported it ("not an upgrade"): remembered as
                // imported, so the downloads cleanup can delete it once its time comes even when the import is too old
                // to be in their history any more
                ImportStore.recordImported(c, path)
                return null
            }
            val g = if (sonarr) ImportMatching.guessFromMatchedEpisodes(matched!!, eps!!) else ImportMatching.guessFromLibraryMovie(matched!!)
            if (rej.isEmpty() || ImportStore.isAddedByUs(c, svc, matched.optInt("id"))) {
                // Radarr / Sonarr know it but left it there: force the import
                val err = ArrImporter.importWithGuess(c, entry, g, false, mode)
                if (err == null) {
                    sum.imported++
                    return null
                }
                rej = err
            }
            return waitFor(g, "rejected", rej)
        }

        // Not matched by Radarr / Sonarr: read the name
        val parent = f.parentFile
        val parentName = if (parent != null && parent != scanRoot) parent.name else null
        val p = MediaNameParser.parse(f.name, parentName)
        if (sonarr && matched != null && matched.optInt("id") > 0) {
            // the series is known, the episode is not: confirm with the numbers read from the name
            val g = if (p.episode && p.episodeNum > 0) ImportMatching.guessFromLookup(matched, true, p.season, p.episodeNum, p.endEpisode) else null
            return waitFor(
                g, if (g == null) "unknown" else "existing",
                if (g == null) "The episode number could not be read from the name." else "Sonarr found the series but not the episode.",
            )
        }
        if (!p.hasTitle()) return waitFor(null, "unknown", "The name could not be read.")
        if (sonarr != p.episode) {
            return waitFor(null, "unknown", if (p.episode) "The name looks like an episode, not a movie." else "The name looks like a movie, not an episode.")
        }
        if (sonarr && p.episodeNum <= 0) return waitFor(null, "unknown", "The episode number could not be read from the name.")

        var results = search(c, svc, p.title + if (p.year > 0) " ${p.year}" else "")
        if (results.length() == 0 && p.year > 0) results = search(c, svc, p.title)
        val best = ImportMatching.bestMatch(results, p, sonarr)
        if (best == null) {
            val loose = results.optJSONObject(0)
            val g = loose?.let { ImportMatching.guessFromLookup(it, sonarr, p.season, p.episodeNum, p.endEpisode) }
            return waitFor(g, "unknown", "Not sure what this is.")
        }
        val g = ImportMatching.guessFromLookup(best, sonarr, p.season, p.episodeNum, p.endEpisode)
        val libId = ArrImporter.libraryId(c, sonarr, best)
        if (libId > 0 && !ImportStore.isAddedByUs(c, svc, libId)) {
            g.put("id", libId)
            return waitFor(g, "existing", "Already in your library: confirm to move it there.")
        }
        if (libId > 0) g.put("id", libId)
        val wasNew = libId <= 0
        return when (val err = ArrImporter.importWithGuess(c, entry, g, false, mode)) {
            null -> {
                if (wasNew) sum.added++
                sum.imported++
                null
            }
            ArrImporter.RETRY -> null // a series that was just added: its episodes are not loaded yet, the next pass imports it
            else -> waitFor(g, "rejected", err)
        }
    }

    // ---------------------------------------------------------------- organizer

    /** Folders of torrents that are not finished yet (for the organizer's list). */
    @JvmStatic
    fun unfinishedPaths(ctx: Context): List<String> = unfinishedTorrentPaths(ctx.applicationContext)

    /**
     * The organizer's "Radarr / Sonarr" engine for one file: the same identification, adding and checked import as
     * the automatic pass. Always a copy: Radarr / Sonarr never move a download (it stays for seeding).
     * Returns null when the file is in the library, otherwise why not (Radarr / Sonarr's own words).
     */
    @JvmStatic
    fun organizeOne(ctx: Context, file: File, episode: Boolean): String? {
        val c = ctx.applicationContext
        val svc = if (episode) "sonarr" else "radarr"
        val name = if (episode) "Sonarr" else "Radarr"
        if (if (episode) !isPortOpen(8989) else !RadarrApi.isPortOpen()) return "$name is not running."
        val dir = file.parentFile ?: return "Cannot read the folder."
        return withFile(file.absolutePath) {
            val cands = if (episode) SonarrApi.get(c).manualImportCandidates(dir.absolutePath)
            else RadarrApi.get(c).manualImportCandidates(dir.absolutePath)
            val cand = (0 until cands.length()).mapNotNull { cands.optJSONObject(it) }
                .lastOrNull { it.optString("path") == file.absolutePath }
                ?: return@withFile "$name did not list this file."
            val sm = MediaStorageManager.getInstance(c)
            val root = listOf(sm.radarrDownloadsDir, sm.sonarrDownloadsDir, sm.transmissionDownloadsDir, sm.downloadsDir)
                .firstOrNull { file.absolutePath.startsWith(it.absolutePath + "/") } ?: dir
            val waiting = handle(c, svc, root, cand, file.absolutePath, file.length(), Summary(), "copy")
                ?: return@withFile null
            waiting.optString("reason", "").ifEmpty { "Not imported." }
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Folders / files of torrents that are not finished yet. */
    private fun unfinishedTorrentPaths(c: Context): List<String> {
        val out = ArrayList<String>()
        if (isPortOpen(Aria2Rpc.PORT)) runCatching { out.addAll(Aria2Rpc.unfinishedPaths()) }
        try {
            if (!isPortOpen(9091)) return out
            val ts = TransmissionApi.get(c).torrentGet(arrayOf("name", "downloadDir", "percentDone", "leftUntilDone"), null)
            for (i in 0 until ts.length()) {
                val t = ts.optJSONObject(i) ?: continue
                if (t.optLong("leftUntilDone", 0) > 0 || t.optDouble("percentDone", 1.0) < 1.0) {
                    out.add(File(t.optString("downloadDir"), t.optString("name")).absolutePath)
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "torrent list: " + t.message)
        }
        return out
    }

    private fun isUnder(path: String, prefixes: List<String>): Boolean =
        prefixes.any { path == it || path.startsWith("$it/") || path.startsWith("$it.") }

    private fun isPortOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }
        true
    } catch (_: Throwable) {
        false
    }
}
