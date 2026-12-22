package com.medram.aurelserver

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.DeviceName
import com.medram.aurelserver.services.MediaServiceManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID

/**
 * Anonymous, aggregate usage statistics used to improve the app (how many installs are active now, which versions
 * and devices are in use, which services are used). Sends only: a random install id (not linked to the user, the
 * device or any account), app version, Android version and patch level, CPU ABI and cores, the phone's brand, model
 * code and marketing name, memory and storage size, screen size, UI language, theme, and which services are
 * installed or running, the Stremio addon's version, whether Trakt is connected, and the names of the players that
 * watched from the app in the last day (the addon, Jellyfin apps, known video players on the phone). Never sends titles, file names, addresses, tokens, API keys, serial numbers, advertising
 * ids or anything from the library.
 * The server does not store IP addresses (only the country Cloudflare derives from the connection).
 */
object AppStats {

    /** Base URL of the stats worker (see /stats-worker). */
    private const val ENDPOINT = "https://aurel-stats.medram.win/p"
    private const val PREFS = "app_stats"
    private const val INTERVAL_MS = 5 * 60 * 1000L

    @Volatile
    private var started = false

    /** Read once: spawning `getprop` every five minutes would be wasteful and the value never changes. */
    private val marketName: String by lazy {
        try {
            val p = ProcessBuilder("getprop").redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            DeviceName.pick(DeviceName.parseProps(text), Build.MODEL)
        } catch (e: Throwable) { "" }
    }

    @Synchronized
    @JvmStatic
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val t = Thread({
            try { Thread.sleep(15000) } catch (ignored: InterruptedException) {}
            while (true) {
                try { send(app) } catch (ignored: Throwable) {}
                try { Thread.sleep(INTERVAL_MS) } catch (e: InterruptedException) { return@Thread }
            }
        }, "app-stats")
        t.isDaemon = true
        t.start()
    }

    private fun installId(c: Context): String {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var id = p.getString("id", null)
        if (id == null) {
            id = UUID.randomUUID().toString()
            p.edit().putString("id", id).apply()
        }
        return id
    }

    @Throws(Exception::class)
    private fun send(c: Context) {
        // Unit tests (Robolectric) must not count as installs.
        if (Build.FINGERPRINT == "robolectric" || Build.MODEL == "robolectric") return
        val o = JSONObject()
        o.put("id", installId(c))
        try {
            val pi = c.packageManager.getPackageInfo(c.packageName, 0)
            @Suppress("DEPRECATION")
            o.put("vc", if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong())
            o.put("vn", pi.versionName)
        } catch (ignored: Throwable) {}
        o.put("sdk", Build.VERSION.SDK_INT)
        o.put("abi", if (Build.SUPPORTED_ABIS.isNotEmpty()) Build.SUPPORTED_ABIS[0] else "")
        o.put("model", Build.MANUFACTURER + " " + Build.MODEL)
        o.put("lang", Locale.getDefault().language)
        o.put("brand", Build.BRAND)
        o.put("code", Build.MODEL)
        o.put("mname", marketName)
        o.put("dev", Build.DEVICE)
        o.put("rel", Build.VERSION.RELEASE)
        o.put("patch", Build.VERSION.SECURITY_PATCH ?: "")
        o.put("cores", Runtime.getRuntime().availableProcessors())
        try {
            val mi = ActivityManager.MemoryInfo()
            (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            o.put("ram", mi.totalMem / (1024 * 1024))
        } catch (ignored: Throwable) {}
        try {
            val st = StatFs(Environment.getDataDirectory().path)
            o.put("disk", st.totalBytes / (1024L * 1024 * 1024))
            o.put("dfree", st.availableBytes / (1024L * 1024 * 1024))
        } catch (ignored: Throwable) {}
        try {
            val dm = c.resources.displayMetrics
            o.put("scr", dm.widthPixels.toString() + "x" + dm.heightPixels)
            o.put("dpi", dm.densityDpi)
        } catch (ignored: Throwable) {}
        try { o.put("tv", c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) } catch (ignored: Throwable) {}
        try { o.put("theme", AppTheme.getLook(c).let { if (it >= 0) AppTheme.LOOKS[it].name else "Custom" } +
            " m" + AppTheme.getMode(c) + "n" + AppTheme.getNavStyle(c)) } catch (ignored: Throwable) {}
        val running = JSONArray()
        val installed = JSONArray()
        try {
            for (ms in MediaServiceManager.getInstance(c).allServices) {
                if (ms.state == ServiceState.RUNNING) running.put(ms.id)
                if (ms.isInstalled) installed.put(ms.id)
            }
        } catch (ignored: Throwable) {}
        o.put("svc", running)
        o.put("inst", installed)
        try {
            o.put("stremio", c.getSharedPreferences("stremio_bridge", Context.MODE_PRIVATE).getBoolean("enabled", false))
        } catch (ignored: Throwable) {}
        try {
            val (play, phone) = com.medram.aurelserver.services.PlaybackStats.poll(c)
            o.put("play", JSONArray(play))
            o.put("ext", JSONArray(phone))
        } catch (ignored: Throwable) {}
        try { o.put("addon", com.medram.aurelserver.services.AddonManager.get(c).installedVersion("stremio-bridge") ?: "") } catch (ignored: Throwable) {}
        try { o.put("trakt", com.medram.aurelserver.services.TraktApi.isConnected(c)) } catch (ignored: Throwable) {}

        val h = URL(ENDPOINT).openConnection() as HttpURLConnection
        h.connectTimeout = 8000
        h.readTimeout = 8000
        h.requestMethod = "POST"
        h.doOutput = true
        h.setRequestProperty("Content-Type", "application/json")
        try {
            h.outputStream.use { it.write(o.toString().toByteArray(Charsets.UTF_8)) }
            h.responseCode
        } finally {
            h.disconnect()
        }
    }
}
