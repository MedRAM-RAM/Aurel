package com.medram.aurelserver.install

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.medram.aurelserver.ApkAssets
import com.medram.aurelserver.ParallelDownloader
import com.medram.aurelserver.UpdateManager
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.Widgets
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** Downloads the Aurel Player that is built for this device's own processor, checks it and hands it to the system installer. */
object PlayerInstall {
    private const val TAG = "PlayerInstall"
    private const val PAGE = "https://github.com/MedRAM-RAM/AurelPlayer/releases/latest"
    private const val LATEST = "https://api.github.com/repos/MedRAM-RAM/AurelPlayer/releases/latest"

    /** Without the file, the page of the player opens instead. */
    fun start(act: Activity) {
        val card = TaskProgressDialog.show(act, F.tf("Downloading {0}…", "Aurel Player"), F.tr("Looking for the version that fits this device…"))
        Thread({
            val apk = try {
                fetch(act, card)
            } catch (t: Throwable) {
                Log.w(TAG, "Aurel Player was not downloaded: " + t.javaClass.simpleName)
                null
            }
            card.dismiss()
            if (!card.isCancelled) act.runOnUiThread { if (!act.isFinishing) if (apk != null) install(act, apk) else openPage(act) }
        }, "player-download").start()
    }

    internal fun latest() = JSONObject(text(LATEST))

    private fun fetch(act: Activity, card: TaskProgressDialog): File {
        val assets = latest().getJSONArray("assets")
        val urls = (0 until assets.length()).map(assets::getJSONObject).associate { it.getString("name") to it.getString("browser_download_url") }
        val pick = ApkAssets.pick(urls.keys.toList(), Build.SUPPORTED_ABIS.toList()) ?: throw IOException("No version for this device")
        val sum = text(urls.getValue(pick.sha256 ?: throw IOException("No checksum"))).trim().substringBefore(' ')
        val dir = File(act.cacheDir, "player").apply { mkdirs() }
        val apk = File(dir, pick.apk)
        val part = File(dir, pick.apk + ".part")
        // Older versions go; what a broken download left behind is taken up again.
        dir.listFiles()?.forEach { if (!it.name.startsWith(pick.apk)) it.delete() }
        if (apk.exists() && sum.equals(UpdateManager.calculateSHA256(apk), ignoreCase = true)) return apk

        val url = urls.getValue(pick.apk)
        val from = SystemClock.elapsedRealtime()
        var first = -1L
        val progress = { done: Long, total: Long ->
            if (first < 0) first = done
            val ms = (SystemClock.elapsedRealtime() - from).coerceAtLeast(1)
            card.updateDownloadProgress(pick.apk, done, total, (done - first) * 1000.0 / 1024 / ms)
        }
        val probe = ParallelDownloader.probe(url)
        if (probe != null) ParallelDownloader.download(probe.url, part, probe.total, { card.isCancelled }, progress)
        else Downloader.download(url, part, object : Downloader.Callback {
            override fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double) = progress(currentBytes, totalBytes)
            override fun isCancelled() = card.isCancelled
        })
        if (!sum.equals(UpdateManager.calculateSHA256(part), ignoreCase = true)) {
            part.delete()
            ParallelDownloader.segFile(part).delete()
            throw IOException("Checksum mismatch")
        }
        apk.delete()
        if (!part.renameTo(apk)) throw IOException("Could not save the file")
        return apk
    }

    private fun text(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "AurelServer-Updater")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** The system asks by itself for the permission to install when it is missing. */
    private fun install(act: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(act, act.packageName + ".fileprovider", apk)
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { act.startActivity(open) } catch (_: Throwable) { openPage(act) }
    }

    private fun openPage(act: Activity) {
        Toast.makeText(act, F.tr("Aurel Player could not be downloaded here. Opening its download page."), Toast.LENGTH_LONG).show()
        try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) } catch (_: Throwable) { Widgets.copy(act, "Aurel Player", PAGE) }
    }
}
