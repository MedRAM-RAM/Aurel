package com.medram.aurelserver.services

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ui.ThemedAlert
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Messages from the owner shown once as a dialog, without an app update. The list is a small JSON file on the site:
 * `{"messages":[{"id":"x","ar":{"title":"","body":""},"en":{"title":"","body":""},"min":0,"max":0,"until":"2027-01-31","url":"https://..."}]}`.
 * `min` / `max` limit the app versions (versionCode, 0 = no limit), `until` is the last day (UTC), `url` adds an Open button.
 * The request carries no identifier. Each message id is shown once per install.
 */
object Announcements {
    /** Written from the stats dashboard, and the file on the site (the first release that had this feature read only that). */
    private val SOURCES = listOf(
        "https://aurel-stats.medram.win/announcements.json",
        "https://aurel.medram.win/announcements.json",
    )
    private const val PREFS = "announcements"
    private const val EVERY_MS = 60 * 1000L
    private const val MAX_BYTES = 256 * 1024

    class Message(val id: String, val title: String, val body: String, val url: String)

    /** The first message that applies to this install and has not been seen, or null. */
    fun pick(json: String, versionCode: Long, arabic: Boolean, seen: Set<String>, nowMs: Long): Message? {
        val list = (try { JSONObject(json).optJSONArray("messages") } catch (e: Throwable) { null }) ?: return null
        for (i in 0 until list.length()) {
            val m = list.optJSONObject(i) ?: continue
            val id = m.optString("id").take(80)
            if (id.isEmpty() || id in seen) continue
            val min = m.optLong("min", 0)
            val max = m.optLong("max", 0)
            if (versionCode < min || (max > 0 && versionCode > max)) continue
            if (expired(m.optString("until"), nowMs)) continue
            // The dashboard always sends both languages, the unwritten one with an empty body: use the other one then.
            val first = m.optJSONObject(if (arabic) "ar" else "en")
            val second = m.optJSONObject(if (arabic) "en" else "ar")
            val text = listOfNotNull(first, second).firstOrNull { it.optString("body").isNotBlank() } ?: continue
            val body = text.optString("body").take(1500)
            val link = m.optString("url")
            return Message(id, text.optString("title").take(120), body, if (link.startsWith("https://")) link else "")
        }
        return null
    }

    /** One list out of several sources: their messages in order, a broken or empty source is skipped. */
    fun merge(texts: List<String>): String {
        val all = org.json.JSONArray()
        for (t in texts) {
            val list = (try { JSONObject(t).optJSONArray("messages") } catch (e: Throwable) { null }) ?: continue
            for (i in 0 until list.length()) all.put(list.get(i))
        }
        return JSONObject().put("messages", all).toString()
    }

    private fun download(address: String): String? = try {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        try {
            if (c.responseCode != 200) null
            else c.inputStream.use { st ->
                val buf = ByteArray(MAX_BYTES)
                var n = 0
                while (n < MAX_BYTES) { val r = st.read(buf, n, MAX_BYTES - n); if (r < 0) break; n += r }
                String(buf, 0, n, Charsets.UTF_8)
            }
        } finally { c.disconnect() }
    } catch (e: Throwable) { null }

    private fun expired(until: String, nowMs: Long): Boolean {
        if (until.isBlank()) return false
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
            nowMs >= f.parse(until)!!.time + 24 * 60 * 60 * 1000L
        } catch (e: Throwable) { false }
    }

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Checks the list in the background (at most once a minute; the server file is cached for a minute too) and shows the first new message. */
    @JvmStatic
    fun check(activity: Activity) {
        val app = activity.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("last", 0) < EVERY_MS) return
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                val texts = SOURCES.mapNotNull { download(it) }
                if (texts.isEmpty()) return@Thread
                val text = merge(texts)
                p.edit().putLong("last", now).apply()
                @Suppress("DEPRECATION")
                val code = app.packageManager.getPackageInfo(app.packageName, 0).let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() }
                val seen = p.getStringSet("seen", emptySet()) ?: emptySet()
                val m = pick(text, code, I18n.isArabic(), seen, now) ?: return@Thread
                activity.runOnUiThread { show(activity, m) }
            } catch (ignored: Throwable) {
            } finally { running.set(false) }
        }, "announcements").start()
    }

    private fun show(activity: Activity, m: Message) {
        val p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Not shown (the activity went away, e.g. a theme switch): look again on the next start instead of losing it.
        if (activity.isFinishing || activity.isDestroyed) { p.edit().putLong("last", 0).apply(); return }
        val b = ThemedAlert(activity).setMessage(m.body)
        if (m.title.isNotBlank()) b.setTitle(m.title)
        b.setNegativeButton(I18n.tr("Close"), null)
        if (m.url.isNotEmpty()) {
            b.setPositiveButton(I18n.tr("Open")) { _, _ ->
                try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.url))) } catch (ignored: Throwable) {}
            }
        }
        val d = b.create()
        d.setOnShowListener {
            ThemedAlert.paint(d)
            p.edit().putStringSet("seen", (p.getStringSet("seen", emptySet()) ?: emptySet()) + m.id).apply()
        }
        d.show()
    }
}
