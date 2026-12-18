package com.medram.aurelserver

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.medram.aurelserver.services.TransmissionHistoryTracker
import com.medram.aurelserver.services.TransmissionRpc
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Aurel Server Media Storage Manager.
 *
 * Centralizes management of shared Internal Storage at /storage/emulated/0/AurelServerMedia/,
 * automatic directory scaffolding, read/write probing, legacy internal media migration,
 * and service path alignment across Transmission, Radarr, Sonarr, and Jellyfin.
 */
class MediaStorageManager private constructor(private val appContext: Context) {

    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The configured media root, defaulting to /storage/emulated/0/AurelServerMedia. */
    val mediaRoot: File
        get() {
            var saved = prefs.getString(PREF_MEDIA_ROOT, DEFAULT_MEDIA_ROOT)
            if (saved == null || saved.trim().isEmpty()) saved = DEFAULT_MEDIA_ROOT
            return File(StorageDriveHelper.normalizeStoragePath(saved))
        }

    val downloadsDir: File get() = File(mediaRoot, SUB_DOWNLOADS)

    /**
     * Transmission's download folder: what is set in its settings (web interface or the app), else
     * Downloads/torrents. The old default (Downloads itself) is replaced once by Downloads/torrents; after that
     * the user's choice is kept.
     */
    val transmissionDownloadsDir: File
        get() {
            if (com.medram.aurelserver.services.QBit.enabled(appContext)) {
                return appContext.getSharedPreferences("fishbowl", 0).getString("qbit_dir", null)?.let { File(it) } ?: torrents
            }
            val def = torrents
            val cur = readTransmissionSetting("download-dir")
            if (cur.isEmpty()) return def
            if (!prefs.getBoolean(PREF_TM_DIR_MIGRATED, false) && isLegacyTransmissionDir(cur)) return def
            return File(cur)
        }

    /** The old default (Downloads) or a path of the old app. */
    fun isLegacyTransmissionDir(dir: String): Boolean {
        var d = dir.replace('\\', '/')
        while (d.length > 1 && d.endsWith("/")) d = d.substring(0, d.length - 1)
        val root = downloadsDir.absolutePath
        return d == root || d.contains("/com.fishbowl.app/")
    }

    fun markTransmissionDirMigrated() {
        prefs.edit().putBoolean(PREF_TM_DIR_MIGRATED, true).apply()
    }

    val isTransmissionDirMigrated: Boolean get() = prefs.getBoolean(PREF_TM_DIR_MIGRATED, false)

    /** A string value of Transmission's settings.json, "" when missing. */
    fun readTransmissionSetting(key: String): String = try {
        val f = File(TermuxConstants.TERMUX_HOME_DIR, ".config/transmission-daemon/settings.json")
        if (!f.isFile) "" else JSONObject(f.readText()).optString(key, "").trim()
    } catch (_: Throwable) {
        ""
    }

    val radarrDownloadsDir: File get() = File(mediaRoot, SUB_DOWNLOADS_RADARR)
    val sonarrDownloadsDir: File get() = File(mediaRoot, SUB_DOWNLOADS_SONARR)
    val moviesDir: File get() = File(mediaRoot, SUB_MOVIES)
    val tvDir: File get() = File(mediaRoot, SUB_TV)
    val musicDir: File get() = File(mediaRoot, SUB_MUSIC)
    val booksDir: File get() = File(mediaRoot, SUB_BOOKS)
    val dataDir: File get() = File(mediaRoot, SUB_DATA)
    val passwordDir: File get() = File(mediaRoot, SUB_PASSWORD)
    val backupsDir: File get() = File(mediaRoot, SUB_BACKUPS)
    val otherDir: File get() = File(mediaRoot, SUB_OTHER)

    // Canonical Media Storage API
    val root: File get() = mediaRoot
    val downloads: File get() = downloadsDir
    val radarrDownloads: File get() = radarrDownloadsDir
    val sonarrDownloads: File get() = sonarrDownloadsDir
    val torrents: File get() = File(downloadsDir, "torrents")
    val movies: File get() = moviesDir
    val tv: File get() = tvDir
    val music: File get() = musicDir
    val books: File get() = booksDir
    val other: File get() = otherDir

