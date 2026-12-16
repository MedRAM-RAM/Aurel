package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.jellyarr.addons.api.Addon
import com.jellyarr.addons.api.Host
import com.medram.aurelserver.I18n
import com.medram.aurelserver.NetworkUtils
import dalvik.system.DexClassLoader
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Code addons (today the Stremio & Nuvio addon). An addon is a jar holding classes.dex, built and released by the
 * MedRAM-RAM/aurel-addons repository, loaded here with a class loader of its own and driven through
 * [Addon]. The newest copy wins: one downloaded by [AddonUpdater] or the one shipped inside the app.
 *
 *     files/addons/<id>/addon.jar + meta.json     downloaded and verified copy
 *     assets/addons/<id>/addon.jar + meta.json    copy inside the app (CI puts it there), the offline fallback
 */
class AddonManager private constructor(private val app: Context) {

    private val loaded = HashMap<String, Addon>()
    private val loadedVersion = HashMap<String, String>()
    private val lastErrors = HashMap<String, String>()

    private fun prefs(): SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ what is installed

    private fun dir(id: String) = File(app.filesDir, "addons/$id")

    private fun metaVersion(json: String): String? = try {
        JSONObject(json).optString("version", "").takeIf { VERSION.matches(it) }
    } catch (_: Throwable) {
        null
    }

    /** Version of the verified download, or null. */
    fun downloadedVersion(id: String): String? = try {
        val d = dir(id)
        val meta = File(d, "meta.json")
        if (!meta.isFile || !File(d, "addon.jar").isFile) null else metaVersion(meta.readText(StandardCharsets.UTF_8))
    } catch (_: Throwable) {
        null
    }

    /** Version of the copy inside the app, or null when this build has none. */
    fun bundledVersion(id: String): String? = try {
        val v = app.assets.open("addons/$id/meta.json").use { metaVersion(String(it.readBytes(), StandardCharsets.UTF_8)) }
        app.assets.open("addons/$id/addon.jar").close()
        v
    } catch (_: Throwable) {
        null
    }

    /** The version that would run: the newer of the download and the bundled copy. */
    fun installedVersion(id: String): String? {
        if (isRemoved(id)) return null
        val d = downloadedVersion(id)
        val b = bundledVersion(id)
        return when {
            d == null -> b
            b == null -> d
            JellyfinSubtitlesPlugin.compare(d, b) >= 0 -> d
            else -> b
        }
    }

    /** Removed by the user: it stays off until installed again (the bundled copy is not used either). */
    fun isRemoved(id: String): Boolean = prefs().getBoolean("removed_$id", false)

    fun isAutoUpdate(id: String): Boolean = prefs().getBoolean("auto_$id", true)

    fun setAutoUpdate(id: String, on: Boolean) = prefs().edit().putBoolean("auto_$id", on).apply()

    fun lastError(id: String): String? = lastErrors[id]

    // ------------------------------------------------------------------ loading

    private val host = object : Host {
        override fun lanIp(): String? = NetworkUtils.getRawLanIp()
        override fun jellyfinToken(c: Context): String {
            PlaybackStats.addonUsed(c)
            return JellyfinLibraryClient.adminToken(c)
        }
        override fun tr(english: String?): String = I18n.tr(english)
    }

    /** The running addon, or null when it is not installed or failed to load. */
    @Synchronized
    fun addon(id: String): Addon? = loaded[id]

    @Synchronized
    fun loadedVersion(id: String): String? = loadedVersion[id]

    /** Loads (if needed) and starts every installed addon. Call off the main thread. */
    @Synchronized
    fun startAll() {
        for (id in listOf(STREMIO)) {
            try {
                if (installedVersion(id) == null) continue
                val a = loaded[id] ?: load(id)
                a.start()
            } catch (t: Throwable) {
                lastErrors[id] = t.message.toString()
                Log.w(TAG, "start $id: ${t.message}")
            }
        }
    }

    /** Stops the running copy and runs the newest installed one (after an update). Null on success, else the reason. */
    @Synchronized
    fun reload(id: String): String? = try {
        val old = loaded.remove(id)
        loadedVersion.remove(id)
        old?.stop()
        if (installedVersion(id) != null) load(id).start()
        null
    } catch (t: Throwable) {
        lastErrors[id] = t.message.toString()
        t.message.toString()
    }

