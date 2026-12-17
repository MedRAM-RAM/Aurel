package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads subtitles for every movie and episode in Jellyfin, newest first, then the rest of the library in the
 * background: up to [JellyfinMediaSetup.MAX_PER_LANGUAGE] per chosen language, the best timed ones
 * ([SubtitleTiming]), from the Stremio & Nuvio addon on this phone (the same sources and ranking as Jellyfin's
 * own subtitle search). The files are written beside the video ("Movie.Aurel 1.ar.srt") and Jellyfin rescans it.
 * A title that has too few subtitles yet is tried again later (6 h, 1 day, 3 days, 1 week).
 */
object AutoSubtitles {
    private const val TAG = "AutoSubtitles"
    private const val BRIDGE = "http://127.0.0.1:7070"
    private const val STATE = "auto_subtitles.json"
    private const val PER_TICK_MS = 4 * 60_000L
    private const val CANDIDATES_PER_LANGUAGE = 8
    private val RETRY_H = longArrayOf(6, 24, 72, 168)

    private fun stateFile(c: Context) = File(c.filesDir, STATE)

    private fun load(c: Context): JSONObject = try {
        JSONObject(stateFile(c).readText())
    } catch (_: Throwable) {
        JSONObject()
    }

    private fun save(c: Context, o: JSONObject) {
        try {
            val f = stateFile(c)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        } catch (t: Throwable) {
            Log.w(TAG, "save: ${t.message}")
        }
    }

    /** Short English summary for the settings page (translated when shown): counts and the last title. */
    @JvmStatic
    fun summary(c: Context): JSONObject {
        val o = load(c)
        return JSONObject().put("added", o.optInt("added")).put("titles", o.optInt("titles"))
            .put("last", o.optString("last")).put("problem", o.optString("problem"))
    }

    /** Forget the retry times so every title without enough subtitles is tried again at the next pass. */
    @JvmStatic
    fun retryAll(c: Context) {
        val o = load(c)
        val items = o.optJSONObject("items") ?: JSONObject()
        for (k in items.keys()) items.optJSONObject(k)?.let { if (!it.optBoolean("done")) it.put("next", 0L) }
        o.put("bf", 0)
        save(c, o)
        JellyfinMediaSetup.applyNow(c)
    }

