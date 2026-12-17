package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.jellyarr.addons.api.Addon
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Keeps the app's addons up to date from the MedRAM-RAM/aurel-addons releases. The latest release carries an
 * `addons.json` index (`{"addons":[{"id","version","url","sha256"}]}`) and one zip per addon.
 *
 * Today this covers the Jellyfin plugin ("jellyfin-subtitles"): a newer version is downloaded, checked against
 * its SHA-256, kept in the app's files and installed into Jellyfin (it loads at Jellyfin's next start). The copy
 * inside the app stays as the offline fallback. The index itself must carry a valid signature ([AddonSignature])
 * as soon as the app has a signing key, so a hijacked release cannot make phones run other code.
 */
object AddonUpdater {

    private const val TAG = "AddonUpdater"
    private const val INDEX_URL = "https://github.com/MedRAM-RAM/aurel-addons/releases/latest/download/addons.json"
    private const val RELEASES_PREFIX = "https://github.com/MedRAM-RAM/aurel-addons/releases/download/"
    private const val PREFS = "addon_updater"
    private const val INTERVAL_MS = 12 * 60 * 60 * 1000L
    private const val MAX_ZIP = 20 * 1024 * 1024
    private val VERSION = Regex("\\d+(\\.\\d+){1,3}")
    @Volatile private var running = false

    /** Checks in the background (at most every 12 hours unless [force]); [done] runs afterwards. */
    @JvmStatic
    fun checkInBackground(context: Context, force: Boolean, done: Runnable?) {
        val c = context.applicationContext
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (running || (!force && System.currentTimeMillis() - p.getLong("last", 0) < INTERVAL_MS)) return
        running = true
        Thread({
            try {
                val r = check(c, force)
                p.edit().putLong("last", System.currentTimeMillis()).putString("result", r ?: "").apply()
            } catch (t: Throwable) {
                Log.w(TAG, "check failed: ${t.message}")
            } finally {
                running = false
                done?.run()
            }
        }, "addon-updater").start()
    }

    /** One check. Returns a short note of what changed, or null when nothing did. Blocking. */
    @Throws(Exception::class)
    private fun check(c: Context, force: Boolean): String? {
        val raw = get(INDEX_URL, 256 * 1024)
        // an index nobody signed is not trusted once the app carries a signing key
        val keys = AddonSignature.trustedKeys(c)
        if (keys.isNotEmpty()) {
            val sig = try { get("$INDEX_URL.sig", 4 * 1024) } catch (t: Throwable) { ByteArray(0) }
            if (!AddonSignature.verify(raw, sig, keys)) throw IllegalStateException("The addon list is not signed by Aurel Server")
        }
        val text = String(raw, StandardCharsets.UTF_8)
        val index = JSONObject(text)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("index", text).apply()
        val addons = index.optJSONArray("addons")
        val notes = ArrayList<String>()
        for (i in 0 until (addons?.length() ?: 0)) {
            val a = addons!!.optJSONObject(i) ?: continue
            val id = a.optString("id")
            val version = a.optString("version")
            if (!VERSION.matches(version)) continue
            try {
                val note = when {
                    id == "jellyfin-subtitles" -> updateJellyfinPlugin(c, a, version)
                    id == AddonManager.STREMIO && a.optString("kind") == "dex" -> updateDex(c, a, version, force)
                    else -> null
                }
                if (note != null) notes.add(note)
            } catch (t: Throwable) {
                Log.w(TAG, "$id: ${t.message}")
            }
        }
        return if (notes.isEmpty()) null else notes.joinToString(", ")
    }

