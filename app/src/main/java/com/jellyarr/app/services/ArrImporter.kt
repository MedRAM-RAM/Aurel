package com.jellyarr.app.services

import android.content.Context
import android.util.Log
import com.jellyarr.app.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Imports one file into Radarr / Sonarr and checks that it arrived:
 *  1. adds the movie / series when it is not in the library (no search, nothing else monitored);
 *  2. has Radarr / Sonarr import it (ManualImport, "copy" so a torrent keeps seeding, or "move" from the organizer);
 *  3. waits for the command and looks whether the movie / episodes now have a file;
 *  4. when they do not, copies the file (and its subtitles) into the movie / season folder itself, in the folder
 *     Sonarr's own naming settings use, and has it rescanned.
 */
internal object ArrImporter {

    private const val TAG = "AutoImport"
    const val RETRY = "retry-later"

    /** Longest wait for Radarr / Sonarr to finish copying one file. */
    private const val COMMAND_TIMEOUT_MS = 20 * 60_000L

    /**
     * Imports the file described by [entry] into the guess [g]. Returns null when the file is in the library,
     * [RETRY] when a just-added series is not ready yet, otherwise a message for the user.
     */
    fun importWithGuess(c: Context, entry: JSONObject, g: JSONObject, userConfirmed: Boolean, mode: String): String? {
        val svc = entry.optString("service")
        val sonarr = svc == "sonarr"
        var id = g.optInt("id", 0)
        val lookup = g.optJSONObject("lookup")
        if (id <= 0 && lookup != null) id = libraryId(c, sonarr, lookup)
        if (id <= 0) {
            if (lookup == null) return "Nothing to add."
            id = if (sonarr) addSeries(c, lookup) else addMovie(c, lookup)
            if (id <= 0) return "Could not add it to " + if (sonarr) "Sonarr." else "Radarr."
            ImportStore.markAddedByUs(c, svc, id)
        }
        g.put("id", id)
        val file = JSONObject().put("path", entry.optString("path"))
        for (k in listOf("quality", "languages", "releaseGroup", "downloadId")) copyKey(entry, file, k)
        if (!file.has("languages")) file.put("languages", JSONArray())
        var epIds: JSONArray? = null
        if (sonarr) {
            epIds = g.optJSONArray("episodeIds")
            if (epIds == null || epIds.length() == 0) {
                epIds = episodeIds(c, id, g.optInt("season", -1), g.optInt("episode", -1), g.optInt("endEpisode", -1))
            }
            if (epIds == null) return if (userConfirmed) "Sonarr is still loading the episodes of this series. Try again in a minute." else RETRY
            if (epIds.length() == 0) return "Episode not found in this series."
            g.put("episodeIds", epIds)
            file.put("seriesId", id).put("episodeIds", epIds)
        } else {
            file.put("movieId", id)
        }
        val path = entry.optString("path")
        val name = File(path).name
        val before = fileState(c, sonarr, id, epIds)
        val svcName = if (sonarr) "Sonarr" else "Radarr"

        // 1. Radarr / Sonarr import it
        AutoImport.setStatus("$svcName → " + g.optString("label"))
        val arrError: String? = try {
            val cmd = JSONObject().put("name", "ManualImport").put("files", JSONArray().put(file)).put("importMode", mode)
            val started = if (sonarr) SonarrApi.get(c).startCommand(cmd) else RadarrApi.get(c).startCommand(cmd)
            waitForCommand(c, sonarr, started.optInt("id", 0))
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
        if (imported(c, sonarr, id, epIds, before)) {
            ImportStore.recordImported(c, path)
            Log.i(TAG, "imported by $svc: $name -> " + g.optString("label"))
            return null
        }
        Log.w(TAG, "$svc did not import $name" + (arrError?.let { ": $it" } ?: ""))

        val hadFile = if (sonarr) before.matches(Regex(".*=[1-9].*")) else before != "-" && before != "?"
        if (hadFile) {
            // replacing a file is left to Radarr / Sonarr: a second copy in the folder would show up twice
            return "$svcName: " + (arrError ?: "the file was not imported (it already has one).")
        }

        // 2. the app copies the file into the movie / season folder and has it rescanned
        AutoImport.setStatus("Copying → " + g.optString("label"))
        val copyError = copyIntoLibrary(c, sonarr, id, g, path)
        if (copyError == null && imported(c, sonarr, id, epIds, before)) {
            if (mode == "move") File(path).delete()
            ImportStore.recordImported(c, path)
            removeFromQueue(c, sonarr, entry.optString("downloadId"))
            Log.i(TAG, "copied by the app: $name -> " + g.optString("label"))
            return null
        }
        return "$svcName: " + (arrError ?: "the file was not imported.") +
            if (copyError != null) " · Copy: $copyError" else " · $svcName did not register the copied file."
    }

    /** Waits for a command; null when it completed, otherwise its message. */
    fun waitForCommand(c: Context, sonarr: Boolean, cmdId: Int): String? {
        if (cmdId <= 0) return "the import could not be started."
        val until = System.currentTimeMillis() + COMMAND_TIMEOUT_MS
        while (System.currentTimeMillis() < until) {
            try {
                Thread.sleep(3000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return "interrupted"
            }
            val st = if (sonarr) SonarrApi.get(c).commandStatus(cmdId) else RadarrApi.get(c).commandStatus(cmdId)
            when (val s = st.optString("status", "").lowercase(Locale.ROOT)) {
                "completed" -> return null
                "failed", "aborted", "cancelled", "orphaned" -> {
                    val msg = st.optString("exception", "").ifEmpty { st.optString("message", s) }
                    return msg.substringBefore('\n')
                }
            }
        }
        return "the import took too long."
    }

    /** A fingerprint of the files of the movie / episodes, to tell whether an import changed it. */
    private fun fileState(c: Context, sonarr: Boolean, id: Int, epIds: JSONArray?): String = try {
        if (!sonarr) {
            val m = RadarrApi.get(c).movie(id)
            val mf = m.optJSONObject("movieFile")
            if (m.optBoolean("hasFile") && mf != null) mf.optInt("id").toString() + ":" + mf.optString("path") else "-"
        } else {
            val want = (0 until (epIds?.length() ?: 0)).map { epIds!!.optInt(it) }.toSet()
            val all = SonarrApi.get(c).episodes(id)
            buildString {
                for (i in 0 until all.length()) {
                    val e = all.optJSONObject(i) ?: continue
                    if (e.optInt("id") !in want) continue
                    append(e.optInt("id")).append('=').append(if (e.optBoolean("hasFile")) e.optInt("episodeFileId") else 0).append(';')
                }
            }
        }
    } catch (_: Throwable) {
        "?"
    }

    /** True when every target now has a file and it is not the one it had before. */
    private fun imported(c: Context, sonarr: Boolean, id: Int, epIds: JSONArray?, before: String): Boolean {
        val after = fileState(c, sonarr, id, epIds)
        if (after == "?" || after == before) return false
        return if (!sonarr) after != "-" else !after.contains("=0;")
    }

    /**
     * The fallback: copies the download into Radarr / Sonarr's folder for it ("Title (Year)/Title (Year).mkv" or
     * "Series/Season 1/Series - S01E05.mkv", the season folder spelled as Sonarr's naming settings say, or the series
     * folder itself for a series without season folders), with its subtitles, checks the size, then has Radarr /
     * Sonarr rescan it (they register the file and rename it to their format). Returns null on success.
     */
    private fun copyIntoLibrary(c: Context, sonarr: Boolean, id: Int, g: JSONObject, srcPath: String): String? {
        val src = File(srcPath)
        if (!src.canRead()) return "cannot read " + src.name
        return try {
            val ext = if (src.name.contains('.')) src.name.substring(src.name.lastIndexOf('.')) else ".mkv"
            val dir: File
            val base: String
            if (!sonarr) {
                val m = RadarrApi.get(c).movie(id)
                val mp = m.optString("path", "")
                if (mp.isEmpty()) return "Radarr has no folder for this movie."
                dir = File(mp)
                val y = m.optInt("year", 0)
                base = OrganizePlanner.fileSafe(m.optString("title", "Movie")) + if (y > 0) " ($y)" else ""
            } else {
                val api = SonarrApi.get(c)
                val se = api.series(id)
                val sp = se.optString("path", "")
                if (sp.isEmpty()) return "Sonarr has no folder for this series."
                val season = maxOf(0, g.optInt("season", 1))
                dir = if (se.optBoolean("seasonFolder", true)) File(sp, seasonFolder(api, File(sp), season)) else File(sp)
                val ep = g.optInt("episode", 1)
                val endEp = g.optInt("endEpisode", -1)
                base = OrganizePlanner.fileSafe(se.optString("title", "Series")) +
                    String.format(Locale.ROOT, " - S%02dE%02d", season, maxOf(ep, 0)) +
                    if (endEp > ep) String.format(Locale.ROOT, "-E%02d", endEp) else ""
            }
            if (!dir.isDirectory && !dir.mkdirs()) return "cannot create " + dir.absolutePath
            val dst = File(dir, base + ext)
            if (!(dst.exists() && dst.length() == src.length())) OrganizeExecutor.copyVerified(src, dst)
            for (s in OrganizePlanner.sidecarsFor(src, dst, false)) {
                try {
                    if (!s.destination.exists()) OrganizeExecutor.copyVerified(s.source, s.destination)
                } catch (_: Throwable) {
                    // a subtitle that cannot be copied does not fail the video
                }
            }
            val cmd = if (sonarr) JSONObject().put("name", "RescanSeries").put("seriesId", id)
            else JSONObject().put("name", "RescanMovie").put("movieId", id)
            val started = if (sonarr) SonarrApi.get(c).startCommand(cmd) else RadarrApi.get(c).startCommand(cmd)
            waitForCommand(c, sonarr, started.optInt("id", 0))?.let { "rescan: $it" }
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    /** The season's folder: the one the series already has ("Season 1" or "Season 01"), else Sonarr's format. */
    private fun seasonFolder(api: SonarrApi, seriesDir: File, season: Int): String {
        seriesDir.listFiles { d -> d.isDirectory }?.forEach { d ->
            val m = Regex("(?i)^season[ ._-]*(\\d{1,3})$").matchEntire(d.name)
            if (m != null && m.groupValues[1].toInt() == season) return d.name
            if (season == 0 && d.name.equals("specials", ignoreCase = true)) return d.name
        }
        val naming = try { api.namingConfig() } catch (_: Throwable) { null }
        return ImportMatching.sonarrSeasonFolder(
            naming?.optString("seasonFolderFormat"), naming?.optString("specialsFolderFormat"), season,
        ) ?: OrganizePlanner.seasonFolderName(season)
    }

    /** A download that was imported by hand would stay "import blocked" in the queue: removed (kept in Transmission). */
    private fun removeFromQueue(c: Context, sonarr: Boolean, downloadId: String?) {
        if (downloadId.isNullOrEmpty()) return
        try {
            val q = if (sonarr) SonarrApi.get(c).queue(1, 200) else RadarrApi.get(c).queue(1, 200)
            val recs = q.optJSONArray("records") ?: return
            for (i in 0 until recs.length()) {
                val r = recs.optJSONObject(i) ?: continue
                if (!downloadId.equals(r.optString("downloadId"), ignoreCase = true)) continue
                if (sonarr) SonarrApi.get(c).removeQueueItem(r.optInt("id"), false, false, true)
                else RadarrApi.get(c).removeQueueItem(r.optInt("id"), false, false)
            }
        } catch (t: Throwable) {
            Log.d(TAG, "queue cleanup: " + t.message)
        }
    }

    /** Episode ids of season/ep..endEp, null when the series has no episodes loaded yet, empty when not found. */
    private fun episodeIds(c: Context, seriesId: Int, season: Int, ep: Int, endEp: Int): JSONArray? {
        if (season < 0 || ep <= 0) return JSONArray()
        var all: JSONArray? = null
        for (attempt in 0 until 6) {
            all = SonarrApi.get(c).episodes(seriesId)
            if (all.length() > 0) break
            try {
                Thread.sleep(5000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        if (all == null || all.length() == 0) return null
        val last = maxOf(ep, endEp)
        val ids = JSONArray()
        for (i in 0 until all.length()) {
            val e = all.optJSONObject(i) ?: continue
            if (e.optInt("seasonNumber", -1) != season) continue
            if (e.optInt("episodeNumber", -1) in ep..last) ids.put(e.optInt("id"))
        }
        return ids
    }

    /** The id of this title in the library (0 when not there). */
    fun libraryId(c: Context, sonarr: Boolean, lookup: JSONObject): Int {
        if (lookup.optInt("id", 0) > 0) return lookup.optInt("id")
        if (sonarr) {
            val tvdb = lookup.optInt("tvdbId", 0)
            if (tvdb <= 0) return 0
            val all = SonarrApi.get(c).series()
            for (i in 0 until all.length()) {
                val s = all.optJSONObject(i) ?: continue
                if (s.optInt("tvdbId") == tvdb) return s.optInt("id")
            }
        } else {
            val tmdb = lookup.optInt("tmdbId", 0)
            if (tmdb <= 0) return 0
            val all = RadarrApi.get(c).movies()
            for (i in 0 until all.length()) {
                val m = all.optJSONObject(i) ?: continue
                if (m.optInt("tmdbId") == tmdb) return m.optInt("id")
            }
        }
        return 0
    }

    private fun addMovie(c: Context, lookup: JSONObject): Int {
        val api = RadarrApi.get(c)
        val root = firstRoot(api.rootFolders(), MediaStorageManager.getInstance(c).moviesDir)
        val profile = commonProfile(api.movies(), api.qualityProfiles())
        val added = api.addMovie(lookup, root, profile, true, "announced", false)
        val id = added.optInt("id", 0)
        return if (id > 0) id else libraryId(c, false, lookup)
    }

    private fun addSeries(c: Context, lookup: JSONObject): Int {
        val api = SonarrApi.get(c)
        val root = firstRoot(api.rootFolders(), MediaStorageManager.getInstance(c).tvDir)
        val profile = commonProfile(api.series(), api.qualityProfiles())
        // nothing monitored and no search: only the file that is here is imported
        api.addSeries(lookup, root, profile, "none", true, lookup.optString("seriesType", "standard"), false)
        return libraryId(c, true, lookup)
    }

    private fun firstRoot(roots: JSONArray?, fallback: File): String {
        for (i in 0 until (roots?.length() ?: 0)) {
            val p = roots!!.optJSONObject(i)?.optString("path").orEmpty()
            if (p.isNotEmpty()) return p
        }
        return fallback.absolutePath
    }

    /** The quality profile most of the library uses, else the first one. */
    private fun commonProfile(items: JSONArray?, profiles: JSONArray?): Int {
        val count = HashMap<Int, Int>()
        for (i in 0 until (items?.length() ?: 0)) {
            val q = items!!.optJSONObject(i)?.optInt("qualityProfileId", -1) ?: -1
            if (q > 0) count[q] = (count[q] ?: 0) + 1
        }
        count.maxByOrNull { it.value }?.let { return it.key }
        return profiles?.optJSONObject(0)?.optInt("id", 1) ?: 1
    }

    private fun copyKey(from: JSONObject, to: JSONObject, key: String) {
        if (from.has(key) && !from.isNull(key)) to.put(key, from.get(key))
    }
}