    /** One pass (on the setup thread): new titles first, then due retries, then a few older titles. */
    @JvmStatic
    fun tick(c: Context) {
        if (!JellyfinMediaSetup.isAutoSubtitles(c)) return
        val langs = JellyfinMediaSetup.subtitleLanguages(c)
        if (langs.isEmpty()) return
        val st = load(c)
        val items = st.optJSONObject("items") ?: JSONObject().also { st.put("items", it) }
        val started = System.currentTimeMillis()
        val seriesImdb = HashMap<String, String?>()

        val queue = ArrayList<JSONObject>()
        val queued = HashSet<String>()
        fun want(it: JSONObject): Boolean {
            val id = it.optString("Id")
            if (id.isEmpty() || it.optString("Path").isEmpty() || it.optString("LocationType") == "Virtual") return false
            val s = items.optJSONObject(id) ?: return true
            if (s.optString("langs") != langs.joinToString(",")) return true // languages changed since
            return !s.optBoolean("done") && s.optLong("next") <= started
        }
        // newest titles
        page(c, "Descending", 0, 40)?.let { arr ->
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (want(it) && queued.add(it.optString("Id"))) queue.add(it) }
        }
        // due retries
        val due = items.keys().asSequence().filter { k -> items.optJSONObject(k)?.let { !it.optBoolean("done") && it.optLong("next") <= started } == true }
            .filter { it !in queued }.take(20).toList()
        if (due.isNotEmpty()) byIds(c, due)?.let { arr ->
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (want(it) && queued.add(it.optString("Id"))) queue.add(it) }
        }
        // the rest of the library, oldest first, a page at a time
        val bf = st.optInt("bf")
        val older = page(c, "Ascending", bf, 25)
        if (older != null) {
            for (i in 0 until older.length()) older.getJSONObject(i).let { if (want(it) && queued.add(it.optString("Id"))) queue.add(it) }
        }

        for (item in queue) {
            if (System.currentTimeMillis() - started > PER_TICK_MS) break
            if (!JellyfinMediaSetup.isAutoSubtitles(c)) break
            val id = item.optString("Id")
            val rec = items.optJSONObject(id) ?: JSONObject()
            val added = try {
                process(c, item, langs, seriesImdb)
            } catch (e: BridgeDown) {
                st.put("problem", "Turn on the Stremio & Nuvio addon: it finds the subtitles.")
                save(c, st)
                return
            } catch (t: Throwable) {
                Log.w(TAG, "item: ${t.javaClass.simpleName} ${t.message}")
                null
            }
            st.put("problem", "")
            val tries = rec.optInt("tries") + 1
            rec.put("tries", tries).put("langs", langs.joinToString(","))
            if (added != null && added.full) {
                rec.put("done", true)
            } else {
                rec.put("done", tries > RETRY_H.size)
                rec.put("next", System.currentTimeMillis() + RETRY_H[minOf(tries - 1, RETRY_H.size - 1)] * 3_600_000L)
            }
            if (added != null && added.count > 0) {
                st.put("added", st.optInt("added") + added.count)
                st.put("titles", st.optInt("titles") + 1)
                st.put("last", label(item) + " · " + added.count)
            }
            items.put(id, rec)
            save(c, st)
        }
        // the older page is finished when none of it still waits for a first try
        if (older != null && older.length() > 0 &&
            (0 until older.length()).none { i -> older.getJSONObject(i).let { want(it) && !items.has(it.optString("Id")) } }
        ) st.put("bf", bf + older.length())
        save(c, st)
    }

    private class BridgeDown : Exception()

    private class Result(val count: Int, val full: Boolean)

    private const val FIELDS = "Path,ProviderIds,MediaStreams,MediaSources"

    private fun page(c: Context, order: String, start: Int, limit: Int): JSONArray? {
        val r = JellyfinMediaSetup.http(c, "GET", "/Items?Recursive=true&IncludeItemTypes=Movie,Episode&IsMissing=false" +
            "&Fields=$FIELDS&SortBy=DateCreated,SortName&SortOrder=$order&StartIndex=$start&Limit=$limit")
        return if (r.ok) JSONObject(r.body).optJSONArray("Items") else null
    }

    private fun byIds(c: Context, ids: List<String>): JSONArray? {
        val r = JellyfinMediaSetup.http(c, "GET", "/Items?Ids=${ids.joinToString(",")}&Fields=$FIELDS")
        return if (r.ok) JSONObject(r.body).optJSONArray("Items") else null
    }

    private fun label(item: JSONObject): String =
        if (item.optString("Type") == "Episode") {
            item.optString("SeriesName") + " S" + item.optInt("ParentIndexNumber") + "E" + item.optInt("IndexNumber")
        } else {
            item.optString("Name")
        }

    /** How many subtitles of each language the video has (embedded and beside it). */
    @JvmStatic
    fun existingCounts(item: JSONObject): Map<String, Int> {
        val out = HashMap<String, Int>()
        val streams = item.optJSONArray("MediaStreams") ?: return out
        for (i in 0 until streams.length()) {
            val s = streams.getJSONObject(i)
            if (s.optString("Type") != "Subtitle") continue
            val lang = MediaLanguages.normalize(s.optString("Language")) ?: continue
            out[lang] = (out[lang] ?: 0) + 1
        }
        return out
    }

    private fun imdbOf(c: Context, item: JSONObject, cache: HashMap<String, String?>): String? {
        if (item.optString("Type") != "Episode") return item.optJSONObject("ProviderIds")?.optString("Imdb")?.takeIf { it.isNotEmpty() }
        val sid = item.optString("SeriesId").takeIf { it.isNotEmpty() } ?: return null
        if (!cache.containsKey(sid)) {
            val r = JellyfinMediaSetup.http(c, "GET", "/Items?Ids=$sid&Fields=ProviderIds")
            cache[sid] = if (!r.ok) null else JSONObject(r.body).optJSONArray("Items")?.optJSONObject(0)
                ?.optJSONObject("ProviderIds")?.optString("Imdb")?.takeIf { it.isNotEmpty() }
        }
        return cache[sid]
    }

    private fun process(c: Context, item: JSONObject, langs: List<String>, cache: HashMap<String, String?>): Result? {
        val have = existingCounts(item)
        val slots = langs.associateWith { maxOf(0, JellyfinMediaSetup.MAX_PER_LANGUAGE - (have[it] ?: 0)) }
        if (slots.values.all { it == 0 }) return Result(0, true)
        val imdb = imdbOf(c, item, cache) ?: return null // metadata not there yet: try again later
        val episode = item.optString("Type") == "Episode"
        val stremioId = if (episode) {
            if (!item.has("ParentIndexNumber") || !item.has("IndexNumber")) return null
            imdb + ":" + item.optInt("ParentIndexNumber") + ":" + item.optInt("IndexNumber")
        } else imdb
        val path = item.optString("Path")
        val video = File(path)

        val candidates = ArrayList<SubtitleTiming.Candidate>()
        var rank = 0
        for (lang in langs) {
            if ((slots[lang] ?: 0) == 0) continue
            val list = search(if (episode) "series" else "movie", stremioId, lang, video.name)
            var n = 0
            for (s in list) {
                if (n >= CANDIDATES_PER_LANGUAGE) break
                val text = download(s.first) ?: continue
                candidates.add(SubtitleTiming.Candidate(s.first, MediaLanguages.normalize(s.second) ?: lang, rank++, text))
                n++
            }
        }
        if (candidates.isEmpty()) return Result(0, false)
        val runtime = item.optLong("RunTimeTicks") / 10_000
        val picks = SubtitleTiming.choose(candidates, references(c, item), runtime, slots)
        var written = 0
        for (p in picks) if (save(c, item, video, p)) written++
        if (written > 0) {
            JellyfinMediaSetup.http(c, "POST", "/Items/${item.optString("Id")}/Refresh?metadataRefreshMode=Default&imageRefreshMode=None" +
                "&replaceAllMetadata=false&replaceAllImages=false")
        }
        val full = langs.all { l -> (slots[l] ?: 0) <= picks.count { it.candidate.lang == l } }
        return Result(written, full)
    }

    /** The addon's ranked answers for one language: (url, language). Only addresses on this phone. */
    private fun search(type: String, id: String, lang: String, fileName: String): List<Pair<String, String>> {
        val url = BRIDGE + "/jellyfin/subtitles/" + type + "/" + JellyfinMediaSetup.enc(id) + ".json?lang=" +
            JellyfinMediaSetup.enc(lang) + "&filename=" + JellyfinMediaSetup.enc(fileName)
        val conn = URL(url).openConnection() as HttpURLConnection
        val body = try {
            conn.connectTimeout = 3000
            conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code != 200) {
                if (code == 503) throw BridgeDown()
                return emptyList()
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: java.net.ConnectException) {
            throw BridgeDown()
        } finally {
            conn.disconnect()
        }
        val arr = JSONObject(body).optJSONArray("subtitles") ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val link = s.optString("url")
            if (!isLocal(link)) continue
            out.add(link to s.optString("lang", lang))
        }
        return out
    }

    private fun isLocal(link: String): Boolean = try {
        val u = URL(link)
        u.protocol == "http" && (u.host == "127.0.0.1" || u.host == "localhost")
    } catch (_: Throwable) {
        false
    }

    /** The file as bytes kept 1:1 in a String (ISO-8859-1), so any encoding survives a time shift. */
    private fun download(link: String): String? {
        val conn = URL(link).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 3000
            conn.readTimeout = 30_000
            if (conn.responseCode != 200) return null
            val bytes = conn.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > 3 * 1024 * 1024) return null
                }
                buf.toByteArray()
            }
            String(bytes, Charsets.ISO_8859_1)
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** The video's own text subtitles (up to two), as timing references. */
    private fun references(c: Context, item: JSONObject): List<String> {
        val out = ArrayList<String>()
        val source = item.optJSONArray("MediaSources")?.optJSONObject(0) ?: return out
        val streams = source.optJSONArray("MediaStreams") ?: item.optJSONArray("MediaStreams") ?: return out
        for (i in 0 until streams.length()) {
            if (out.size >= 2) break
            val s = streams.getJSONObject(i)
            if (s.optString("Type") != "Subtitle" || !s.optBoolean("IsTextSubtitleStream") || s.optBoolean("IsExternal")) continue
            val r = try {
                JellyfinMediaSetup.http(c, "GET", "/Videos/${item.optString("Id")}/${source.optString("Id")}/Subtitles/${s.optInt("Index")}/Stream.srt",
                    readTimeoutMs = 120_000)
            } catch (_: Throwable) {
                continue
            }
            if (r.ok && r.body.contains("-->")) out.add(r.body)
        }
        return out
    }

    /** Next free "<video>.Aurel <n>.<lang>.<ext>" beside the video. */
    @JvmStatic
    fun fileName(videoBase: String, lang: String, n: Int, ext: String): String =
        "$videoBase.Aurel $n.${MediaLanguages.fileCode(lang)}.$ext"

    private fun save(c: Context, item: JSONObject, video: File, p: SubtitleTiming.Pick): Boolean {
        val text = p.text()
        val ext = if (text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("WEBVTT")) "vtt" else "srt"
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        val dir = video.parentFile
        val base = video.name.substringBeforeLast('.')
        if (dir != null && dir.canWrite()) {
            var n = 1
            while (File(dir, fileName(base, p.candidate.lang, n, "srt")).exists() || File(dir, fileName(base, p.candidate.lang, n, "vtt")).exists()) n++
            try {
                File(dir, fileName(base, p.candidate.lang, n, ext)).writeBytes(bytes)
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "write: ${t.message}")
            }
        }
        // the folder is not writable from here: Jellyfin stores it itself
        val body = JSONObject().put("Language", p.candidate.lang).put("Format", ext).put("IsForced", false)
            .put("IsHearingImpaired", false).put("Data", Base64.encodeToString(bytes, Base64.NO_WRAP))
        return JellyfinMediaSetup.http(c, "POST", "/Videos/${item.optString("Id")}/Subtitles", body.toString()).ok
    }
}
