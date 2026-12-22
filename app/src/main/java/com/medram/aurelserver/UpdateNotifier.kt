package com.medram.aurelserver

import com.medram.aurelserver.notifications.NotificationCenter
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import com.termux.R
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Background checks of the stable releases and the system notification for a new version. */
object UpdateNotifier {
    const val EXTRA_OPEN_UPDATE = "fishbowl_open_update"
    private const val NOTIF_CHANNEL_ID = "fishbowl_updates"
    private const val JOB_ID = 74021
    private const val RELEASES_URL = "https://api.github.com/repos/MedRAM-RAM/Aurel/releases?per_page=30"

    /** The newest release of one kind. */
    class Latest {
        @JvmField var code = -1
        @JvmField var name = ""
        @JvmField var notes = ""
        @JvmField var apkUrl = ""
        @JvmField var shaUrl = ""
        fun found(): Boolean = code > 0
    }

    class Result {
        @JvmField val stable = Latest()

        /** The newest pre-release (beta) build. */
        @JvmField val beta = Latest()
    }

    /** What the app follows: the stable release, or a newer beta build while the beta switch is on. */
    @JvmStatic
    fun pick(ctx: Context, r: Result): Latest =
        if (r.beta.found() && r.beta.code > r.stable.code && UpdateManager.getInstance(ctx).isBetaEnabled) r.beta else r.stable

