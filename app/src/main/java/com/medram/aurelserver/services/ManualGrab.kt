package com.medram.aurelserver.services

import android.content.Context
import android.util.Base64
import com.medram.aurelserver.MediaRootMigration
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * A release the user picked by hand is downloaded whatever the quality settings say: those only steer automatic
 * downloads. Sonarr / Radarr refuse a pushed release that their profile does not want, so a manual pick goes, in order:
 * accepted push, then the same release from the service's own search (POST /release grabs it with no profile check),
 * then straight to the download client.
 */
object ManualGrab {

    /** The service's copy of a Prowlarr result: same guid, else same title (and indexer when both name one). */
    fun match(pick: JSONObject, list: List<JSONObject>): JSONObject? {
        val guid = pick.optString("guid")
        if (guid.isNotEmpty()) list.firstOrNull { it.optString("guid") == guid }?.let { return it }
        val title = norm(pick.optString("title"))
        if (title.isEmpty()) return null
        val same = list.filter { norm(it.optString("title")) == title }
        val indexer = pick.optString("indexer").lowercase(Locale.ROOT)
        return same.firstOrNull { indexer.isNotEmpty() && it.optString("indexer").lowercase(Locale.ROOT).startsWith(indexer.substringBefore(" (")) }
            ?: same.firstOrNull()
    }

    internal fun norm(s: String): String = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\u0600-\u06ff]+"), " ").trim()

    /** The magnet, else the download address, of a release; null when it has neither. */
    fun link(r: JSONObject): String? {
        fun s(k: String) = r.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
        return s("magnetUrl") ?: s("downloadUrl")
    }

    /** Folder the release goes to: the service's own download folder, so it shows in its queue and in Media > Import. */
    fun folder(ctx: Context, service: String?): String {
        val sm = MediaStorageManager.getInstance(ctx)
        return when (service) {
            "radarr" -> sm.radarrDownloadsDir
            "sonarr" -> sm.sonarrDownloadsDir
            else -> sm.downloadsDir
        }.also { it.mkdirs() }.absolutePath
    }

    /** Prowlarr categories 2000-2999 are movies, 5000-5999 TV. */
    fun serviceForCategories(r: JSONObject): String? {
        val cats = r.optJSONArray("categories") ?: return null
        for (i in 0 until cats.length()) {
            val c = cats.optJSONObject(i)?.optInt("id") ?: cats.optInt(i)
            if (c in 2000..2999) return "radarr"
            if (c in 5000..5999) return "sonarr"
        }
        return null
    }

    /**
     * Adds the release to the running download client (Transmission or qBittorrent). An http(s) link is fetched here:
     * Prowlarr answers some with a redirect to a magnet, which the client could not follow. The service has no record of
     * such a download, so the [title] of its library it was picked for is kept here ([picked]).
     */
    @Throws(Exception::class)
    fun toClient(ctx: Context, r: JSONObject, service: String?, title: Int = 0) {
        val link = link(r) ?: throw Exception("This release has no download link.")
        val a = JSONObject().put("download-dir", folder(ctx, service)).put("paused", false)
        if (service != null && QBit.enabled(ctx)) a.put("category", service)
        val got = if (link.startsWith("magnet:", true)) Fetched.Magnet(link) else fetch(link)
        val hash = when (got) {
            is Fetched.Magnet -> { a.put("filename", got.uri); magnetHash(got.uri) }
            is Fetched.Torrent -> { a.put("metainfo", Base64.encodeToString(got.bytes, Base64.NO_WRAP)); torrentHash(got.bytes) }
        }
        TransmissionApi.get(ctx).rpc("torrent-add", a, 60000)
        if (service != null && title > 0 && hash != null) picks(ctx).edit().putInt("$service:$hash", title).apply()
    }

    private fun picks(ctx: Context) = ctx.getSharedPreferences("manual_picks", Context.MODE_PRIVATE)

    /** The title in the library of [service] the download [hash] was picked for by hand; 0 when it was not. */
    fun picked(ctx: Context, service: String, hash: String): Int = picks(ctx).getInt("$service:${hash.uppercase(Locale.ROOT)}", 0)

    /** The id of a magnet's torrent as the services write it: 40 hex digits, upper case. Some magnets have it in base 32. */
    internal fun magnetHash(magnet: String): String? {
        val id = Regex("btih(?::|%3A)([0-9a-z]+)", RegexOption.IGNORE_CASE).find(magnet)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: return null
        if (id.length == 40) return id
        if (id.length != 32) return null
        return id.fold(BigInteger.ZERO) { n, c -> n.shiftLeft(5) + BigInteger.valueOf("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toLong()) }
            .toString(16).padStart(40, '0').uppercase(Locale.ROOT)
    }

    /** The same id of a torrent file: the SHA-1 of its "info" part as it stands in the file. */
    internal fun torrentHash(file: ByteArray): String? = try {
        val reader = MediaRootMigration.Bencode(file)
        reader.pos = 1
        var hash: String? = null
        while (hash == null && file[reader.pos] != 'e'.code.toByte()) {
            val key = String(reader.value() as ByteArray, Charsets.ISO_8859_1)
            val start = reader.pos
            reader.value()
            if (key == "info") hash = MessageDigest.getInstance("SHA-1").digest(file.copyOfRange(start, reader.pos)).joinToString("") { "%02X".format(it) }
        }
        hash
    } catch (_: RuntimeException) {
        null
    }

    sealed class Fetched {
        class Magnet(val uri: String) : Fetched()
        class Torrent(val bytes: ByteArray) : Fetched()
    }

    private fun fetch(start: String): Fetched {
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000
            c.readTimeout = 45000
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw Exception("The site sent no download.")
                    if (loc.startsWith("magnet:", true)) return Fetched.Magnet(loc)
                    url = URL(URL(url), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) throw Exception("The site answered HTTP $code.")
                val bytes = c.inputStream.use { it.readBytes() }
                val text = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1).trim()
                if (text.startsWith("magnet:", true)) return Fetched.Magnet(String(bytes).trim())
                if (!text.startsWith("d")) throw Exception("The site did not send a torrent file.")
                return Fetched.Torrent(bytes)
            } finally {
                c.disconnect()
            }
        }
        throw Exception("Too many redirects.")
    }
}