    private fun load(id: String): Addon {
        val d = downloadedVersion(id)
        val b = bundledVersion(id)
        val useDownload = d != null && (b == null || JellyfinSubtitlesPlugin.compare(d, b) >= 0)
        val src = if (useDownload) File(dir(id), "addon.jar") else copyBundled(id, b)
        val version = if (useDownload) d else b
        val meta = readMeta(id, useDownload)
        val api = meta.optInt("api", 1)
        if (api > Addon.API_VERSION) throw IllegalStateException("This addon needs a newer Aurel Server (API $api)")
        // Android 14+ refuses to load code from a writable file.
        src.setReadOnly()
        val odex = File(app.codeCacheDir, "addon-$id").also { it.mkdirs() }
        val cl = DexClassLoader(src.absolutePath, odex.absolutePath, null, AddonManager::class.java.classLoader)
        val a = cl.loadClass(meta.optString("entry")).getDeclaredConstructor().newInstance() as Addon
        a.init(app, host)
        loaded[id] = a
        loadedVersion[id] = version!!
        lastErrors.remove(id)
        Log.i(TAG, "loaded $id $version")
        return a
    }

    private fun readMeta(id: String, downloaded: Boolean): JSONObject {
        val input = if (downloaded) File(dir(id), "meta.json").inputStream() else app.assets.open("addons/$id/meta.json")
        return input.use { JSONObject(String(it.readBytes(), StandardCharsets.UTF_8)) }
    }

    private fun copyBundled(id: String, version: String?): File {
        val out = File(app.filesDir, "addons/$id/bundled-$version.jar")
        if (out.isFile && out.length() > 0) return out
        out.parentFile!!.mkdirs()
        val tmp = File(out.parentFile, "bundled.tmp")
        tmp.delete()
        app.assets.open("addons/$id/addon.jar").use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(out)) throw IllegalStateException("cannot unpack the bundled addon")
        out.parentFile!!.listFiles { _, name -> name.startsWith("bundled-") && name != out.name }?.forEach {
            it.setWritable(true)
            it.delete()
        }
        return out
    }

    // ------------------------------------------------------------------ install / remove

    /** Stores a verified download (called by [AddonUpdater]). Does not load it. */
    @Synchronized
    internal fun storeDownload(id: String, jar: ByteArray, metaJson: String) {
        val d = dir(id)
        val tmp = File(d.parentFile, ".$id.tmp")
        JellyfinSubtitlesPlugin.deleteTree(tmp)
        if (!tmp.mkdirs()) throw IllegalStateException("cannot write the addon folder")
        File(tmp, "addon.jar").writeBytes(jar)
        File(tmp, "meta.json").writeBytes(metaJson.toByteArray(StandardCharsets.UTF_8))
        // replace only our two files: the bundled copies stay out of the way
        d.mkdirs()
        File(d, "addon.jar").setWritable(true)
        File(d, "addon.jar").delete()
        File(d, "meta.json").delete()
        if (!File(tmp, "addon.jar").renameTo(File(d, "addon.jar")) || !File(tmp, "meta.json").renameTo(File(d, "meta.json"))) {
            throw IllegalStateException("cannot finish the addon install")
        }
        JellyfinSubtitlesPlugin.deleteTree(tmp)
        prefs().edit().putBoolean("removed_$id", false).apply()
    }

    /** Installs the bundled copy again after a removal (or when nothing was ever installed). */
    @Synchronized
    fun clearRemoved(id: String) = prefs().edit().putBoolean("removed_$id", false).apply()

    /** Stops the addon and forgets it until it is installed again. Its settings are kept. */
    @Synchronized
    fun remove(id: String) {
        val a = loaded.remove(id)
        loadedVersion.remove(id)
        try {
            a?.stop()
        } catch (_: Throwable) {
        }
        dir(id).listFiles()?.forEach {
            it.setWritable(true)
            it.delete()
        }
        prefs().edit().putBoolean("removed_$id", true).apply()
    }

    companion object {
        private const val TAG = "AddonManager"
        const val STREMIO = "stremio-bridge"
        private const val PREFS = "addon_manager"
        private val VERSION = Regex("\\d+(\\.\\d+){1,3}")

        @Volatile private var instance: AddonManager? = null

        @JvmStatic
        @Synchronized
        fun get(c: Context): AddonManager = instance ?: AddonManager(c.applicationContext).also { instance = it }
    }
}
