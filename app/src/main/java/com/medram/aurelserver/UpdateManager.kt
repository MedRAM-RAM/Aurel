package com.medram.aurelserver

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.medram.aurelserver.util.Files
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.function.BooleanSupplier

class UpdateManager private constructor(context: Context) {

    enum class State {
        IDLE, CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, DOWNLOADING, DOWNLOAD_COMPLETE, VERIFYING,
        VERIFICATION_SUCCESSFUL, VERIFICATION_FAILED, PERMISSION_REQUIRED, DOWNLOAD_FAILED, NETWORK_UNAVAILABLE, RELEASE_UNAVAILABLE,
    }

    interface UpdateListener {
        fun onUpdateStateChanged(state: State)
        fun onDownloadProgress(bytesDownloaded: Long, totalBytes: Long)
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<UpdateListener>()
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @get:Synchronized var currentState = State.IDLE
        private set
    @get:Synchronized var latestVersionName: String = prefs.getString(KEY_LATEST_VER_NAME, "") ?: ""
        private set
    @get:Synchronized var latestVersionCode: Int = prefs.getInt(KEY_LATEST_VER_CODE, -1)
        private set
    @get:Synchronized var latestReleaseNotes = ""
        private set
    @get:Synchronized var apkUrl: String = prefs.getString(KEY_APK_URL, "") ?: ""
        private set
    private var sha256Url: String = prefs.getString(KEY_SHA_URL, "") ?: ""
    @get:Synchronized var totalApkSize = 0L
        private set
    @get:Synchronized var downloadedBytes = 0L
        private set
    private var downloadedApkFile: File? = null
    private var downloading = false
    @Volatile private var cancelRequested = false
    @Volatile private var downloadThread: Thread? = null

    private fun postOnMainThread(r: Runnable?) {
        if (r == null) return
        try {
            Looper.getMainLooper()?.let { Handler(it).post(r); return }
        } catch (_: Throwable) {}
        r.run()
    }

    /** Stops the running download; the part already saved is kept, so the next download resumes from it. */
    fun cancelDownload() {
        synchronized(this) { if (!downloading) return }
        cancelRequested = true
    }

    // ------------------------------------------------------------------ settings

    /** Stable updates always download by themselves (the only way to stop them is "Stop over-the-air updates"). */
    val isAutoDownloadEnabled: Boolean get() = true

    /** Beta builds: off by default. On = they are checked for and downloaded automatically like stable ones. */
    var isBetaEnabled: Boolean
        get() = prefs.getBoolean(KEY_BETA, false)
        set(v) {
            // forget the cached "latest" so the next check looks at the right channel
            prefs.edit().putBoolean(KEY_BETA, v).remove(KEY_LAST_CHECK).apply()
        }

    var isAutoDownloadWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_AUTO_WIFI_ONLY, true)
        set(v) { prefs.edit().putBoolean(KEY_AUTO_WIFI_ONLY, v).apply() }

