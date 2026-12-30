package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * The "Jellyarr Subtitles" plugin of Jellyfin (built from `jellyfin-plugin/` in CI and shipped as app assets).
 * It adds a subtitle provider to Jellyfin's own "Search for subtitles" that asks this app. The app installs it
 * into Jellyfin's plugins folder, keeps it up to date and removes it on request.
 */
object JellyfinSubtitlesPlugin {

    private const val TAG = "JellyfinSubsPlugin"
    private const val ASSET_DIR = "jellyfin-plugin"
    private const val DLL = "JellyarrSubtitles.dll"
    private const val META = "meta.json"
    private const val NAME = "Jellyarr Subtitles"
    private const val PREFS = "jellyfin_subtitles_plugin"
    private val VERSION = Regex("\\d+(\\.\\d+){1,3}")

    private fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the plugin is installed and updated automatically when Jellyfin starts (on by default). */
    @JvmStatic fun isAutoInstall(c: Context): Boolean = prefs(c).getBoolean("auto", true)

    @JvmStatic fun setAutoInstall(c: Context, on: Boolean) = prefs(c).edit().putBoolean("auto", on).apply()

    /** True after an install or removal until Jellyfin has been started again (it only reads plugins at start). */
    @JvmStatic fun isRestartPending(c: Context): Boolean = prefs(c).getBoolean("restart", false)

    private fun pluginsDir() = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/plugins")

    private fun configFile() = File(pluginsDir(), "configurations/$NAME.xml")

    /** Whether this build of the app carries the plugin (CI builds do; a plain local build does not). */
    @JvmStatic fun isBundled(c: Context): Boolean = bundledVersion(c) != null

    /**
     * Version the app can install: the newer of the copy inside the app and the one downloaded from the
     * aurel-addons releases ([AddonUpdater]); null when there is neither.
     */
    @JvmStatic
    fun bundledVersion(c: Context): String? {
        val a = assetVersion(c)
        val d = downloadedVersion(c)
        return when {
            a == null -> d
            d == null -> a
            compare(d, a) > 0 -> d
            else -> a
        }
    }

    /** Folder holding the plugin downloaded from the addons repository (DLL + meta.json). */
    @JvmStatic
    fun downloadedDir(c: Context): File = File(c.applicationContext.filesDir, "addons/jellyfin-subtitles")

    @JvmStatic
    fun downloadedVersion(c: Context): String? = try {
        val dir = downloadedDir(c)
        val meta = File(dir, META)
        if (!meta.isFile || !File(dir, DLL).isFile) null
        else JSONObject(meta.readText(StandardCharsets.UTF_8)).optString("version", "").takeIf { VERSION.matches(it) }
    } catch (_: Throwable) {
        null
    }

    /** Version of the plugin inside the app, or null when this build does not include it. */
    @JvmStatic
    fun assetVersion(c: Context): String? = try {
        val meta = readAsset(c, "$ASSET_DIR/$META")
        c.assets.open("$ASSET_DIR/$DLL").close()
        JSONObject(meta).optString("version", "").takeIf { VERSION.matches(it) }
    } catch (_: Throwable) {
        null
    }

    /** Version of the plugin installed in Jellyfin, or null when none is. */
    @JvmStatic
    fun installedVersion(): String? {
        val dirs = pluginsDir().listFiles() ?: return null
        var best: String? = null
        for (d in dirs) {
            val n = d.name
            if (d.isDirectory && n.startsWith(NAME + "_") && File(d, DLL).isFile) {
                val v = n.substring(NAME.length + 1)
                if (best == null || compare(v, best) > 0) best = v
            }
        }
        return best
    }