    /** A check that was asked for (Install / Update): always installs what is newer; throws when it cannot. Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun checkNow(c: Context): String? {
        val r = check(c, true)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("last", System.currentTimeMillis()).apply()
        return r
    }

    /** The version the last check saw in the index for this addon, or null. */
    @JvmStatic
    fun availableVersion(c: Context, id: String): String? {
        try {
            val text = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("index", null) ?: return null
            val addons = JSONObject(text).optJSONArray("addons") ?: return null
            for (i in 0 until addons.length()) {
                val a = addons.optJSONObject(i)
                if (a != null && id == a.optString("id")) return a.optString("version", "").ifEmpty { null }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private fun updateJellyfinPlugin(c: Context, a: JSONObject, version: String): String? {
        val have = JellyfinSubtitlesPlugin.bundledVersion(c)
        if (have != null && JellyfinSubtitlesPlugin.compare(version, have) <= 0) return null
        downloadJellyfinPlugin(c, a.optString("url"), a.optString("sha256"), version)
        Log.i(TAG, "downloaded Jellyfin plugin $version")
        // Jellyfin already has an older copy: bring it up to date now (it loads at the next start).
        if (JellyfinSubtitlesPlugin.isAutoInstall(c) && JellyfinSubtitlesPlugin.installedVersion() != null) {
            JellyfinSubtitlesPlugin.install(c)
        }
        return "jellyfin-subtitles $version"
    }

    /** Downloads a zip from the addons releases and checks its SHA-256; throws when anything is off. */
    private fun fetchVerifiedZip(a: JSONObject): ByteArray {
        val url = a.optString("url")
        if (!url.startsWith(RELEASES_PREFIX)) throw IllegalStateException("unexpected addon address")
        val zip = get(url, MAX_ZIP)
        val sha = a.optString("sha256")
        if (sha.isEmpty() || !sha.equals(hex(MessageDigest.getInstance("SHA-256").digest(zip)), ignoreCase = true)) {
            throw IllegalStateException("addon checksum does not match")
        }
        return zip
    }

    /** The files of a flat zip whose names are in [wanted] (folders and ".." paths are ignored). */
    private fun unzip(zip: ByteArray, wanted: Set<String>): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val name = File(e.name).name
                if (e.isDirectory || name !in wanted) continue
                out[name] = zin.readBytes()
            }
        }
        return out
    }

    /** A code addon: a zip with addon.jar and meta.json. Stored verified; it runs from the next start or an explicit reload. */
    private fun updateDex(c: Context, a: JSONObject, version: String, force: Boolean): String? {
        val m = AddonManager.get(c)
        val id = a.getString("id")
        if (m.isRemoved(id) && !force) return null
        val have = m.installedVersion(id)
        if (have != null) {
            if (JellyfinSubtitlesPlugin.compare(version, have) <= 0) return null
            if (!force && !m.isAutoUpdate(id)) return null
        }
        if (a.optInt("api", 1) > Addon.API_VERSION) throw IllegalStateException("addon needs a newer app")
        val files = unzip(fetchVerifiedZip(a), setOf("addon.jar", "meta.json"))
        val jar = files["addon.jar"]
        val meta = files["meta.json"]
        if (jar == null || meta == null) throw IllegalStateException("addon archive is incomplete")
        val metaText = String(meta, StandardCharsets.UTF_8)
        val mj = JSONObject(metaText)
        if (id != mj.optString("id") || version != mj.optString("version")) {
            throw IllegalStateException("addon version does not match its index")
        }
        m.storeDownload(id, jar, metaText)
        Log.i(TAG, "downloaded addon $id $version")
        return "$id $version"
    }

    private fun downloadJellyfinPlugin(c: Context, url: String, sha256: String, version: String) {
        val files = unzip(
            fetchVerifiedZip(JSONObject().put("url", url).put("sha256", sha256)),
            setOf("JellyarrSubtitles.dll", "meta.json"),
        )
        if (files.size != 2) throw IllegalStateException("addon archive is incomplete")
        val meta = String(files.getValue("meta.json"), StandardCharsets.UTF_8)
        if (version != JSONObject(meta).optString("version")) throw IllegalStateException("addon version does not match its index")
        val dest = JellyfinSubtitlesPlugin.downloadedDir(c)
        val tmp = File(dest.parentFile, ".jellyfin-subtitles.tmp")
        JellyfinSubtitlesPlugin.deleteTree(tmp)
        if (!tmp.mkdirs()) throw IllegalStateException("cannot write addon folder")
        for ((name, bytes) in files) File(tmp, name).writeBytes(bytes)
        JellyfinSubtitlesPlugin.deleteTree(dest)
        if (!tmp.renameTo(dest)) throw IllegalStateException("cannot finish addon download")
    }

    private fun get(startUrl: String, max: Int): ByteArray {
        var url = startUrl
        for (hop in 0 until 5) { // GitHub release downloads redirect to another host
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10000
                conn.readTimeout = 30000
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc == null || !loc.startsWith("https://")) throw IllegalStateException("bad redirect")
                    url = loc
                    continue
                }
                if (code != 200) throw IllegalStateException("HTTP $code")
                return conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        if (out.size() > max) throw IllegalStateException("too large")
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("too many redirects")
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}