    private fun p(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("fishbowl_update_notify", Context.MODE_PRIVATE)

    @JvmStatic fun intervalHours(c: Context): Int = p(c).getInt("interval_h", 12)

    @JvmStatic
    fun setIntervalHours(c: Context, h: Int) {
        p(c).edit().putInt("interval_h", h).apply()
        schedule(c)
    }

    @JvmStatic fun lastSeenVersion(c: Context): Int = p(c).getInt("last_seen_version", 0)

    @JvmStatic fun setLastSeenVersion(c: Context, v: Int) = p(c).edit().putInt("last_seen_version", v).apply()

    // ------------------------------------------------------------------ lookup

    /** Blocking network call: the newest stable (not pre-release, not draft) release. */
    @JvmStatic
    @Throws(Exception::class)
    fun fetchLatest(): Result {
        val conn = URL(RELEASES_URL).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "AurelServer-Updater")
            conn.setRequestProperty("Accept", "application/vnd.github.v3+json")
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            val r = Result()
            for (i in 0 until arr.length()) {
                val rel = arr.getJSONObject(i)
                if (rel.optBoolean("draft", false)) continue
                val code = UpdateManager.extractVersionCode(rel)
                if (code <= 0) continue
                val tag = rel.optString("tag_name", "").replaceFirst(Regex("^build-\\d+-"), "")
                val target = if (rel.optBoolean("prerelease", false)) r.beta else r.stable
                if (code > target.code) {
                    val (apk, sha) = pickAsset(rel.optJSONArray("assets"))
                    target.code = code
                    target.name = tag.removePrefix("v")
                    target.notes = cleanNotes(rel.optString("body", ""))
                    target.apkUrl = apk
                    target.shaUrl = sha
                }
            }
            return r
        } finally {
            conn.disconnect()
        }
    }

    /** (apkUrl, sha256Url) using the same preference order as UpdateManager. */
    private fun pickAsset(assets: JSONArray?): Pair<String, String> {
        if (assets == null) return "" to ""
        var apk = ""
        var apkName = ""
        var sha = ""
        try {
            var pass = 0
            while (pass < 3 && apk.isEmpty()) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name", "")
                    val ok = n.endsWith(".apk") && !n.contains("indices") && when (pass) {
                        0 -> n.contains("arm64")
                        1 -> n.endsWith("-universal.apk")
                        else -> n.startsWith("Fishbowl") || n.startsWith("Jellyarr") || n.startsWith("AurelServer")
                    }
                    if (ok) {
                        apk = a.optString("browser_download_url", "")
                        apkName = n
                        break
                    }
                }
                pass++
            }
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name", "") == "$apkName.sha256") {
                    sha = a.optString("browser_download_url", "")
                    break
                }
            }
        } catch (_: Exception) {
        }
        return apk to sha
    }

    private fun cleanNotes(body: String): String =
        body.split("\n").filterNot {
            val t = it.trim().lowercase(Locale.getDefault())
            t.startsWith("versioncode") || t.startsWith("sha256")
        }.joinToString("\n").trim()

    // ------------------------------------------------------------------ background work

    /** Called by the job: notify once for each newer stable version (nothing when updates are stopped). */
    internal fun runBackground(ctx: Context) {
        try {
            val um = UpdateManager.getInstance(ctx)
            if (um.isUpdatesStopped) return
            val r = fetchLatest()
            val cur = um.getCurrentVersionCode(ctx)
            um.restoreSavedState(ctx) // drops installed APKs, restores a finished download
            val sel = pick(ctx, r)
            if (um.isNetworkAllowedForAuto(ctx)) {
                if (sel.found() && sel.code > cur && sel.apkUrl.isNotEmpty() && !um.isReadyToInstall(sel.code)) {
                    if (um.downloadBlocking(ctx, sel.code, sel.name, sel.apkUrl, sel.shaUrl) && sel.code == r.stable.code) {
                        notifyUser(ctx, 7403, "Update downloaded", "Version ${sel.name} is ready to install.", null)
                    }
                }
            }
            val stable = r.stable
            if (stable.found() && stable.code > cur && p(ctx).getInt("notified_stable", 0) < stable.code) {
                val big = Notification.BigTextStyle().bigText("v${stable.name}\n${stable.notes}")
                if (notifyUser(ctx, 7401, "Aurel Server update available", "Version ${stable.name} is available. Tap to see what is new.", big)) {
                    p(ctx).edit().putInt("notified_stable", stable.code).apply()
                    NotificationCenter.post(ctx, NotificationCenter.UPDATE, "Update available", "v${stable.name}")
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** Posts a notification that opens the update dialog. False when it could not be shown. */
    private fun notifyUser(ctx: Context, id: Int, title: String, text: String, style: Notification.Style?): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            false
        } else {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm == null) false
            else {
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(NotificationChannel(NOTIF_CHANNEL_ID, I18n.tr("App updates"), NotificationManager.IMPORTANCE_DEFAULT))
                }
                val open = Intent(ctx, AurelActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_OPEN_UPDATE, true)
                val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                // Android 5-7 have no channels (the two-argument builder does not exist there).
                @Suppress("DEPRECATION")
                val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, NOTIF_CHANNEL_ID) else Notification.Builder(ctx))
                    .setSmallIcon(R.drawable.ic_aurel_logo)
                    .setContentTitle(I18n.tr(title))
                    .setContentText(I18n.tr(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(86_400_000L)
                if (style != null) b.setStyle(style)
                nm.notify(id, b.build())
                true
            }
        }
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ scheduling

    @JvmStatic
    fun schedule(c: Context) {
        try {
            val app = c.applicationContext
            val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (UpdateManager.getInstance(app).isUpdatesStopped) {
                js.cancel(JOB_ID)
                return
            }
            val interval = maxOf(1, intervalHours(app)) * 60L * 60L * 1000L
            // Scheduling again restarts the period; this runs on every app open, so only (re)schedule when the job is
            // missing or its interval changed, or someone who opens the app daily never gets a background check.
            val current = if (Build.VERSION.SDK_INT >= 24) js.getPendingJob(JOB_ID) else js.allPendingJobs.firstOrNull { it.id == JOB_ID }
            if (current != null && current.intervalMillis == interval) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(app, UpdateJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(interval)
                .setPersisted(true)
                .build()
            js.schedule(info)
        } catch (_: Throwable) {
        }
    }

    /** Periodic job entry point. */
    class UpdateJobService : JobService() {
        override fun onStartJob(params: JobParameters): Boolean {
            Thread({
                runBackground(applicationContext)
                jobFinished(params, false)
            }, "fishbowl-update-check").start()
            return true
        }

        override fun onStopJob(params: JobParameters): Boolean = true
    }
}
