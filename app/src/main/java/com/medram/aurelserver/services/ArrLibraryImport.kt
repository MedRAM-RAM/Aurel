package com.medram.aurelserver.services

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale

/**
 * Adds the movies and series that are already on disk to Radarr / Sonarr (looked up by folder name, never searched
 * for or downloaded again). Best effort: failures are logged and ignored.
 */
object ArrLibraryImport {
    private const val TAG = "ArrLibraryImport"

    private fun isVideoFile(name: String?): Boolean {
        val f = name?.lowercase(Locale.ROOT) ?: return false
        return f.endsWith(".mp4") || f.endsWith(".mkv") || f.endsWith(".avi") || f.endsWith(".mov") ||
            f.endsWith(".wmv") || f.endsWith(".m4v") || f.endsWith(".webm") || f.endsWith(".ts")
    }

    private fun array(url: String): JSONArray? {
        val resp = ArrHttp.get(url)
        return if (resp.startsWith("[")) JSONArray(resp) else null
    }

    @JvmStatic
    fun movies(port: Int, apiKey: String, moviesDir: File, log: StringBuilder) {
        val base = "http://127.0.0.1:$port/api/v3"
        try {
            ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"DownloadedMoviesScan\",\"path\":\"${moviesDir.absolutePath}\"}")
            ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"RescanMovie\"}")

            val items = moviesDir.listFiles { f -> f.isDirectory || isVideoFile(f.name) }
            if (items == null || items.isEmpty()) return

            val tracked = HashSet<String>()
            array("$base/movie?apiKey=$apiKey")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val t = m.optString("title", "").lowercase(Locale.ROOT)
                    if (t.isNotEmpty()) tracked.add(t)
                    val folder = m.optString("folderName", "").lowercase(Locale.ROOT)
                    if (folder.isNotEmpty()) tracked.add(folder)
                }
            }

            var imported = 0
            for (item in items) {
                var itemName = item.name
                if (item.isFile) {
                    val dot = itemName.lastIndexOf('.')
                    if (dot > 0) itemName = itemName.substring(0, dot)
                }
                val clean = itemName.replace(Regex("\\s*\\(\\d{4}\\).*"), "")
                    .replace(Regex("[\\[\\]._-]"), " ").trim().lowercase(Locale.ROOT)
                if (tracked.contains(itemName.lowercase(Locale.ROOT)) || tracked.contains(clean)) continue

                val query = URLEncoder.encode(clean.ifEmpty { itemName }, "UTF-8")
                val results = array("$base/movie/lookup?term=$query&apiKey=$apiKey") ?: continue
                if (results.length() == 0) continue
                val movie = results.getJSONObject(0)
                movie.put("rootFolderPath", moviesDir.absolutePath)
                movie.put("path", if (item.isDirectory) item.absolutePath
                    else File(moviesDir, movie.optString("title", itemName)).absolutePath)
                movie.put("monitored", true)
                movie.put("minimumAvailability", "announced")
                movie.put("addOptions", JSONObject().put("searchForMovie", false).put("monitor", "movieOnly"))

                if (ArrHttp.post("$base/movie?apiKey=$apiKey", movie.toString())) {
                    imported++
                    log.append("[OK] Imported movie: ").append(movie.optString("title")).append("\n")
                    tracked.add(movie.optString("title", "").lowercase(Locale.ROOT))
                }
            }
            if (imported > 0) {
                log.append("[OK] Auto-imported ").append(imported).append(" existing movie(s) into Radarr\n")
                ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"RescanMovie\"}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "[AutoWire] scanAndImportExistingMovies warning: ${t.message}")
        }
    }

    @JvmStatic
    fun series(port: Int, apiKey: String, tvDir: File, log: StringBuilder) {
        val base = "http://127.0.0.1:$port/api/v3"
        try {
            ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"DownloadedEpisodesScan\",\"path\":\"${tvDir.absolutePath}\"}")
            ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"RescanSeries\"}")

            val folders = tvDir.listFiles { f -> f.isDirectory }
            if (folders == null || folders.isEmpty()) return

            val tracked = HashSet<String>()
            array("$base/series?apiKey=$apiKey")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val t = arr.getJSONObject(i).optString("title", "").lowercase(Locale.ROOT)
                    if (t.isNotEmpty()) tracked.add(t)
                }
            }

            var imported = 0
            for (folder in folders) {
                val name = folder.name
                val clean = name.replace(Regex("\\s*\\(\\d{4}\\).*"), "").trim().lowercase(Locale.ROOT)
                if (tracked.contains(name.lowercase(Locale.ROOT)) || tracked.contains(clean)) continue

                val query = URLEncoder.encode(name, "UTF-8")
                val results = array("$base/series/lookup?term=$query&apiKey=$apiKey") ?: continue
                if (results.length() == 0) continue
                val series = results.getJSONObject(0)
                series.put("rootFolderPath", tvDir.absolutePath)
                series.put("path", folder.absolutePath)
                series.put("monitored", true)
                series.put("addOptions", JSONObject().put("searchForMissingEpisodes", false))

                if (ArrHttp.post("$base/series?apiKey=$apiKey", series.toString())) {
                    imported++
                    log.append("[OK] Imported TV series: ").append(series.optString("title")).append("\n")
                    tracked.add(series.optString("title", "").lowercase(Locale.ROOT))
                }
            }
            if (imported > 0) {
                log.append("[OK] Auto-imported ").append(imported).append(" existing series into Sonarr\n")
                ArrHttp.post("$base/command?apiKey=$apiKey", "{\"name\":\"RescanSeries\"}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "[AutoWire] scanAndImportExistingSeries warning: ${t.message}")
        }
    }
}
