package com.jellyarr.app.services

import android.content.Context
import android.util.Log
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.util.Fmt
import java.io.File
import java.util.Locale

/**
 * Deletes finished downloads once they are in the library, after the time chosen in Settings > Automation
 * ([AutomationPrefs.getAfterImport]): right away, after 24 h / 3 days / 7 days of seeding, or never.
 *
 * Only downloads for Radarr / Sonarr (Downloads/radarr, Downloads/sonarr) are touched, and only when every video file
 * in them was imported (Radarr / Sonarr import history, or an import by [AutoImport]). A torrent is removed from
 * Transmission with its files; a file Transmission does not know is deleted, and its release folder with it once no
 * other video is left there (subtitles, .nfo, pictures). Anything not imported is never deleted.
 */
object TransmissionAutoCleanup {

    private const val TAG = "TransmissionAutoCleanup"

    /** Refuse to act if the device clock is obviously wrong (before Nov 2023): ages would be meaningless. */
    private const val MIN_SANE_CLOCK_MS = 1_700_000_000_000L
    private const val MIN_VIDEO_BYTES = 20L * 1024 * 1024
    private val VIDEO = Regex(".*\\.(mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|mpg|mpeg)$")

    class Result internal constructor(
        @JvmField val dryRun: Boolean,
        @JvmField val checked: Int,
        @JvmField val eligible: Int,
        @JvmField val removed: Int,
        @JvmField val failed: Int,
        @JvmField val eligibleBytes: Long,
        @JvmField val removedBytes: Long,
        @JvmField val skippedReason: String?,
    ) {
        fun describe(): String {
            if (skippedReason != null) return "Skipped: $skippedReason"
            if (dryRun) {
                return String.format(Locale.US, "%d download(s) already in the library would be deleted (%s).", eligible, formatBytes(eligibleBytes))
            }
            return String.format(Locale.US, "Deleted %d download(s) already in the library (%s freed).", removed, formatBytes(removedBytes)) +
                if (failed > 0) "\nFailed: $failed" else ""
        }
    }

    @JvmStatic
    fun formatBytes(bytes: Long): String = Fmt.bytes(bytes)

    private fun isVideo(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return VIDEO.matches(n) && !ImportMatching.isSampleName(n)
    }

    private fun under(path: String, roots: List<String>): Boolean = roots.any { path == it || path.startsWith("$it/") }

    private fun skipped(dryRun: Boolean, why: String) = Result(dryRun, 0, 0, 0, 0, 0, 0, why)

