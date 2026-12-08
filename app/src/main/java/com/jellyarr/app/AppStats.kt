package com.jellyarr.app

import android.content.Context
import android.os.Build
import com.jellyarr.app.model.ServiceState
import com.jellyarr.app.services.MediaServiceManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID

/**
 * Anonymous, aggregate usage statistics used to improve the app (how many installs are active now, which versions
 * and devices are in use, which services are used). Sends only: a random install id (not linked to the user, the
 * device or any account), app version, Android version, CPU ABI, device model, UI language and the list of
 * running services. Never sends titles, file names, addresses, tokens, API keys or anything from the library.
 * The server does not store IP addresses (only the country Cloudflare derives from the connection).
 */
object AppStats {

    /** Base URL of the stats worker (see /stats-worker). */
    private const val ENDPOINT = "https://jellyarr-stats.medram.win/p"
    private const val PREFS = "app_stats"
    private const val INTERVAL_MS = 5 * 60 * 1000L

    @Volatile
    private var started = false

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
        val running = JSONArray()
        try {
            for (ms in MediaServiceManager.getInstance(c).allServices) {
                if (ms.state == ServiceState.RUNNING) running.put(ms.id)
            }
        } catch (ignored: Throwable) {}
        o.put("svc", running)
        try {
            o.put("stremio", c.getSharedPreferences("stremio_bridge", Context.MODE_PRIVATE).getBoolean("enabled", false))
        } catch (ignored: Throwable) {}

        val h = URL(ENDPOINT).openConnection() as HttpURLConnection
        h.connectTimeout = 8000
        h.readTimeout = 8000
        h.requestMethod = "POST"
        h.doOutput = true
        h.setRequestProperty("Content-Type", "application/json")
        h.outputStream.use { it.write(o.toString().toByteArray(Charsets.UTF_8)) }
        h.responseCode
        h.disconnect()
    }
}