    /** Whether storage permission is granted for raw POSIX access. */
    fun hasStoragePermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** Requests user storage permission. */
    fun requestStoragePermission(activity: Activity?) {
        if (activity == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:" + activity.packageName)
                activity.startActivity(intent)
            } catch (_: Throwable) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Throwable) {}
            }
        } else {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                1001,
            )
        }
    }

    /**
     * First launch initialization: create the media root and subfolders, probe read/write, persist the root,
     * recover interrupted atomic writes, consolidate legacy folders and migrate legacy internal media.
     */
    fun initializeOnLaunch(@Suppress("UNUSED_PARAMETER") context: Context?): StorageDiagnosticResult {
        ensureFolders()

        // /sdcard/Fishbowl and /sdcard/Download/FishBowl_Backups into AurelServerMedia
        consolidateLegacyExternalFolders()

        if (hasLegacyMedia()) {
            Log.i(TAG, "Legacy media detected in private app storage. Triggering automatic migration...")
            performLegacyMigration()
        }

        return runDiagnostics()
    }

    /**
     * The cheap part of [initializeOnLaunch]: folders, saved root and interrupted atomic writes. Safe on the main
     * thread at process start; the library walk and migrations stay in [initializeOnLaunch] (background only).
     */
    fun ensureFolders() {
        val root = mediaRoot
        Log.i(TAG, "Initializing media storage at: " + root.absolutePath)

        if (!hasStoragePermission()) {
            Log.w(TAG, "Storage permission not yet granted. Attempting creation anyway (targetSdk compatibility)...")
        }

        if (!root.exists()) {
            Log.i(TAG, "Created media root: " + root.absolutePath + " (success=" + root.mkdirs() + ")")
        }

        for (sub in REQUIRED_SUBDIRECTORIES) {
            val subDir = File(root, sub)
            if (!subDir.exists()) {
                Log.d(TAG, "Created subdirectory: " + subDir.absolutePath + " (success=" + subDir.mkdirs() + ")")
            }
        }

        prefs.edit().putString(PREF_MEDIA_ROOT, root.absolutePath).apply()

        // Atomic files interrupted by an OS kill
        recoverOrphanedAtomicBackups(root)
    }

    private fun recoverOrphanedAtomicBackups(mediaRoot: File?) {
        if (mediaRoot == null || !mediaRoot.exists()) return
        try {
            for (d in arrayOf(File(mediaRoot, "data"), File(mediaRoot, "password"), File(mediaRoot, "Backups"))) {
                if (d.exists() && d.isDirectory) {
                    d.listFiles { _, name -> name.endsWith(".bak") }?.forEach { bak ->
                        var baseName = bak.name.substring(0, bak.name.length - 4)
                        if (baseName.startsWith(".")) baseName = baseName.substring(1)
                        recoverAtomicFile(File(d, baseName))
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "recoverOrphanedAtomicBackups notice: " + t.message)
        }
    }

    /** Moves the contents of a legacy folder into [target]: newer file wins, the older copy is dropped. */
    private fun mergeLegacyFolder(legacy: File, target: File) {
        if (!target.exists()) target.mkdirs()
        legacy.listFiles()?.forEach { f ->
            val targetFile = File(target, f.name)
            if (!targetFile.exists() || f.lastModified() > targetFile.lastModified()) copyOrMoveFile(f, targetFile) else f.delete()
        }
        legacy.delete()
    }

    /**
     * Consolidates disparate legacy root folders (/sdcard/Fishbowl and /sdcard/Download/FishBowl_Backups)
     * into the unified core root /sdcard/AurelServerMedia/.
     */
    fun consolidateLegacyExternalFolders() {
        try {
            val mediaRoot = this.mediaRoot
            if (!mediaRoot.exists()) mediaRoot.mkdirs()

            val legacyDir = File(Environment.getExternalStorageDirectory(), "Fishbowl")
            if (legacyDir.exists() && legacyDir.isDirectory) {
                Log.i(TAG, "Legacy /sdcard/Fishbowl detected. Consolidating into " + mediaRoot.absolutePath + "...")
                val legacyData = File(legacyDir, "data")
                if (legacyData.exists() && legacyData.isDirectory) mergeLegacyFolder(legacyData, File(mediaRoot, SUB_DATA))
                val legacyPass = File(legacyDir, "password")
                if (legacyPass.exists() && legacyPass.isDirectory) mergeLegacyFolder(legacyPass, File(mediaRoot, SUB_PASSWORD))
                deleteDirectoryRecursively(legacyDir)
                Log.i(TAG, "Legacy /sdcard/Fishbowl consolidation complete.")
            }

            @Suppress("DEPRECATION")
            val legacyBackups = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FishBowl_Backups")
            if (legacyBackups.exists() && legacyBackups.isDirectory) {
                Log.i(TAG, "Legacy FishBowl_Backups in Downloads detected. Consolidating into " + mediaRoot.absolutePath + "/Backups...")
                mergeLegacyFolder(legacyBackups, File(mediaRoot, SUB_BACKUPS))
                Log.i(TAG, "Legacy Download/FishBowl_Backups consolidation complete.")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error consolidating legacy external folders: " + t.message, t)
        }
    }

    /** Whether the legacy media folder exists and has files. */
    fun hasLegacyMedia(): Boolean {
        val legacy = File(LEGACY_MEDIA_ROOT)
        if (!legacy.exists() || !legacy.isDirectory) return false
        val files = legacy.listFiles()
        if (files == null || files.isEmpty()) return false
        for (f in files) {
            if (f.isFile && f.length() > 0) return true
            if (f.isDirectory) {
                val subs = f.listFiles()
                if (subs != null && subs.isNotEmpty()) return true
            }
        }
        return false
    }

    /**
     * Moves existing movies, TV, music, downloads and torrents from the old private folder to
     * /storage/emulated/0/AurelServerMedia/. Old files are removed only after each copy is verified by size.
     */
    @Synchronized
    fun performLegacyMigration(): MigrationResult {
        val legacyRoot = File(LEGACY_MEDIA_ROOT)
        val targetRoot = mediaRoot

        if (!legacyRoot.exists() || !legacyRoot.isDirectory) return MigrationResult(true, 0, 0, "No legacy media directory found.")
        if (!targetRoot.exists() && !targetRoot.mkdirs()) {
            return MigrationResult(false, 0, 0, "Failed to create target media directory: " + targetRoot.absolutePath)
        }

        var migratedCount = 0
        var totalBytes = 0L
        val verified = ArrayList<File>()

        try {
            val allFiles = ArrayList<File>()
            collectFilesRecursive(legacyRoot, allFiles)

            for (src in allFiles) {
                var relPath = src.absolutePath.substring(legacyRoot.absolutePath.length)
                if (relPath.startsWith("/")) relPath = relPath.substring(1)

                // Downloads/ root files go to Downloads/torrents; radarr/sonarr/torrents keep their place.
                val dst = if (relPath.startsWith("Downloads/") && !relPath.startsWith("Downloads/radarr/") &&
                    !relPath.startsWith("Downloads/sonarr/") && !relPath.startsWith("Downloads/torrents/")
                ) {
                    File(targetRoot, "Downloads/torrents/" + relPath.substring("Downloads/".length))
                } else {
                    File(targetRoot, relPath)
                }

                val dstParent = dst.parentFile
                if (dstParent != null && !dstParent.exists()) dstParent.mkdirs()

                var fileOk = false
                if (dst.exists() && dst.length() == src.length()) {
                    fileOk = true
                } else {
                    Log.i(TAG, "Migrating file: " + src.name + " (" + (src.length() / (1024 * 1024)) + " MB)")
                    if (copyFileWithChannel(src, dst)) {
                        if (dst.exists() && dst.length() == src.length()) {
                            fileOk = true
                            migratedCount++
                            totalBytes += src.length()
                        } else {
                            Log.e(TAG, "Verification failed for migrated file: " + dst.absolutePath)
                        }
                    }
                }
                if (fileOk) verified.add(src)
            }

            for (oldFile in verified) {
                try { oldFile.delete() } catch (_: Throwable) {}
            }
            cleanEmptyDirsRecursive(legacyRoot)

            prefs.edit().putBoolean(PREF_MIGRATION_DONE, true).apply()
            val msg = "Successfully migrated $migratedCount file(s) (${totalBytes / (1024 * 1024)} MB) to ${targetRoot.absolutePath}"
            Log.i(TAG, msg)
            return MigrationResult(true, migratedCount, totalBytes, msg)
        } catch (t: Throwable) {
            Log.e(TAG, "Migration encountered an error: " + t.message, t)
            return MigrationResult(false, migratedCount, totalBytes, "Migration error: " + t.message)
        }
    }

    private fun collectFilesRecursive(dir: File?, list: MutableList<File>) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { f ->
            if (f.isFile) list.add(f) else if (f.isDirectory) collectFilesRecursive(f, list)
        }
    }

    fun cleanEmptyDirsRecursive(dir: File?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { f -> if (f.isDirectory) cleanEmptyDirsRecursive(f) }
        val remaining = dir.listFiles()
        if (remaining != null && remaining.isEmpty()) {
            val path = dir.absolutePath
            val keep = listOf(LEGACY_MEDIA_ROOT, mediaRoot.absolutePath, downloadsDir.absolutePath, radarrDownloadsDir.absolutePath,
                sonarrDownloadsDir.absolutePath, torrents.absolutePath, moviesDir.absolutePath, tvDir.absolutePath, musicDir.absolutePath)
            if (path !in keep) dir.delete()
        }
    }

    private fun copyFileWithChannel(src: File, dst: File): Boolean = try {
        FileInputStream(src).channel.use { input ->
            FileOutputStream(dst).channel.use { out ->
                val size = input.size()
                var transferred = 0L
                while (transferred < size) {
                    val chunk = input.transferTo(transferred, size - transferred, out)
                    if (chunk <= 0) break
                    transferred += chunk
                }
                transferred == size
            }
        }
    } catch (e: IOException) {
        Log.e(TAG, "copyFileWithChannel failed: " + e.message)
        false
    }

    // ---- Transmission RPC torrent query ----

    /** True when the last torrent-get call reached Transmission and returned a valid answer. */
    @Volatile
    @JvmField
    var lastTransmissionQueryOk = false

    fun queryTransmissionTorrents(): List<TorrentInfo> {
        lastTransmissionQueryOk = false
        val result = ArrayList<TorrentInfo>()
        try {
            val fields = JSONArray()
            for (f in arrayOf("id", "name", "status", "percentDone", "downloadDir", "files", "isFinished",
                "doneDate", "rateDownload", "rateUpload", "eta", "leftUntilDone", "sizeWhenDone", "errorString")) fields.put(f)
            val reply = TransmissionRpc.call(appContext, "torrent-get", JSONObject().put("fields", fields), true, 2500, 2500)
            if (reply.code != 200 || reply.body == null) return result

            val resObj = JSONObject(reply.body)
            val argsObj = resObj.optJSONObject("arguments")
            lastTransmissionQueryOk = "success" == resObj.optString("result") && argsObj != null
            val torrents = argsObj?.optJSONArray("torrents") ?: return result
            for (i in 0 until torrents.length()) {
                val t = torrents.getJSONObject(i)
                val files = ArrayList<String>()
                val filesArr = t.optJSONArray("files")
                if (filesArr != null) for (j in 0 until filesArr.length()) files.add(filesArr.getJSONObject(j).optString("name"))
                result.add(TorrentInfo(t.optInt("id"), t.optString("name"), t.optInt("status"),
                    t.optDouble("percentDone"), t.optString("downloadDir"), files, t.optBoolean("isFinished"),
                    t.optLong("doneDate"), t.optLong("rateDownload"), t.optLong("rateUpload"), t.optLong("eta"),
                    t.optLong("leftUntilDone"), t.optLong("sizeWhenDone"), t.optString("errorString", "")))
            }
        } catch (t: Throwable) {
            Log.d(TAG, "queryTransmissionTorrents skipped or unavailable: " + t.message)
        }
        return result
    }

    fun removeTransmissionTorrent(torrentId: Int, deleteData: Boolean): Boolean {
        TransmissionHistoryTracker.noteRemoval(torrentId, deleteData, "manual")
        return try {
            val args = JSONObject().put("ids", JSONArray().put(torrentId)).put("delete-local-data", deleteData)
            TransmissionRpc.call(appContext, "torrent-remove", args).code == 200
        } catch (t: Throwable) {
            Log.d(TAG, "removeTransmissionTorrent failed: " + t.message)
            false
        }
    }

    /** One single-torrent Transmission RPC action (torrent-stop / -start / -start-now / -verify...). */
    private fun transmissionTorrentAction(method: String, torrentId: Int): Boolean = try {
        val reply = TransmissionRpc.call(appContext, method, JSONObject().put("ids", JSONArray().put(torrentId)), true, 2500, 5000)
        reply.code == 200 && reply.body != null && "success" == JSONObject(reply.body).optString("result")
    } catch (t: Throwable) {
        Log.d(TAG, method + " failed: " + t.message)
        false
    }

    fun pauseTransmissionTorrent(torrentId: Int): Boolean = transmissionTorrentAction("torrent-stop", torrentId)

    fun resumeTransmissionTorrent(torrentId: Int): Boolean = transmissionTorrentAction("torrent-start", torrentId)

    /** Starts immediately, bypassing the download queue. */
    fun forceStartTransmissionTorrent(torrentId: Int): Boolean = transmissionTorrentAction("torrent-start-now", torrentId)

    /** Re-verifies the local data of a torrent (Transmission "Verify Local Data"). */
    fun recheckTransmissionTorrent(torrentId: Int): Boolean = transmissionTorrentAction("torrent-verify", torrentId)

    fun clearCompletedTransmissionTorrents(deleteData: Boolean): Int {
        var count = 0
        for (t in queryTransmissionTorrents()) {
            val state = t.lifecycleState
            if (state == DownloadLifecycleState.COMPLETE || state == DownloadLifecycleState.ERROR ||
                state == DownloadLifecycleState.PAUSED || t.isFinished || t.percentDone >= 1.0
            ) {
                if (removeTransmissionTorrent(t.id, deleteData)) count++
            }
        }
        return count
    }

    fun clearAllTransmissionTorrents(deleteData: Boolean): Int {
        var count = 0
        for (t in queryTransmissionTorrents()) if (removeTransmissionTorrent(t.id, deleteData)) count++
        return count
    }

    fun setTransmissionSessionLimits(ratioLimited: Boolean, ratioLimit: Double): Boolean = try {
        val args = JSONObject()
        args.put("seedRatioLimited", ratioLimited)
        args.put("seedRatioLimit", ratioLimit)
        args.put("idle-seeding-limit-enabled", true)
        args.put("idle-seeding-limit", 0)
        TransmissionRpc.call(appContext, "session-set", args).code == 200
    } catch (t: Throwable) {
        Log.d(TAG, "setTransmissionSessionLimits failed: " + t.message)
        false
    }

    // ---- storage breakdown & usage ----

    class StorageSizeBreakdown(
        @JvmField val moviesBytes: Long,
        @JvmField val tvBytes: Long,
        @JvmField val downloadsBytes: Long,
        @JvmField val musicBytes: Long,
        @JvmField val booksBytes: Long,
        @JvmField val otherBytes: Long,
        @JvmField val totalLogicalBytes: Long,
        @JvmField val totalPhysicalBytes: Long,
        @JvmField val directorySizes: Map<String, Long>,
    )

    fun calculateStorageBreakdown(): StorageSizeBreakdown {
        val movies = calculateDirLogicalSize(moviesDir)
        val tv = calculateDirLogicalSize(tvDir)
        val downloads = calculateDirLogicalSize(downloadsDir)
        val music = calculateDirLogicalSize(musicDir)
        val books = calculateDirLogicalSize(booksDir)
        val other = calculateDirLogicalSize(otherDir)
        val sizes = LinkedHashMap<String, Long>()
        sizes["Movies"] = movies
        sizes["TV"] = tv
        sizes["Downloads"] = downloads
        sizes["Music"] = music
        sizes["Books"] = books
        sizes["Other"] = other
        val logical = movies + tv + downloads + music + books + other
        val physical = calculatePhysicalSizeDeduplicated(mediaRoot)
        return StorageSizeBreakdown(movies, tv, downloads, music, books, other, logical, physical, sizes)
    }

    private fun calculateDirLogicalSize(dir: File?): Long {
        if (dir == null || !dir.exists() || !dir.isDirectory) return 0
        val files = ArrayList<File>()
        collectFilesRecursive(dir, files)
        return files.sumOf { it.length() }
    }

    private fun calculatePhysicalSizeDeduplicated(dir: File?): Long {
        if (dir == null || !dir.exists() || !dir.isDirectory) return 0
        val files = ArrayList<File>()
        collectFilesRecursive(dir, files)
        val seenInodes = HashSet<String>()
        var physicalSum = 0L
        for (f in files) {
            try {
                val stat = Os.stat(f.absolutePath)
                if (seenInodes.add(stat.st_dev.toString() + ":" + stat.st_ino)) physicalSum += stat.st_size
            } catch (_: Throwable) {
                physicalSum += f.length()
            }
        }
        return physicalSum
    }

    class StorageDiagnosticResult @JvmOverloads constructor(
        @JvmField val mediaRoot: String,
        @JvmField val rootExists: Boolean,
        @JvmField val rootReadable: Boolean,
        @JvmField val rootWritable: Boolean,
        @JvmField val directoryStatus: Map<String, Boolean>,
        @JvmField val transmissionAccess: Boolean,
        @JvmField val radarrAccess: Boolean,
        @JvmField val sonarrAccess: Boolean,
        @JvmField val jellyfinAccess: Boolean,
        @JvmField val summary: String,
        // extended diagnostics
        @JvmField val hardlinkSupported: Boolean = false,
        @JvmField val hardlinkReason: String = "Not probed",
        @JvmField val sameFilesystem: Boolean = true,
        @JvmField val directorySizes: Map<String, Long> = emptyMap(),
        @JvmField val totalLogicalBytes: Long = 0,
        @JvmField val totalPhysicalBytes: Long = 0,
        @JvmField val potentialSavingsBytes: Long = 0,
    )

    /**
     * Comprehensive storage diagnostics: media root state, canonical subfolders, hardlink probe,
     * service access and the logical vs physical usage.
     */
    fun runDiagnostics(): StorageDiagnosticResult {
        val root = mediaRoot
        val rExists = root.exists() && root.isDirectory
        val rReadable = rExists && root.canRead()
        val rWritable = testProbeWritable(root)

        val dirStatus = LinkedHashMap<String, Boolean>()
        for (sub in REQUIRED_SUBDIRECTORIES) {
            val d = File(root, sub)
            dirStatus[sub] = d.exists() && d.isDirectory && testProbeWritable(d)
        }

        val torrentsDir = File(root, SUB_DOWNLOADS_TORRENTS)
        val radarrDlDir = File(root, SUB_DOWNLOADS_RADARR)
        val sonarrDlDir = File(root, SUB_DOWNLOADS_SONARR)
        val movies = File(root, SUB_MOVIES)
        val tv = File(root, SUB_TV)
        val music = File(root, SUB_MUSIC)

        val transOk = torrentsDir.exists() && torrentsDir.canRead() && testProbeWritable(torrentsDir)
        val radarrOk = movies.exists() && radarrDlDir.exists() && testProbeWritable(movies)
        val sonarrOk = tv.exists() && sonarrDlDir.exists() && testProbeWritable(tv)
        val jfOk = movies.exists() && tv.exists() && music.exists() && movies.canRead()

        val breakdown = calculateStorageBreakdown()
        val savings = maxOf(0L, breakdown.totalLogicalBytes - breakdown.totalPhysicalBytes)

        fun mark(ok: Boolean) = if (ok) "[OK]" else "[FAIL]"
        val sb = StringBuilder()
        sb.append("MEDIA STORAGE\n\n")
        sb.append("Root: ").append(root.absolutePath).append("\n\n")
        sb.append("Status:\n")
        sb.append(if (rExists) "  [OK] Exists\n" else "  [FAIL] Exists (Missing)\n")
        sb.append(if (rReadable) "  [OK] Readable\n" else "  [FAIL] Readable (Permission denied)\n")
        sb.append(if (rWritable) "  [OK] Writable\n\n" else "  [FAIL] Writable (Write probe failed)\n\n")

        sb.append("Storage Usage:\n")
        for ((name, size) in breakdown.directorySizes) {
            sb.append("  ").append(String.format(Locale.US, "%-12s", name)).append(": ").append(formatBytes(size)).append("\n")
        }
        sb.append("  --------------------\n")
        sb.append("  Logical size   : ").append(formatBytes(breakdown.totalLogicalBytes)).append("\n")
        sb.append("  Physical size  : ").append(formatBytes(breakdown.totalPhysicalBytes)).append("\n")
        if (savings > 0) sb.append("  Hardlink savings: ").append(formatBytes(savings)).append("\n")
        sb.append("\n")

        sb.append("Service Access:\n")
        sb.append("  ").append(mark(transOk)).append(" Transmission access\n")
        sb.append("  ").append(mark(radarrOk)).append(" Radarr access\n")
        sb.append("  ").append(mark(sonarrOk)).append(" Sonarr access\n")
        sb.append("  ").append(mark(jfOk)).append(" Jellyfin access\n")

        return StorageDiagnosticResult(root.absolutePath, rExists, rReadable, rWritable, dirStatus, transOk, radarrOk, sonarrOk, jfOk,
            sb.toString(), false, "Radarr / Sonarr copy files (no hard links)", false, breakdown.directorySizes,
            breakdown.totalLogicalBytes, breakdown.totalPhysicalBytes, savings)
    }

    private fun testProbeWritable(dir: File?): Boolean {
        if (dir == null || !dir.exists() || !dir.isDirectory) return false
        val probe = File(dir, ".fishbowl_probe_" + System.currentTimeMillis())
        return try {
            if (probe.createNewFile()) {
                probe.delete()
                true
            } else {
                probe.exists() && probe.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }

    class MigrationResult(
        @JvmField val success: Boolean,
        @JvmField val filesMigrated: Int,
        @JvmField val bytesMigrated: Long,
        @JvmField val message: String,
    )

    enum class DownloadLifecycleState {
        QUEUED, CHECKING, DOWNLOADING, STALLED, WAITING_FINAL_PIECES, VERIFYING, SEEDING, COMPLETE, PAUSED, ERROR
    }

    class TorrentInfo(
        @JvmField val id: Int,
        @JvmField val name: String,
        @JvmField val status: Int,
        @JvmField val percentDone: Double,
        @JvmField val downloadDir: String,
        @JvmField val fileNames: List<String>,
        @JvmField val isFinished: Boolean,
        @JvmField val doneDate: Long,
        @JvmField val rateDownload: Long = 0,
        @JvmField val rateUpload: Long = 0,
        @JvmField val eta: Long = -1,
        @JvmField val leftUntilDone: Long = 0,
        @JvmField val sizeWhenDone: Long = 0,
        @JvmField val errorString: String? = null,
    ) {
        val isSeeding: Boolean get() = status == TR_STATUS_SEED_WAIT || status == TR_STATUS_SEED

        val isActive: Boolean get() = status in 1..6

        val lifecycleState: DownloadLifecycleState
            get() {
                if (errorString != null && errorString.trim().isNotEmpty()) return DownloadLifecycleState.ERROR
                return when (status) {
                    TR_STATUS_STOPPED ->
                        if (isFinished || (percentDone >= 1.0 && leftUntilDone == 0L)) DownloadLifecycleState.COMPLETE
                        else DownloadLifecycleState.PAUSED
                    TR_STATUS_CHECK_WAIT, TR_STATUS_DOWNLOAD_WAIT, TR_STATUS_SEED_WAIT -> DownloadLifecycleState.QUEUED
                    TR_STATUS_CHECK -> if (percentDone >= 0.99) DownloadLifecycleState.VERIFYING else DownloadLifecycleState.CHECKING
                    TR_STATUS_SEED -> DownloadLifecycleState.SEEDING
                    TR_STATUS_DOWNLOAD -> when {
                        percentDone >= 0.999 && (!isFinished || leftUntilDone > 0) -> DownloadLifecycleState.WAITING_FINAL_PIECES
                        rateDownload == 0L -> DownloadLifecycleState.STALLED
                        else -> DownloadLifecycleState.DOWNLOADING
                    }
                    else ->
                        if (isFinished && percentDone >= 1.0 && leftUntilDone == 0L) DownloadLifecycleState.COMPLETE
                        else DownloadLifecycleState.DOWNLOADING
                }
            }

        val statusString: String
            get() = when (lifecycleState) {
                DownloadLifecycleState.QUEUED -> "Queued"
                DownloadLifecycleState.CHECKING -> "Checking Files"
                DownloadLifecycleState.DOWNLOADING -> "Downloading (" + Math.round(percentDone * 100) + "%)"
                DownloadLifecycleState.STALLED -> "Stalled (" + Math.round(percentDone * 100) + "%)"
                DownloadLifecycleState.WAITING_FINAL_PIECES ->
                    "Waiting for final pieces (" + String.format(Locale.US, "%.2f", percentDone * 100) + "%)"
                DownloadLifecycleState.VERIFYING -> "Verifying Integrity"
                DownloadLifecycleState.SEEDING -> "Seeding (100%)"
                DownloadLifecycleState.COMPLETE -> "Complete"
                DownloadLifecycleState.PAUSED -> "Paused"
                DownloadLifecycleState.ERROR -> "Error: " + (errorString ?: "Unknown")
            }
    }

    companion object {
        private const val TAG = "MediaStorageManager"
        private const val PREFS_NAME = "fishbowl_storage"
        private const val PREF_MEDIA_ROOT = "media_root"
        private const val PREF_MIGRATION_DONE = "legacy_migration_done"
        const val PREF_TM_DIR_MIGRATED = "transmission_dir_torrents_v1"

        const val DEFAULT_MEDIA_ROOT = "/storage/emulated/0/AurelServerMedia"
        const val LEGACY_MEDIA_ROOT = "/data/data/com.medram.aurelserver/files/home/FishbowlMedia"

        const val SUB_DOWNLOADS = "Downloads"
        const val SUB_DOWNLOADS_RADARR = "Downloads/radarr"
        const val SUB_DOWNLOADS_SONARR = "Downloads/sonarr"
        const val SUB_DOWNLOADS_TORRENTS = "Downloads/torrents"
        const val SUB_MOVIES = "Movies"
        const val SUB_TV = "TV"
        const val SUB_MUSIC = "Music"
        const val SUB_BOOKS = "Books"
        const val SUB_OTHER = "Other"
        const val SUB_DATA = "data"
        const val SUB_PASSWORD = "password"
        const val SUB_BACKUPS = "Backups"

        @JvmField
        val REQUIRED_SUBDIRECTORIES: Array<String> = arrayOf(
            SUB_DOWNLOADS, "$SUB_DOWNLOADS/radarr", "$SUB_DOWNLOADS/sonarr", "$SUB_DOWNLOADS/torrents",
            "$SUB_DOWNLOADS/torrents/radarr", "$SUB_DOWNLOADS/torrents/sonarr",
            SUB_MOVIES, SUB_TV, SUB_MUSIC, SUB_DATA, SUB_PASSWORD, SUB_BACKUPS,
        )


        @JvmField
        val MEDIA_VIDEO_EXTENSIONS: Set<String> = setOf(
            ".mkv", ".mp4", ".avi", ".mov", ".wmv", ".flv", ".m4v", ".webm",
            ".ts", ".m2ts", ".vob", ".ogv", ".iso", ".3gp", ".rmvb", ".divx",
            ".asf", ".mpg", ".mpeg", ".mpe", ".mpv", ".m4p", ".m2v", ".mts", ".f4v",
        )

        @JvmField
        val MEDIA_AUDIO_EXTENSIONS: Set<String> = setOf(
            ".mp3", ".flac", ".aac", ".m4a", ".wav", ".ogg", ".opus", ".wma", ".alac", ".aiff",
            ".mka", ".ape", ".dsf", ".dff",
        )

        @JvmField
        val INCOMPLETE_OR_ACTIVE_EXTENSIONS: Set<String> = setOf(
            ".part", ".aria2", ".crdownload", ".incomplete", "!ut", ".tmp", ".downloading", ".temp", ".rar",
        )

        private val MEDIA_EXTENSIONS = setOf(
            ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".webm", ".flv", ".m4v",
            ".ts", ".m2ts", ".vob", ".iso", ".mp3", ".flac", ".m4a", ".aac",
            ".ogg", ".wav", ".opus",
        )

        private val IN_PROGRESS_OR_ARCHIVE_EXTENSIONS = setOf(
            ".part", ".aria2", ".tmp", ".crdownload", ".download", ".torrent",
            ".rar", ".zip", ".7z", ".tar", ".gz", ".xz", ".bz2", ".r00", ".r01",
        )

        const val TR_STATUS_STOPPED = 0
        const val TR_STATUS_CHECK_WAIT = 1
        const val TR_STATUS_CHECK = 2
        const val TR_STATUS_DOWNLOAD_WAIT = 3
        const val TR_STATUS_DOWNLOAD = 4
        const val TR_STATUS_SEED_WAIT = 5
        const val TR_STATUS_SEED = 6

        private var instance: MediaStorageManager? = null

        @JvmStatic
        @Synchronized
        fun getInstance(context: Context?): MediaStorageManager {
            val current = instance
            if (current != null) return current
            requireNotNull(context) { "MediaStorageManager needs a Context the first time" }
            return MediaStorageManager(context.applicationContext).also { instance = it }
        }

        @JvmStatic
        fun formatBytes(bytes: Long): String = com.medram.aurelserver.util.Fmt.bytes(bytes)

        private fun copyOrMoveFile(src: File?, dst: File?) {
            if (src == null || dst == null || !src.exists()) return
            if (!src.renameTo(dst)) {
                try {
                    FileInputStream(src).use { input -> FileOutputStream(dst).use { out -> input.copyTo(out, 8192); out.flush() } }
                    src.delete()
                } catch (_: Throwable) {}
            }
        }

        private fun deleteDirectoryRecursively(dir: File?) {
            if (dir == null || !dir.exists()) return
            if (dir.isDirectory) dir.listFiles()?.forEach { deleteDirectoryRecursively(it) }
            dir.delete()
        }

        /** Whether the media root is reliably mounted, readable and writable (guards against unplugged USB drives). */
        @JvmStatic
        fun isStorageAccessReliable(mediaRoot: File?): Boolean {
            if (mediaRoot == null || !mediaRoot.exists() || !mediaRoot.isDirectory || !mediaRoot.canRead() || !mediaRoot.canWrite()) return false
            try {
                val state = Environment.getExternalStorageState()
                if (!state.isNullOrEmpty() && Environment.MEDIA_MOUNTED != state) {
                    val abs = mediaRoot.absolutePath
                    if (abs.startsWith("/storage") || abs.startsWith("/sdcard")) return false
                }
            } catch (_: Throwable) {}
            return true
        }

        // ---- external storage detection & anti-corruption safeguards ----

        /** The mounted removable / OTG / SD drives; empty when none is connected. */
        @JvmStatic
        fun getConnectedExternalDrives(context: Context?): List<StorageDriveHelper.DriveInfo> {
            val externalList = ArrayList<StorageDriveHelper.DriveInfo>()
            if (context == null) return externalList
            try {
                StorageDriveHelper.getMountedDrives(context)?.forEach { drive ->
                    if (drive == null) return@forEach
                    // non-primary (SD card or USB OTG) and currently mounted
                    if (!drive.isPrimary && (drive.isRemovable || !drive.rootPath.startsWith("/storage/emulated/"))) {
                        if (Environment.MEDIA_MOUNTED.equals(drive.state, true) ||
                            Environment.MEDIA_MOUNTED_READ_ONLY.equals(drive.state, true) ||
                            "mounted".equals(drive.state, true)
                        ) {
                            externalList.add(drive)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to query connected external storage: " + t.message)
            }
            return externalList
        }

        /** Whether the path is on a removable external drive. */
        @JvmStatic
        fun isPathOnExternalStorage(path: String?): Boolean {
            if (path == null) return false
            val normalized: String = StorageDriveHelper.normalizeStoragePath(path) ?: return false
            return normalized.startsWith("/storage/") && !normalized.startsWith("/storage/emulated/")
        }

        /** Flushes modified buffers to flash (protects USB drives and SD cards before unmounting or idle). */
        @JvmStatic
        fun flushAndSyncStorage(): Boolean = try {
            Runtime.getRuntime().exec("sync").waitFor()
            Log.i(TAG, "Storage flush and sync completed successfully.")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to execute sync: " + t.message)
            false
        }

        private val storageLock = Any()

        /**
         * Recovers an atomic file interrupted by an OS kill or power loss:
         * 1. destination and backup both exist: the new content was promoted, the backup is obsolete and deleted;
         * 2. destination missing (or empty) and backup exists: the backup is restored;
         * 3. abandoned unpromoted .tmp files are removed.
         * @return true when the destination exists and is consistent.
         */
        @JvmStatic
        fun recoverAtomicFile(destFile: File?): Boolean {
            if (destFile == null) return false
            synchronized(storageLock) {
                val parent = destFile.parentFile ?: destFile.absoluteFile.parentFile
                val backupFile = File(destFile.path + ".bak")
                val hiddenBackupFile = File(parent, "." + destFile.name + ".bak")
                val activeBackup = if (backupFile.exists()) backupFile else if (hiddenBackupFile.exists()) hiddenBackupFile else null

                if (activeBackup != null && activeBackup.exists()) {
                    if (destFile.exists() && (destFile.length() > 0 || activeBackup.length() == 0L)) {
                        Log.i(TAG, "recoverAtomicFile: Destination exists with valid data; clearing obsolete backup: " + activeBackup.name)
                        deleteSilently(activeBackup)
                    } else {
                        Log.w(TAG, "recoverAtomicFile: Destination missing or 0-bytes; restoring last valid state from backup: " + activeBackup.name)
                        deleteSilently(destFile)
                        if (!activeBackup.renameTo(destFile)) {
                            Log.e(TAG, "recoverAtomicFile CRITICAL: Failed to rename backup to destination: " + destFile.absolutePath)
                            return false
                        }
                    }
                }

                deleteSilently(File(destFile.path + ".tmp"))
                deleteSilently(File(parent, "." + destFile.name + ".tmp"))
                return destFile.exists()
            }
        }

        /**
         * Writes bytes atomically with an explicit sync: a temp file in the destination folder, then an atomic move
         * (or, where the filesystem cannot, a crash-safe backup swap that restores the original on failure).
         * @return true when the data replaced the destination.
         */
        @JvmStatic
        fun safeAtomicWrite(destFile: File?, data: ByteArray?): Boolean {
            if (destFile == null || data == null) return false

            val parent = destFile.parentFile ?: destFile.absoluteFile.parentFile
            if (parent != null && !parent.exists()) {
                if (!parent.mkdirs() && !parent.exists()) {
                    Log.e(TAG, "safeAtomicWrite: Failed to create parent directories: " + parent.absolutePath)
                    return false
                }
            }
            if (parent != null && (!parent.isDirectory || !parent.canWrite())) {
                Log.e(TAG, "safeAtomicWrite: Parent directory not writable: " + parent.absolutePath)
                return false
            }

            synchronized(storageLock) {
                // Free space: payload plus a 1 MB safety buffer
                val requiredSpace = data.size + 1048576L
                if (parent != null && parent.usableSpace > 0 && parent.usableSpace < requiredSpace) {
                    Log.e(TAG, "safeAtomicWrite: Insufficient storage space in " + parent.absolutePath +
                        " (available: " + parent.usableSpace + ", required: " + requiredSpace + ")")
                    return false
                }

                recoverAtomicFile(destFile)
                cleanupStaleTempFiles(parent, destFile.name) // never touches .bak files

                val backupFile = File(destFile.path + ".bak")
                val tmpFile = File(destFile.path + ".tmp")
                deleteSilently(tmpFile)

                // Write all bytes to the temp file
                var fos: FileOutputStream? = null
                try {
                    fos = FileOutputStream(tmpFile)
                    fos.write(data)
                    fos.flush()
                    try {
                        fos.fd.sync()
                    } catch (syncErr: Throwable) {
                        Log.d(TAG, "safeAtomicWrite: sync() non-fatal notice: " + syncErr.message)
                    }
                    fos.close()
                    fos = null
                } catch (t: Throwable) {
                    Log.e(TAG, "safeAtomicWrite error for " + destFile.absolutePath + ": " + t.message, t)
                    try { fos?.close() } catch (_: Throwable) {}
                    deleteSilently(tmpFile)
                    return false
                }

                // A: atomic NIO move with replace
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        Files.move(tmpFile.toPath(), destFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        deleteSilently(backupFile)
                        syncParentDirectory(parent)
                        return true
                    } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                        Log.d(TAG, "safeAtomicWrite: Filesystem does not support ATOMIC_MOVE, using crash-safe backup swap: " + e.message)
                    } catch (nioErr: Throwable) {
                        Log.d(TAG, "safeAtomicWrite: NIO move attempt threw (" + nioErr.message + "), falling back to safe swap")
                    }
                }

                // B: no destination yet, so a direct rename is atomic on POSIX
                if (!destFile.exists()) {
                    if (tmpFile.renameTo(destFile)) {
                        syncParentDirectory(parent)
                        return true
                    }
                }

                // C: crash-safe backup protocol
                if (destFile.exists()) {
                    if (!destFile.renameTo(backupFile)) {
                        Log.w(TAG, "safeAtomicWrite: Could not rename existing destination to backup file. Aborting replace to preserve data.")
                        deleteSilently(tmpFile)
                        return false
                    }
                }
                if (tmpFile.renameTo(destFile)) {
                    deleteSilently(backupFile)
                    syncParentDirectory(parent)
                    return true
                }
                Log.e(TAG, "safeAtomicWrite: Failed to rename tmp to destination. Restoring original file.")
                if (backupFile.exists() && !backupFile.renameTo(destFile)) {
                    Log.e(TAG, "safeAtomicWrite CRITICAL: Failed to restore destination from backup: " + backupFile.absolutePath)
                }
                deleteSilently(tmpFile)
                return false
            }
        }

        private fun deleteSilently(f: File?) {
            if (f != null && f.exists()) {
                try { f.delete() } catch (_: Throwable) {}
            }
        }

        private fun syncParentDirectory(parentDir: File?) {
            if (parentDir == null || !parentDir.exists() || !parentDir.isDirectory) return
            try {
                val fd = Os.open(parentDir.absolutePath, OsConstants.O_RDONLY, 0)
                try {
                    Os.fsync(fd)
                } finally {
                    Os.close(fd)
                }
            } catch (_: Throwable) {}
        }

        private fun cleanupStaleTempFiles(parentDir: File?, baseName: String) {
            if (parentDir == null || !parentDir.exists() || !parentDir.isDirectory) return
            try {
                val files = parentDir.listFiles { _, name ->
                    (name.startsWith(".$baseName.fb_tmp_") || name.startsWith("$baseName.fb_tmp_") ||
                        name == "$baseName.tmp" || name == ".$baseName.tmp") && !name.endsWith(".bak")
                }
                val now = System.currentTimeMillis()
                files?.forEach { f -> if (now - f.lastModified() > 3_600_000) deleteSilently(f) } // stale after 1 hour
            } catch (_: Throwable) {}
        }
    }
}