    /** One pass. When [dryRun] is true nothing is deleted and only what would be is counted. */
    @JvmStatic
    @Synchronized
    fun run(ctx: Context, dryRun: Boolean): Result {
        val app = ctx.applicationContext
        val delay = AutomationPrefs.afterImportDelayMs(AutomationPrefs.getAfterImport(app))
        if (delay < 0) return skipped(dryRun, "downloads are kept (Settings > Automation)")
        if (System.currentTimeMillis() < MIN_SANE_CLOCK_MS) return skipped(dryRun, "device clock looks wrong")
        val msm = MediaStorageManager.getInstance(app) ?: return skipped(dryRun, "storage manager unavailable")

        val roots = listOf(
            msm.radarrDownloadsDir, msm.sonarrDownloadsDir,
            File(msm.downloadsDir, "torrents/radarr"), File(msm.downloadsDir, "torrents/sonarr"),
        ).map { it.absolutePath }
        val imported = AutoImport.importedPaths(app)
        val now = System.currentTimeMillis()
        val torrents = msm.queryTransmissionTorrents()
        val torrentFiles = HashSet<String>()

        var checked = 0
        var eligible = 0
        var removed = 0
        var failed = 0
        var eligibleBytes = 0L
        var removedBytes = 0L

        // 1. torrents whose every video file is in the library
        for (t in torrents) {
            val videos = ArrayList<String>()
            for (fn in t.fileNames) {
                val path = File(t.downloadDir, fn).absolutePath
                torrentFiles.add(path)
                val f = File(path)
                if (isVideo(fn) && (!f.exists() || f.length() >= MIN_VIDEO_BYTES)) videos.add(path)
            }
            val complete = t.percentDone >= 1.0 && t.leftUntilDone == 0L
            if (!complete || t.downloadDir == null || !under(File(t.downloadDir).absolutePath, roots)) continue
            checked++
            if (videos.isEmpty()) continue
            val times = videos.map { imported[it] }
            if (times.any { it == null }) continue
            val latest = times.maxOf { it!! }
            if (now - latest < delay) continue
            eligible++
            val size = maxOf(0L, t.sizeWhenDone)
            eligibleBytes += size
            if (dryRun) continue
            TransmissionHistoryTracker.noteRemoval(t.id, true, "auto-cleanup")
            if (msm.removeTransmissionTorrent(t.id, true)) {
                removed++
                removedBytes += size
                Log.i(TAG, "Removed imported torrent with data: " + t.name)
            } else {
                failed++
                Log.w(TAG, "Could not remove torrent: " + t.name)
            }
        }

        // 1b. aria2 downloads (when aria2 is or was the engine): same rule, anywhere under Downloads
        val aria2 = if (MediaServiceManager.getInstance()?.isPortOccupied(Aria2Rpc.PORT) == true) Aria2Downloads.list().orEmpty() else emptyList()
        val downloadsRoot = msm.downloadsDir.absolutePath
        for (d in aria2) {
            torrentFiles.addAll(d.files)
            if (!d.finished || d.isMetadataOnly || !under(File(d.dir).absolutePath, listOf(downloadsRoot))) continue
            val videos = d.files.filter { isVideo(it) && File(it).let { f -> !f.exists() || f.length() >= MIN_VIDEO_BYTES } }
            checked++
            if (videos.isEmpty()) continue
            val times = videos.map { imported[it] }
            if (times.any { it == null }) continue
            if (now - times.maxOf { it!! } < delay) continue
            eligible++
            eligibleBytes += d.total
            if (dryRun) continue
            if (Aria2Downloads.remove(d, true)) {
                removed++
                removedBytes += d.total
                Log.i(TAG, "Removed imported aria2 download with data: " + d.name)
            } else {
                failed++
            }
        }

        // 2. files Transmission does not know (removed torrents, files saved by hand) that are in the library
        for ((path, whenMs) in imported) {
            if (!under(path, roots) || path in torrentFiles) continue
            val f = File(path)
            if (!f.isFile || now - whenMs < delay) continue
            checked++
            eligible++
            val size = f.length()
            eligibleBytes += size
            if (dryRun) continue
            if (f.delete()) {
                removed++
                removedBytes += size
                Log.i(TAG, "Deleted imported download: " + f.name)
                removeLeftovers(f.parentFile, roots)
            } else {
                failed++
            }
        }

        val result = Result(dryRun, checked, eligible, removed, failed, eligibleBytes, removedBytes, null)
        if (!dryRun) {
            AutomationPrefs.recordCleanupRun(app, result.describe())
            if (eligible > 0) {
                MediaServiceManager.getInstance()?.getService("transmission")?.appendLog("[Auto-cleanup] " + result.describe())
            }
        }
        return result
    }

    /**
     * The release folder of a deleted download, once it holds no video any more (only subtitles, .nfo, pictures,
     * samples), is removed, then its parents when empty. Never a download root itself, never outside one.
     */
    @JvmStatic
    fun removeLeftovers(dir: File?, roots: List<String>) {
        var d = dir?.absoluteFile ?: return
        val root = roots.firstOrNull { d.absolutePath.startsWith("$it/") } ?: return
        val hasVideo = d.walkTopDown().any { it.isFile && isVideo(it.name) && it.length() >= MIN_VIDEO_BYTES }
        if (hasVideo) return
        if (!d.deleteRecursively()) return
        while (true) {
            d = d.parentFile ?: return
            if (d.absolutePath == root || !d.absolutePath.startsWith("$root/")) return
            if (d.list()?.isEmpty() != true || !d.delete()) return
        }
    }
}