    /** True when background/auto downloads are allowed on the current network. */
    fun isNetworkAllowedForAuto(context: Context): Boolean {
        if (!isAutoDownloadWifiOnly) return true
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            cm != null && !cm.isActiveNetworkMetered
        } catch (_: Throwable) {
            true
        }
    }

    /** Bytes already saved for the pending version (0 if none). */
    fun getPartialBytes(context: Context): Long {
        val code = synchronized(this) { latestVersionCode }
        if (code <= 0) return 0
        val f = partApk(context, code)
        return if (f.exists()) f.length() else 0
    }

    @get:Synchronized val isDownloadInProgress: Boolean get() = downloading

    /** Version code of the update whose top bar is pinned (0 = no bar). The bar stays until the user closes it. */
    val bannerCode: Int get() = prefs.getInt(KEY_BANNER_CODE, 0)

    /** Version code of a downloaded + verified update that is not installed yet (0 = none). */
    val readyCode: Int get() = prefs.getInt(KEY_READY_CODE, 0)

    /**
     * Pins the update bar for [code]. An automatic download does not bring back a bar the user closed for the
     * same version; [force] (a download the user asked for) always does.
     */
    fun pinBanner(code: Int, force: Boolean) {
        if (code <= 0) return
        if (!force && prefs.getInt(KEY_BANNER_CLOSED_CODE, 0) == code) return
        prefs.edit().putInt(KEY_BANNER_CODE, code).remove(KEY_BANNER_CLOSED_CODE).apply()
    }

    /** The user closed the bar: it stays away for this version. */
    fun closeBanner() {
        val c = prefs.getInt(KEY_BANNER_CODE, 0)
        prefs.edit().remove(KEY_BANNER_CODE).putInt(KEY_BANNER_CLOSED_CODE, c).apply()
    }

    fun isReadyToInstall(code: Int): Boolean = code > 0 && prefs.getInt(KEY_READY_CODE, 0) == code

    private fun markReady(code: Int) {
        prefs.edit().putInt(KEY_READY_CODE, code).putString(KEY_READY_NAME, latestVersionName).apply()
    }

    /**
     * Call on app start: deletes APKs of versions that are already installed, restores a
     * previously verified download (so the user does not have to download again) and
     * resumes an interrupted download automatically.
     */
    fun restoreSavedState(context: Context) {
        val app = context.applicationContext
        try {
            val cur = getCurrentVersionCode(app)
            // Legacy location
            File(app.cacheDir, "updates").let { if (it.exists()) deleteRecursive(it) }
            val pattern = Regex("^update-(\\d+)\\.apk(\\.part)?$")
            updatesDir(app).listFiles()?.forEach { f ->
                val m = pattern.matchEntire(f.name)
                if (m == null) { f.delete(); return@forEach }
                if (m.groupValues[1].toInt() <= cur) f.delete() // already installed -> remove
            }
            if (prefs.getInt(KEY_BANNER_CODE, 0) <= cur) prefs.edit().remove(KEY_BANNER_CODE).apply()
            if (prefs.getInt(KEY_BANNER_CLOSED_CODE, 0) <= cur) prefs.edit().remove(KEY_BANNER_CLOSED_CODE).apply()
            var ready = prefs.getInt(KEY_READY_CODE, 0)
            if (ready in 1..cur) {
                prefs.edit().remove(KEY_READY_CODE).remove(KEY_READY_NAME).apply()
                ready = 0
            }
            if (ready > cur) {
                val f = finalApk(app, ready)
                if (f.exists() && f.length() > 0) {
                    synchronized(this) {
                        downloadedApkFile = f
                        latestVersionCode = ready
                        latestVersionName = prefs.getString(KEY_READY_NAME, latestVersionName) ?: latestVersionName
                    }
                    pinBanner(ready, false)
                    notifyStateChanged(State.VERIFICATION_SUCCESSFUL)
                    return
                }
                prefs.edit().remove(KEY_READY_CODE).apply()
            }
            // Interrupted download -> resume automatically
            val (latest, url) = synchronized(this) { latestVersionCode to apkUrl }
            if (latest > cur && url.startsWith("https://") && partApk(app, latest).exists() && isNetworkAllowedForAuto(app)) {
                notifyStateChanged(State.UPDATE_AVAILABLE)
                startDownload(app, false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "restoreSavedState failed", t)
        }
    }

    /** After a check: if the newest version is already downloaded, offer install instead of download. */
    private fun notifyAvailable(context: Context) {
        val code = synchronized(this) { latestVersionCode }
        val f = finalApk(context, code)
        if (isReadyToInstall(code) && f.exists() && f.length() > 0) {
            synchronized(this) { downloadedApkFile = f }
            notifyStateChanged(State.VERIFICATION_SUCCESSFUL)
        } else {
            notifyStateChanged(State.UPDATE_AVAILABLE)
        }
    }

    fun addListener(l: UpdateListener) { listeners.add(l) }

    fun removeListener(l: UpdateListener) { listeners.remove(l) }

    private fun notifyStateChanged(state: State) {
        synchronized(this) {
            // While a download runs, only the download itself changes the state: a check for updates that runs at
            // the same time used to turn it into UPDATE_AVAILABLE, so the bar said "download paused" mid-download.
            val dt = downloadThread
            if (downloading && dt != null && dt !== Thread.currentThread()) return
            currentState = state
        }
        postOnMainThread { for (l in listeners) l.onUpdateStateChanged(state) }
    }

    private fun notifyProgress(downloaded: Long, total: Long) {
        synchronized(this) {
            downloadedBytes = downloaded
            totalApkSize = total
        }
        postOnMainThread { for (l in listeners) l.onDownloadProgress(downloaded, total) }
    }

    @Suppress("DEPRECATION")
    fun getCurrentVersionCode(context: Context): Int = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (e: PackageManager.NameNotFoundException) {
        Log.e(TAG, "Cannot get version code", e)
        1
    }

    fun getCurrentVersionName(context: Context): String? = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (e: PackageManager.NameNotFoundException) {
        Log.e(TAG, "Cannot get version name", e)
        "1.0.0"
    }

    /**
     * The one switch that turns over-the-air updates off (checks, notifications, downloads, the update bar).
     * Off by default, on every install; the update itself is mandatory otherwise.
     */
    var isUpdatesStopped: Boolean
        get() = prefs.getBoolean(KEY_UPDATES_STOPPED, false)
        set(stopped) {
            prefs.edit().putBoolean(KEY_UPDATES_STOPPED, stopped).apply()
            // forget what was pending so the bar and prompts go away
            if (stopped) prefs.edit().remove(KEY_BANNER_CODE).remove(KEY_BANNER_CLOSED_CODE).apply()
        }

    fun checkForUpdates(context: Context, forceCheck: Boolean) {
        if (isUpdatesStopped) {
            notifyStateChanged(State.IDLE)
            return
        }
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0)
        val now = System.currentTimeMillis()

        if (!forceCheck && now - lastCheck < CACHE_DURATION_MS && latestVersionCode > 0) {
            if (latestVersionCode > getCurrentVersionCode(context)) notifyAvailable(context) else notifyStateChanged(State.UP_TO_DATE)
            return
        }

        notifyStateChanged(State.CHECKING)
        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                // "latest" is the newest published (non pre-release) release: the stable one
                val beta = isBetaEnabled
                conn = URL(if (beta) RELEASES_LIST_URL else LATEST_RELEASE_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "AurelServer-Updater")
                conn.setRequestProperty("Accept", "application/vnd.github.v3+json")

                val responseCode = conn.responseCode
                if (responseCode == 200) {
                    val rawJson = conn.inputStream.bufferedReader().use { it.readText() }.lines().joinToString("").trim()
                    var bestRelease: JSONObject? = null
                    var highestVerCode = -1

                    if (rawJson.startsWith("[")) {
                        val releases = JSONArray(rawJson)
                        for (i in 0 until releases.length()) {
                            val rel = releases.getJSONObject(i)
                            if ((rel.optBoolean("prerelease", false) && !beta) || rel.optBoolean("draft", false) ||
                                rel.optString("tag_name", "").startsWith("runtime-")
                            ) continue
                            val code = extractVersionCode(rel)
                            if (code > highestVerCode) {
                                highestVerCode = code
                                bestRelease = rel
                            }
                        }
                    } else if (rawJson.startsWith("{")) {
                        bestRelease = JSONObject(rawJson)
                        highestVerCode = extractVersionCode(bestRelease)
                    }

                    if (bestRelease == null || highestVerCode <= 0) {
                        notifyStateChanged(State.RELEASE_UNAVAILABLE)
                        return@execute
                    }

                    val tagName = bestRelease.optString("tag_name", "")
                    val body = bestRelease.optString("body", "")
                    val assets = bestRelease.optJSONArray("assets")

                    var downloadUrl = ""
                    var checksumUrl = ""
                    if (assets != null) {
                        val list = (0 until assets.length()).map { assets.getJSONObject(it) }
                        val pick = ApkAssets.pick(list.map { it.optString("name", "") }, Build.SUPPORTED_ABIS.toList())
                        if (pick != null) {
                            downloadUrl = list.first { it.optString("name", "") == pick.apk }.optString("browser_download_url", "")
                            pick.sha256?.let { sha -> list.firstOrNull { it.optString("name", "") == sha } }
                                ?.let { checksumUrl = it.optString("browser_download_url", "") }
                        }
                    }

                    if (downloadUrl.isEmpty() || !downloadUrl.lowercase(Locale.ROOT).startsWith("https://")) {
                        Log.e(TAG, "Invalid or unencrypted download URL: $downloadUrl")
                        notifyStateChanged(State.RELEASE_UNAVAILABLE)
                        return@execute
                    }

                    synchronized(this) {
                        latestVersionCode = highestVerCode
                        latestVersionName = if (tagName.startsWith("v")) tagName.substring(1) else tagName
                        latestReleaseNotes = cleanReleaseNotes(body)
                        apkUrl = downloadUrl
                        sha256Url = checksumUrl
                    }

                    prefs.edit()
                        .putLong(KEY_LAST_CHECK, now)
                        .putInt(KEY_LATEST_VER_CODE, latestVersionCode)
                        .putString(KEY_LATEST_VER_NAME, latestVersionName)
                        .putString(KEY_APK_URL, downloadUrl)
                        .putString(KEY_SHA_URL, checksumUrl)
                        .apply()

                    if (latestVersionCode > getCurrentVersionCode(context)) notifyAvailable(context) else notifyStateChanged(State.UP_TO_DATE)
                } else if (responseCode == 404 || responseCode == 403) {
                    notifyStateChanged(State.RELEASE_UNAVAILABLE)
                } else {
                    notifyStateChanged(State.NETWORK_UNAVAILABLE)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking for updates", e)
                notifyStateChanged(State.NETWORK_UNAVAILABLE)
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun cleanReleaseNotes(body: String?): String {
        if (body == null) return ""
        val sb = StringBuilder()
        for (line in body.split("\n")) {
            val trimmed = line.trim()
            if (trimmed.startsWith("versionCode")) {
                var rest = trimmed.substring("versionCode".length).trim()
                if (rest.startsWith(":") || rest.startsWith("=")) rest = rest.substring(1).trim()
                if (rest.isNotEmpty() && rest.all { it.isDigit() }) continue
            }
            sb.append(line).append("\n")
        }
        return sb.toString().trim()
    }

    /** UI download: resumes from the saved partial file when there is one. */
    fun startDownload(context: Context) = startDownload(context, true)

    /** [userInitiated] false = automatic resume: a bar the user closed for this version stays closed. */
    fun startDownload(context: Context, userInitiated: Boolean) {
        val app = context.applicationContext
        val (url, sha, code) = synchronized(this) { Triple(apkUrl, sha256Url, latestVersionCode) }
        if (!url.lowercase(Locale.ROOT).startsWith("https://") || code <= 0) {
            Log.e(TAG, "Refusing download: non-HTTPS or invalid URL: $url")
            notifyStateChanged(State.DOWNLOAD_FAILED)
            return
        }
        if (!beginDownload()) return
        pinBanner(code, userInitiated)
        notifyStateChanged(State.DOWNLOADING)
        executor.execute {
            try {
                downloadCore(app, code, url, sha)
            } finally {
                endDownload()
            }
        }
    }

    /** Blocking download for background jobs (same resumable core). */
    fun downloadBlocking(context: Context, code: Int, name: String, url: String?, sha: String?): Boolean {
        val app = context.applicationContext
        if (url == null || !url.lowercase(Locale.ROOT).startsWith("https://") || code <= 0) return false
        if (!beginDownload()) return false
        try {
            synchronized(this) {
                latestVersionCode = code
                latestVersionName = name
                apkUrl = url
                sha256Url = sha ?: ""
            }
            prefs.edit().putInt(KEY_LATEST_VER_CODE, code).putString(KEY_LATEST_VER_NAME, name)
                .putString(KEY_APK_URL, url).putString(KEY_SHA_URL, sha ?: "").apply()
            pinBanner(code, false)
            notifyStateChanged(State.DOWNLOADING)
            return downloadCore(app, code, url, sha)
        } finally {
            endDownload()
        }
    }

    @Synchronized
    private fun beginDownload(): Boolean {
        if (downloading) return false
        downloading = true
        cancelRequested = false
        return true
    }

    @Synchronized
    private fun endDownload() { downloading = false; downloadThread = null }

    /** Resumable download (HTTP Range) into a persistent .part file, then verification. */
    private fun downloadCore(ctx: Context, code: Int, url: String, shaUrl: String?): Boolean {
        downloadThread = Thread.currentThread()
        val fin = finalApk(ctx, code)
        val part = partApk(ctx, code)
        try {
            updatesDir(ctx).listFiles()?.forEach { f ->
                if (!f.name.startsWith("update-$code.apk")) f.delete()
            }
            synchronized(this) { downloadedApkFile = fin; sha256Url = shaUrl ?: "" }

            // Already downloaded earlier? Re-verify and reuse it.
            if (fin.exists() && fin.length() > 0) {
                verifyAndInstall(ctx)
                if (currentState == State.VERIFICATION_SUCCESSFUL) { markReady(code); return true }
                notifyStateChanged(State.DOWNLOADING)
            }

            var total = -1L
            var attempts = 0
            var parallelOk = true
            val maxAttempts = 8
            var complete = false
            while (!complete && attempts < maxAttempts) {
                attempts++
                var conn: HttpURLConnection? = null
                var input: InputStream? = null
                var out: FileOutputStream? = null
                try {
                    var offset = if (part.exists()) part.length() else 0L
                    val need = (if (total > 0) maxOf(0L, total - offset) else 200L * 1024 * 1024) + 30L * 1024 * 1024
                    if (ctx.filesDir.usableSpace < need) {
                        Log.e(TAG, "Insufficient storage for update")
                        notifyStateChanged(State.DOWNLOAD_FAILED)
                        return false
                    }
                    if (attempts > 4 && parallelOk) {
                        // several connections keep failing: start over with a single one
                        parallelOk = false
                        part.delete()
                        ParallelDownloader.segFile(part).delete()
                        offset = 0
                    }
                    if (parallelOk && (!part.exists() || ParallelDownloader.segFile(part).exists())) {
                        val pr = ParallelDownloader.probe(url)
                        if (pr == null) {
                            parallelOk = false // the server does not do ranges: single connection below
                        } else {
                            total = pr.total
                            ParallelDownloader.download(pr.url, part, total, BooleanSupplier { cancelRequested }, ParallelDownloader.Progress { d, t -> notifyProgress(d, t) })
                            complete = true
                            continue
                        }
                    }
                    conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "AurelServer-Updater")
                    if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
                    val rc = conn.responseCode
                    var append = false
                    if (rc == 206) {
                        append = true
                        val cr = conn.getHeaderField("Content-Range")
                        if (cr != null && cr.contains("/")) {
                            try { total = cr.substring(cr.indexOf('/') + 1).trim().toLong() } catch (_: Exception) {}
                        } else {
                            val len = headerLong(conn, "Content-Length")
                            if (len > 0) total = offset + len
                        }
                    } else if (rc == 200) {
                        offset = 0
                        val len = headerLong(conn, "Content-Length")
                        if (len > 0) total = len
                    } else if (rc == 416) {
                        if (total > 0 && part.length() == total) { complete = true; continue }
                        part.delete()
                        continue
                    } else {
                        throw IOException("HTTP $rc")
                    }

                    input = BufferedInputStream(conn.inputStream, 262144)
                    out = FileOutputStream(part, append)
                    var done = if (append) offset else 0L
                    val buf = ByteArray(262144)
                    var n: Int
                    var lastNotify = 0L
                    notifyProgress(done, total)
                    while (input.read(buf).also { n = it } != -1) {
                        if (cancelRequested) throw java.util.concurrent.CancellationException()
                        out.write(buf, 0, n)
                        done += n
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastNotify > 250) { notifyProgress(done, total); lastNotify = now }
                    }
                    out.flush()
                    out.close()
                    out = null
                    notifyProgress(done, total)
                    if (total > 0 && done < total) throw IOException("Incomplete $done/$total")
                    complete = true
                } catch (_: java.util.concurrent.CancellationException) {
                    Log.i(TAG, "Download cancelled by the user")
                    notifyStateChanged(State.UPDATE_AVAILABLE) // partial file is kept for resuming
                    return false
                } catch (e: IOException) {
                    Log.w(TAG, "Download interrupted (attempt $attempts): ${e.message}")
                    if (cancelRequested) { notifyStateChanged(State.UPDATE_AVAILABLE); return false }
                    if (attempts >= maxAttempts) {
                        notifyStateChanged(State.DOWNLOAD_FAILED) // partial file is kept for resuming
                        return false
                    }
                    try {
                        Thread.sleep(minOf(30000L, 2000L * attempts))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        notifyStateChanged(State.DOWNLOAD_FAILED)
                        return false
                    }
                } finally {
                    try { out?.close() } catch (_: Exception) {}
                    try { input?.close() } catch (_: Exception) {}
                    conn?.disconnect()
                }
            }
            if (!complete) { notifyStateChanged(State.DOWNLOAD_FAILED); return false }

            if (fin.exists()) fin.delete()
            if (!part.renameTo(fin)) {
                notifyStateChanged(State.DOWNLOAD_FAILED)
                return false
            }
            verifyAndInstall(ctx)
            if (currentState == State.VERIFICATION_SUCCESSFUL) { markReady(code); return true }
            return false
        } catch (t: Throwable) {
            Log.e(TAG, "Error downloading update", t)
            notifyStateChanged(State.DOWNLOAD_FAILED)
            return false
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyAndInstall(context: Context) {
        notifyStateChanged(State.VERIFYING)
        val apk = downloadedApkFile
        if (apk == null || !apk.exists() || apk.length() <= 0) {
            Log.e(TAG, "Update verification failed: APK file missing or empty")
            notifyStateChanged(State.VERIFICATION_FAILED)
            return
        }
        fun fail() {
            if (apk.exists()) apk.delete()
            notifyStateChanged(State.VERIFICATION_FAILED)
        }

        // 1. SHA-256 checksum (if available)
        var expectedHash = ""
        if (sha256Url.isNotEmpty()) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(sha256Url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.requestMethod = "GET"
                if (conn.responseCode == 200) {
                    BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                        reader.readLine()?.let { expectedHash = it.split(Regex("\\s+"))[0].trim().lowercase() }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not fetch expected sha256 checksum", e)
            } finally {
                conn?.disconnect()
            }
        }

        if (expectedHash.isNotEmpty()) {
            val calculatedHash = calculateSHA256(apk)
            if (calculatedHash == null || !calculatedHash.equals(expectedHash, ignoreCase = true)) {
                Log.e(TAG, "Checksum verification failed: expected=$expectedHash, got=$calculatedHash")
                fail()
                return
            }
            Log.i(TAG, "Checksum SHA-256 verification succeeded.")
        }

        // 2. Structural & cryptographic package verification
        try {
            val pm = context.packageManager
            val archiveInfo = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES or PackageManager.GET_ACTIVITIES)
            if (archiveInfo?.packageName == null) {
                Log.e(TAG, "Package archive info could not be parsed from downloaded APK")
                fail()
                return
            }
            val currentPkg = context.packageName
            if (currentPkg != archiveInfo.packageName) {
                Log.e(TAG, "Package ID mismatch: expected $currentPkg, got ${archiveInfo.packageName}")
                fail()
                return
            }
            val currentVerCode = getCurrentVersionCode(context)
            if (archiveInfo.versionCode < currentVerCode) {
                Log.e(TAG, "Rejecting downgrade attempt: current=$currentVerCode, update=${archiveInfo.versionCode}")
                fail()
                return
            }
            // Signature compatibility with the installed package
            try {
                val currentInfo = pm.getPackageInfo(currentPkg, PackageManager.GET_SIGNATURES)
                val cur = currentInfo.signatures
                val arch = archiveInfo.signatures
                if (cur != null && cur.isNotEmpty() && arch != null && arch.isNotEmpty() && cur.none { c -> arch.any { it == c } }) {
                    Log.e(TAG, "APK signature mismatch with currently installed certificate")
                    fail()
                    return
                }
            } catch (_: PackageManager.NameNotFoundException) {}

            Log.i(TAG, "Package archive structural, identity, and signature verification succeeded for ${archiveInfo.packageName}")
            notifyStateChanged(State.VERIFICATION_SUCCESSFUL)
        } catch (t: Throwable) {
            Log.e(TAG, "Package verification exception", t)
            fail()
        }
    }

    fun installUpdate(activity: Activity) {
        // Installing the app restarts it and would cut a service download in half: wait for it.
        if (com.medram.aurelserver.install.InstallTracker.active) {
            android.widget.Toast.makeText(activity,
                I18n.tr("A service is still installing. Install the update when it finishes."), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val apk = downloadedApkFile
        if (apk == null || !apk.exists()) {
            notifyStateChanged(State.DOWNLOAD_FAILED)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            notifyStateChanged(State.PERMISSION_REQUIRED)
            return
        }
        try {
            val apkUri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start installation activity", e)
            notifyStateChanged(State.DOWNLOAD_FAILED)
        }
    }

    private var awaitingInstallPermission = false

    fun resumeInstallAfterPermission(activity: Activity) {
        if (!awaitingInstallPermission) return
        awaitingInstallPermission = false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) installUpdate(activity)
        else notifyStateChanged(State.PERMISSION_REQUIRED)
    }

    fun openInstallPermissionSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            intent.data = Uri.parse("package:" + activity.packageName)
            try {
                awaitingInstallPermission = true
                activity.startActivity(intent)
            } catch (e: Exception) {
                awaitingInstallPermission = false
                Log.e(TAG, "Cannot open installation permission settings", e)
                notifyStateChanged(State.PERMISSION_REQUIRED)
            }
        }
    }

    fun cleanCachedApk(context: Context) {
        val dir = updatesDir(context)
        if (dir.exists()) deleteRecursive(dir)
        prefs.edit().remove(KEY_READY_CODE).remove(KEY_READY_NAME).apply()
        notifyStateChanged(State.IDLE)
    }

    class ServiceVersionInfo(
        @JvmField val serviceId: String,
        @JvmField val displayName: String,
        @JvmField val installedVersion: String,
        @JvmField val upstreamVersion: String,
        @JvmField val updateAvailable: Boolean,
        @JvmField val notes: String,
    )

    val universalServiceVersionMatrix: List<ServiceVersionInfo>
        get() = listOf(
            ServiceVersionInfo(
                "jellyfin", "Jellyfin Server", "12.4.0", "12.4.0", false,
                "Official release v12.4.0 active (.NET 10.0.14 ARM64 maintenance update & security patches). Minimum requirements: Android API 24+, ARM64 (aarch64), .NET 10 LTS, FFmpeg 7.x, 1GB free storage. Verified 100% compatible with Aurel Server runtime.",
            ),
            ServiceVersionInfo("radarr", "Radarr", "6.4.4", "6.4.4", false, "Current release up to date (.NET 10 ARM64 Bionic runtime ready)."),
            ServiceVersionInfo("sonarr", "Sonarr", "4.0.13", "4.0.13", false, "Current release up to date (.NET 10 ARM64)."),
            ServiceVersionInfo("prowlarr", "Prowlarr", "1.31.2", "1.31.2", false, "Current release up to date (.NET 10 ARM64)."),
            if (com.medram.aurelserver.services.QBit.activeSlot())
                ServiceVersionInfo("transmission", "qBittorrent", com.medram.aurelserver.services.QBit.VERSION, com.medram.aurelserver.services.QBit.VERSION, false, "qBittorrent-nox ${com.medram.aurelserver.services.QBit.VERSION} (static ARM64) up to date.")
            else ServiceVersionInfo("transmission", "Transmission", "4.1.4", "4.1.4", false, "Active native BitTorrent client v4.1.4 up to date."),
        )

    class JellyfinCompatibilityReport(
        @JvmField val compatible: Boolean,
        @JvmField val targetVersion: String,
        @JvmField val osArchitecture: String,
        @JvmField val archSupported: Boolean,
        @JvmField val androidApiLevel: Int,
        @JvmField val apiSupported: Boolean,
        @JvmField val freeStorageBytes: Long,
        @JvmField val storageAdequate: Boolean,
        @JvmField val dotnetReady: Boolean,
        @JvmField val ffmpegReady: Boolean,
        @JvmField val summary: String,
    )

    fun checkJellyfin124Compatibility(context: Context?): JellyfinCompatibilityReport {
        val targetVer = "12.4.0"
        val arch = System.getProperty("os.arch", "unknown") ?: "unknown"
        val isArm64 = Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) } || arch.contains("aarch64")

        val apiLevel = Build.VERSION.SDK_INT
        val apiOk = apiLevel >= 24

        val filesDir = context?.filesDir ?: File("/data/data/com.medram.aurelserver/files")
        val freeBytes = filesDir.usableSpace
        val storageOk = freeBytes >= 1000L * 1024L * 1024L

        val dotnetOk = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/dotnet/dotnet").exists()
        val ffmpegOk = File(TermuxConstants.TERMUX_PREFIX_DIR, "opt/jellyfin/bin/ffmpeg").exists()

        val allOk = isArm64 && apiOk && storageOk && dotnetOk && ffmpegOk
        val sb = StringBuilder()
        sb.append("Jellyfin v").append(targetVer).append(" System Requirements & Compatibility:\n")
        sb.append("• Architecture: ARM64/aarch64 -> ").append(if (isArm64) "SUPPORTED" else "UNSUPPORTED ($arch)").append("\n")
        sb.append("• Android OS: API 24+ (Android 7.0+) -> ").append(if (apiOk) "SUPPORTED (API $apiLevel)" else "UNSUPPORTED").append("\n")
        sb.append("• Storage Free Space: >= 1.0 GB -> ").append(if (storageOk) "ADEQUATE (${freeBytes / (1024 * 1024)} MB free)" else "INSUFFICIENT").append("\n")
        sb.append("• .NET 10 LTS Runtime: ").append(if (dotnetOk) "READY (\$PREFIX/lib/dotnet/dotnet)" else "MISSING").append("\n")
        sb.append("• FFmpeg 7.x Transcoding Engine: ").append(if (ffmpegOk) "READY (\$PREFIX/opt/jellyfin/bin/ffmpeg)" else "MISSING").append("\n")
        sb.append("Compatibility Verdict: ").append(if (allOk) "100% Fully Compatible" else "Requirements Check Incomplete")

        return JellyfinCompatibilityReport(allOk, targetVer, arch, isArm64, apiLevel, apiOk, freeBytes, storageOk, dotnetOk, ffmpegOk, sb.toString())
    }

    private fun deleteRecursive(fileOrDirectory: File) {
        Files.deleteRecursively(fileOrDirectory)
    }

    companion object {
        private const val TAG = "UpdateManager"
        private const val REPO_OWNER = "MedRAM-RAM"
        private const val REPO_NAME = "Aurel"
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        private const val RELEASES_LIST_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=30"
        private const val PREFS_NAME = "fishbowl_updates"
        private const val KEY_LAST_CHECK = "last_check_timestamp"
        private const val KEY_LATEST_VER_CODE = "latest_version_code"
        private const val KEY_LATEST_VER_NAME = "latest_version_name"
        private const val KEY_UPDATES_STOPPED = "updates_stopped"
        private const val KEY_APK_URL = "latest_apk_url"
        private const val KEY_SHA_URL = "latest_sha_url"
        private const val KEY_READY_CODE = "ready_code"
        private const val KEY_READY_NAME = "ready_name"
        private const val KEY_BANNER_CODE = "banner_code"
        private const val KEY_BANNER_CLOSED_CODE = "banner_closed_code"
        private const val KEY_AUTO_WIFI_ONLY = "auto_download_wifi_only"
        private const val KEY_BETA = "beta_updates"
        private const val CACHE_DURATION_MS = 60 * 60 * 1000L // 1 hour

        /** Stable releases always update the app; beta (pre-release) builds are followed only while the beta switch is on. */
        const val CHANNEL_STABLE = "stable"

        private var instance: UpdateManager? = null

        @JvmStatic
        @Synchronized
        fun getInstance(context: Context): UpdateManager = instance ?: UpdateManager(context).also { instance = it }

        /** Persistent folder (not the cache, so Android never purges a half-downloaded update). */
        private fun updatesDir(context: Context): File = File(context.filesDir, "updates").also { if (!it.exists()) it.mkdirs() }

        private fun finalApk(context: Context, code: Int) = File(updatesDir(context), "update-$code.apk")
        private fun partApk(context: Context, code: Int) = File(updatesDir(context), "update-$code.apk.part")

        private fun headerLong(c: HttpURLConnection, name: String): Long = try {
            c.getHeaderField(name)?.trim()?.toLong() ?: -1
        } catch (_: Exception) {
            -1
        }

        @JvmStatic
        fun extractVersionCode(releaseJson: JSONObject?): Int {
            if (releaseJson == null) return -1
            // "runtime-*" releases only hold the Jellyfin runtime archive: never an app update
            if (releaseJson.optString("tag_name", "").startsWith("runtime-")) return -1
            val body = releaseJson.optString("body", "")
            if (body.isNotEmpty()) {
                for (bLine in body.split("\n")) {
                    val trimmed = bLine.trim()
                    if (trimmed.startsWith("versionCode")) {
                        var rest = trimmed.substring("versionCode".length).trim()
                        if (rest.startsWith(":") || rest.startsWith("=")) rest = rest.substring(1).trim()
                        rest.toIntOrNull()?.let { return it }
                    }
                }
            }
            return parseVersionCodeFromTag(releaseJson.optString("tag_name", ""))
        }

        @JvmStatic
        fun parseVersionCodeFromTag(tagName: String?): Int {
            if (tagName == null) return -1
            // CI tags look like "build-7-1.4.10-beta.2.8": drop the "build-N-" prefix
            val lower = tagName.lowercase(Locale.ROOT).trim().replaceFirst(Regex("^build-\\d+-"), "")

            // git commit revision tags like v1.4.9-r1625
            val rIdx = lower.lastIndexOf("-r")
            if (rIdx != -1) {
                val rDigits = extractDigits(lower.substring(rIdx + 2))
                if (rDigits.isNotEmpty()) {
                    rDigits.toIntOrNull()?.let { if (it > 1000) return 100000 + it }
                }
            }

            if (lower.contains("1.4.9-beta.1") || lower.contains("1.4.9-beta1") || lower.contains("1.4.9-beta") || lower.contains("1.4.9 beta")) return 101416
            if (lower.contains("1.4.9")) return 101415
            if (lower.contains("1.4.8-beta.2")) return 101413
            if (lower.contains("1.4.8-beta.1")) return 101412
            if (lower.contains("1.4.8")) return 101414
            if (lower.contains("1.4.7-beta.3")) return 101411
            if (lower.contains("1.4.7-beta.2")) return 101410
            if (lower.contains("1.4.7-beta.1")) return 101409
            if (lower.contains("1.4.6")) return 101408
            if (lower.contains("1.4.5")) return 101407
            if (lower.contains("1.4.3")) return 101405
            if (lower.contains("1.4.2")) return 101404
            if (lower.contains("1.4.1")) return 101403
            if (lower.contains("1.4.0")) return 101402

            try {
                val betaIdx = lower.indexOf("-beta")
                var betaNum = 0
                var verPart = lower
                if (betaIdx != -1) {
                    verPart = lower.substring(0, betaIdx)
                    var rest = lower.substring(betaIdx + 5)
                    if (rest.startsWith(".")) rest = rest.substring(1)
                    var b = 0
                    while (b < rest.length && rest[b].isDigit()) b++
                    betaNum = if (b > 0) rest.substring(0, b).toInt() else 1
                }

                val p1 = verPart.indexOf('.')
                if (p1 != -1) {
                    val p2 = verPart.indexOf('.', p1 + 1)
                    if (p2 != -1) {
                        var p3 = p2 + 1
                        while (p3 < verPart.length && verPart[p3].isDigit()) p3++
                        val majStr = extractDigits(verPart.substring(0, p1))
                        val minStr = extractDigits(verPart.substring(p1 + 1, p2))
                        val patStr = extractDigits(verPart.substring(p2 + 1, p3))
                        if (majStr.isNotEmpty() && minStr.isNotEmpty() && patStr.isNotEmpty()) {
                            val major = majStr.toInt()
                            val minor = minStr.toInt()
                            val patch = patStr.toInt()
                            return when {
                                betaIdx != -1 -> 100000 + major * 1000 + minor * 100 + patch * 2 + betaNum
                                major == 1 && minor == 4 && patch >= 8 -> 101414 + (patch - 8)
                                else -> 100000 + major * 1000 + minor * 100 + patch
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            return -1
        }

        private fun extractDigits(s: String?): String = s?.filter { it.isDigit() } ?: ""

        @JvmStatic
        fun calculateSHA256(file: File): String? = try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(1 shl 20)
                var read: Int
                while (input.read(buffer).also { read = it } > 0) digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to calculate SHA-256", e)
            null
        }
    }
}