    @JvmStatic
    fun compare(a: String, b: String): Int {
        val x = a.split(".")
        val y = b.split(".")
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i)?.toIntOrNull() ?: 0
            val q = y.getOrNull(i)?.toIntOrNull() ?: 0
            if (p != q) return p.compareTo(q)
        }
        return 0
    }

    /**
     * Copies the bundled plugin into Jellyfin's plugins folder (replacing any other version of it).
     * @return null on success, or a short reason
     */
    @JvmStatic
    @Synchronized
    fun install(c: Context): String? {
        val version = bundledVersion(c) ?: return "This build does not include the Jellyfin plugin."
        return try {
            val plugins = pluginsDir()
            if (!plugins.exists() && !plugins.mkdirs()) return "Could not create Jellyfin's plugins folder."
            val target = File(plugins, "${NAME}_$version")
            val tmp = File(plugins, ".${NAME}_$version.tmp")
            deleteTree(tmp)
            if (!tmp.mkdirs()) return "Could not write to Jellyfin's plugins folder."
            if (version == downloadedVersion(c)) {
                File(downloadedDir(c), DLL).copyTo(File(tmp, DLL), true)
                File(downloadedDir(c), META).copyTo(File(tmp, META), true)
            } else {
                copyAsset(c, "$ASSET_DIR/$DLL", File(tmp, DLL))
                copyAsset(c, "$ASSET_DIR/$META", File(tmp, META))
            }
            removeVersions() // every installed version, including this one
            if (!tmp.renameTo(target)) {
                deleteTree(tmp)
                return "Could not finish the install."
            }
            prefs(c).edit().putBoolean("restart", true).apply()
            Log.i(TAG, "installed $NAME $version")
            null
        } catch (t: Throwable) {
            Log.w(TAG, "install failed: ${t.message}")
            "The plugin could not be installed. Check the internet, then try again."
        }
    }

    /** Removes the plugin and its settings from Jellyfin and stops installing it automatically. */
    @JvmStatic
    @Synchronized
    fun remove(c: Context): String? = try {
        removeVersions()
        configFile().delete()
        prefs(c).edit().putBoolean("auto", false).putBoolean("restart", true).apply()
        null
    } catch (t: Throwable) {
        Log.w(TAG, "remove failed: ${t.message}")
        "The plugin could not be removed. Try again."
    }

    private fun removeVersions() {
        pluginsDir().listFiles()?.forEach { d ->
            if (d.isDirectory && d.name.startsWith(NAME + "_")) deleteTree(d)
        }
    }

    /**
     * Called before Jellyfin starts: installs the plugin, or brings it up to date, when automatic install is on.
     * Jellyfin reads its plugins at start, so this start already has it; the "restart needed" note is cleared.
     */
    @JvmStatic
    fun ensureInstalled(c: Context?) {
        try {
            if (c == null) return
            if (isAutoInstall(c) && isBundled(c)) {
                val have = installedVersion()
                val want = bundledVersion(c)!!
                if (have == null || compare(have, want) != 0) install(c)
            }
            prefs(c).edit().putBoolean("restart", false).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "ensureInstalled: ${t.message}")
        }
    }

    /**
     * What Jellyfin says about the plugin ("Active", "Malfunctioned", "NotSupported", ...), "NotLoaded" when it is
     * not in Jellyfin's list, or null when Jellyfin could not be asked. Blocking: call off the UI thread.
     */
    @JvmStatic
    fun loadedStatus(c: Context): String? = try {
        val token = JellyfinLibraryClient.getToken(c)
        val conn = URL("http://127.0.0.1:${Ports.jellyfin}/Plugins").openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 8000
        JellyfinLibraryClient.authorize(conn, token)
        conn.setRequestProperty("Accept", "application/json")
        if (conn.responseCode != 200) null
        else {
            val arr = JSONArray(conn.inputStream.use { String(readAll(it), StandardCharsets.UTF_8) })
            var status = "NotLoaded"
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                if (NAME == p.optString("Name")) {
                    status = p.optString("Status", "Active")
                    break
                }
            }
            status
        }
    } catch (_: Throwable) {
        null
    }

    // ------------------------------------------------------------------ files

    private fun readAsset(c: Context, path: String): String =
        c.assets.open(path).use { String(readAll(it), StandardCharsets.UTF_8) }

    @JvmStatic
    fun readAll(input: InputStream): ByteArray = input.readBytes()

    private fun copyAsset(c: Context, asset: String, to: File) {
        c.assets.open(asset).use { input -> to.outputStream().use { input.copyTo(it) } }
    }

    @JvmStatic
    fun deleteTree(f: File?) {
        if (f == null || !f.exists()) return
        f.deleteRecursively()
    }
}
