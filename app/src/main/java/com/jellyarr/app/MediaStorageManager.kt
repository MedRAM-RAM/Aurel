package com.jellyarr.app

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
import com.jellyarr.app.services.TransmissionHistoryTracker
import com.jellyarr.app.services.TransmissionRpc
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
 * Jellyarr Media Storage Manager.
 *
 * Centralizes management of shared Internal Storage at /storage/emulated/0/JellyarrMedia/,
 * automatic directory scaffolding, read/write probing, legacy internal media migration,
 * and service path alignment across Transmission, Radarr, Sonarr, and Jellyfin.
 */
class MediaStorageManager private constructor(private val appContext: Context) {

    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The configured media root, defaulting to /storage/emulated/0/JellyarrMedia. */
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

    var retentionPolicy: String
        get() = prefs.getString(PREF_RETENTION_POLICY, RETENTION_IMMEDIATE_ON_IMPORT) ?: RETENTION_IMMEDIATE_ON_IMPORT
        set(policy) {
            prefs.edit().putString(PREF_RETENTION_POLICY, policy).apply()
        }

    val retentionPolicyDisplayName: String
        get() = when (retentionPolicy) {
            RETENTION_IMMEDIATE_ON_IMPORT -> "Immediate upon import (Zero duplicates - Recommended)"
            RETENTION_24_HOURS -> "Keep for 24 hours after import"
            RETENTION_3_DAYS -> "Keep for 3 days after import"
            RETENTION_7_DAYS -> "Keep for 7 days after import"
            RETENTION_MANUAL -> "Manual cleanup"
            else -> "Keep until torrent removed"
        }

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

        // /sdcard/Fishbowl and /sdcard/Download/FishBowl_Backups into JellyarrMedia
        consolidateLegacyExternalFolders()

        if (hasLegacyMedia()) {
            Log.i(TAG, "Legacy media detected in private app storage. Triggering automatic migration...")
            performLegacyMigration()
        }

        // Folders where the media was deleted in Jellyfin, leaving only .nfo
        cleanupOrphanMediaFolders(root)

        return runDiagnostics()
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
     * into the unified core root /sdcard/JellyarrMedia/.
     */
    fun consolidateLegacyExternalFolders() {
        try {
            val mediaRoot = this.mediaRoot
            if (!mediaRoot.exists()) mediaRoot.mkdirs()

            val legacyJellyarr = File(Environment.getExternalStorageDirectory(), "Fishbowl")
            if (legacyJellyarr.exists() && legacyJellyarr.isDirectory) {
                Log.i(TAG, "Legacy /sdcard/Fishbowl detected. Consolidating into " + mediaRoot.absolutePath + "...")
                val legacyData = File(legacyJellyarr, "data")
                if (legacyData.exists() && legacyData.isDirectory) mergeLegacyFolder(legacyData, File(mediaRoot, SUB_DATA))
                val legacyPass = File(legacyJellyarr, "password")
                if (legacyPass.exists() && legacyPass.isDirectory) mergeLegacyFolder(legacyPass, File(mediaRoot, SUB_PASSWORD))
                deleteDirectoryRecursively(legacyJellyarr)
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
     * /storage/emulated/0/JellyarrMedia/. Old files are removed only after each copy is verified by size.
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

    /** Orphan folders: moves them into the quarantine and cleans expired entries (instance form, includes USB drives). */
    fun cleanupOrphanMediaFolders(): OrphanFolderReport {
        val report = cleanupOrphanMediaFolders(mediaRoot)
        try {
            StorageDriveHelper.getMountedDrives(appContext)?.forEach { drive ->
                if (drive != null && drive.isRemovable && drive.rootPath != null) {
                    val extRoot = File(drive.rootPath)
                    if (isStorageAccessReliable(extRoot)) {
                        cleanMediaSubfoldersInternal(File(extRoot, SUB_MOVIES), false, report, extRoot)
                        cleanMediaSubfoldersInternal(File(extRoot, SUB_TV), false, report, extRoot)
                        purgeExpiredQuarantine(extRoot, QUARANTINE_RETENTION_MS)
                    }
                }
            }
        } catch (_: Throwable) {}
        return report
    }

    // ---- hardlink capability probing & identification ----

    class HardlinkProbeResult(@JvmField val supported: Boolean, @JvmField val sameFilesystem: Boolean, @JvmField val reason: String) {
        @JvmField val probeTimeMillis: Long = System.currentTimeMillis()
    }

    private var cachedHardlinkProbeResult: HardlinkProbeResult? = null

    @Synchronized
    fun probeHardlinkSupport(): HardlinkProbeResult {
        val dlRadarr = radarrDownloadsDir
        val movies = moviesDir
        if (!dlRadarr.exists()) dlRadarr.mkdirs()
        if (!movies.exists()) movies.mkdirs()

        var sameFs = false
        try {
            sameFs = Os.stat(dlRadarr.absolutePath).st_dev == Os.stat(movies.absolutePath).st_dev
        } catch (t: Throwable) {
            Log.w(TAG, "stat failed for filesystem probe: " + t.message)
        }

        val probeSrc = File(dlRadarr, ".probe_hl_src_" + System.currentTimeMillis() + ".tmp")
        val probeDst = File(movies, ".probe_hl_dst_" + System.currentTimeMillis() + ".tmp")
        val result: HardlinkProbeResult
        try {
            FileOutputStream(probeSrc).use { it.write(42) }
            Os.link(probeSrc.absolutePath, probeDst.absolutePath)
            val srcStat = Os.stat(probeSrc.absolutePath)
            val dstStat = Os.stat(probeDst.absolutePath)
            val ok = srcStat.st_ino == dstStat.st_ino && srcStat.st_dev == dstStat.st_dev && srcStat.st_nlink >= 2
            probeDst.delete()
            probeSrc.delete()
            result = if (ok) {
                HardlinkProbeResult(true, sameFs, "Supported (Verified hardlink on same filesystem, dev=" + srcStat.st_dev + ")")
            } else {
                HardlinkProbeResult(false, sameFs, "Inodes did not match after link creation")
            }
        } catch (e: ErrnoException) {
            val msg = when (e.errno) {
                OsConstants.EPERM -> "Unsupported (Android FUSE layer restricts link() cross-directory access: EPERM)"
                OsConstants.EXDEV -> "Unsupported (Cross-device link not permitted: EXDEV)"
                OsConstants.EACCES -> "Unsupported (Permission denied: EACCES)"
                else -> "Unsupported (" + e.message + ")"
            }
            return HardlinkProbeResult(false, sameFs, msg).also { cachedHardlinkProbeResult = it }
        } catch (t: Throwable) {
            return HardlinkProbeResult(false, sameFs, "Unsupported (" + t.message + ")").also { cachedHardlinkProbeResult = it }
        } finally {
            if (probeDst.exists()) probeDst.delete()
            if (probeSrc.exists()) probeSrc.delete()
        }
        cachedHardlinkProbeResult = result
        return result
    }

    val isHardlinkSupported: Boolean
        get() {
            if (cachedHardlinkProbeResult == null) probeHardlinkSupport()
            return cachedHardlinkProbeResult?.supported == true
        }

    val hardlinkSupportReason: String
        get() {
            if (cachedHardlinkProbeResult == null) probeHardlinkSupport()
            return cachedHardlinkProbeResult?.reason ?: "Not probed"
        }

    class FileIdentity(@JvmField val dev: Long, @JvmField val ino: Long, @JvmField val nlink: Long, @JvmField val size: Long)

    fun getFileIdentity(file: File?): FileIdentity? {
        if (file == null || !file.exists() || !file.isFile) return null
        return try {
            val stat = Os.stat(file.absolutePath)
            FileIdentity(stat.st_dev, stat.st_ino, stat.st_nlink, stat.st_size)
        } catch (_: Throwable) {
            null
        }
    }

    fun areFilesHardlinked(f1: File?, f2: File?): Boolean {
        if (f1 == null || f2 == null || !f1.exists() || !f2.exists()) return false
        if (!f1.isFile || !f2.isFile) return false
        if (f1.length() != f2.length()) return false
        return try {
            val s1 = Os.stat(f1.absolutePath)
            val s2 = Os.stat(f2.absolutePath)
            s1.st_dev == s2.st_dev && s1.st_ino == s2.st_ino && s1.st_nlink >= 2
        } catch (_: Throwable) {
            false
        }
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

    // ---- staging & duplicate analysis ----

    enum class StagingItemType { HARDLINK, PHYSICAL_DUPLICATE, ORPHAN, ACTIVE_DOWNLOAD }

    class StagingMediaItem(
        @JvmField val stagingFile: File,
        @JvmField val libraryFile: File?,
        @JvmField val category: String, // "radarr" or "sonarr"
        @JvmField val type: StagingItemType,
        @JvmField val sizeBytes: Long,
        @JvmField val isHardlink: Boolean,
        @JvmField val isPhysicalDuplicate: Boolean,
        @JvmField val isOrphan: Boolean,
        @JvmField val isSeeding: Boolean,
        @JvmField val isTorrentActive: Boolean,
        @JvmField val torrentName: String?,
        @JvmField val torrentStatusString: String?,
        @JvmField val matchingTorrent: TorrentInfo?,
        @JvmField val isSafeToClean: Boolean,
        @JvmField val statusSummary: String,
    ) {
        constructor(
            stagingFile: File, libraryFile: File?, category: String, type: StagingItemType, sizeBytes: Long,
            isHardlink: Boolean, isPhysicalDuplicate: Boolean, isOrphan: Boolean, isSeeding: Boolean, isTorrentActive: Boolean,
            torrentName: String?, torrentStatusString: String?, isSafeToClean: Boolean, statusSummary: String,
        ) : this(stagingFile, libraryFile, category, type, sizeBytes, isHardlink, isPhysicalDuplicate, isOrphan,
            isSeeding, isTorrentActive, torrentName, torrentStatusString, null, isSafeToClean, statusSummary)
    }

    class StagingAnalysisReport(
        @JvmField val items: List<StagingMediaItem>,
        @JvmField val totalStagingLogicalBytes: Long,
        @JvmField val totalStagingPhysicalBytes: Long,
        @JvmField val totalPotentialSavingsBytes: Long,
        @JvmField val hardlinkCount: Int,
        @JvmField val duplicateCount: Int,
        @JvmField val orphanCount: Int,
        @JvmField val activeSeedingCount: Int,
        @JvmField val safeToCleanCount: Int,
        @JvmField val safeToCleanBytes: Long,
        @JvmField val hardlinkSupported: Boolean,
        @JvmField val hardlinkSupportReason: String,
        @JvmField val retentionPolicy: String,
    ) {
        @JvmField val timestamp: Long = System.currentTimeMillis()
    }

    /** Library files of one folder, by lower-case name. */
    private fun indexByName(dir: File): Map<String, File> {
        val all = ArrayList<File>()
        collectFilesRecursive(dir, all)
        val byName = LinkedHashMap<String, File>()
        for (f in all) byName[f.name.lowercase(Locale.US)] = f
        return byName
    }

    fun scanStagingAndDuplicates(): StagingAnalysisReport {
        val hlSupported = isHardlinkSupported
        val hlReason = hardlinkSupportReason
        val retention = retentionPolicy
        val torrents = queryTransmissionTorrents()

        val movieFilesByName = indexByName(moviesDir)
        val tvFilesByName = indexByName(tvDir)

        val items = ArrayList<StagingMediaItem>()
        var totalLogical = 0L
        var totalPhysical = 0L
        var potentialSavings = 0L
        var hlCount = 0
        var dupCount = 0
        var orphanCount = 0
        var activeSeedingCount = 0
        var safeCleanCount = 0
        var safeCleanBytes = 0L

        val radarrStaging = radarrDownloadsDir
        val sonarrStaging = sonarrDownloadsDir
        val combined = ArrayList<File>()
        for (dir in listOf(radarrStaging, sonarrStaging)) {
            val found = ArrayList<File>()
            collectFilesRecursive(dir, found)
            for (f in found) if (f.isFile && !f.name.startsWith(".")) combined.add(f)
        }

        for (stagingFile in combined) {
            val fileSize = stagingFile.length()
            totalLogical += fileSize

            val isRadarr = stagingFile.absolutePath.startsWith(radarrStaging.absolutePath)
            val category = if (isRadarr) "radarr" else "sonarr"
            val libByName = if (isRadarr) movieFilesByName else tvFilesByName

            // Match strictly by name: an unrelated file of the same size is not a library copy.
            val libraryFile = libByName[stagingFile.name.lowercase(Locale.US)]

            val isHardlink = libraryFile != null && areFilesHardlinked(stagingFile, libraryFile)
            val isPhysicalDuplicate = libraryFile != null && !isHardlink && libraryFile.length() == fileSize &&
                fileSize > 0 && verifyFileContentMatch(stagingFile, libraryFile)

            var matching: TorrentInfo? = null
            outer@ for (t in torrents) {
                for (tf in t.fileNames) {
                    if (stagingFile.name.equals(File(tf).name, ignoreCase = true) || stagingFile.absolutePath.contains(tf)) {
                        matching = t
                        break@outer
                    }
                }
            }

            val isSeeding = matching != null && matching.isSeeding
            val isTorrentActive = matching != null && matching.isActive
            val torrentName = matching?.name
            val torrentStatusStr = matching?.statusString ?: "Not in torrent client"
            if (isSeeding) activeSeedingCount++

            val type: StagingItemType
            var isOrphan = false
            if (isHardlink) {
                type = StagingItemType.HARDLINK
                hlCount++
            } else if (isPhysicalDuplicate) {
                type = StagingItemType.PHYSICAL_DUPLICATE
                dupCount++
                totalPhysical += fileSize
                potentialSavings += fileSize
            } else if (isTorrentActive) {
                type = StagingItemType.ACTIVE_DOWNLOAD
                totalPhysical += fileSize
            } else {
                type = StagingItemType.ORPHAN
                isOrphan = true
                orphanCount++
                totalPhysical += fileSize
                potentialSavings += fileSize
            }

            // Safe to clean: seeding protection plus the retention policy.
            var isSafeToClean = false
            val ageMs = System.currentTimeMillis() - stagingFile.lastModified()
            if (isPhysicalDuplicate) {
                val idle = !isSeeding && !isTorrentActive
                isSafeToClean = when (retention) {
                    RETENTION_MANUAL -> false
                    RETENTION_24_HOURS -> idle || ageMs >= 24 * 3600 * 1000L
                    RETENTION_3_DAYS -> idle || ageMs >= 3 * 24 * 3600 * 1000L
                    RETENTION_7_DAYS -> idle || ageMs >= 7 * 24 * 3600 * 1000L
                    RETENTION_UNTIL_TORRENT_REMOVED -> idle
                    else -> true // immediate: the library copy is verified identical
                }
            } else if (isHardlink) {
                isSafeToClean = !isSeeding && !isTorrentActive
            } else if (isOrphan) {
                isSafeToClean = !isTorrentActive
            }
            if (isSafeToClean) {
                safeCleanCount++
                safeCleanBytes += fileSize
            }

            val summary = when {
                isHardlink -> "[OK] Hardlink (0 MB extra physical space)"
                isPhysicalDuplicate -> "[WARN] Physical duplicate (" + (if (isSafeToClean) "Safe to clean" else "Protected / retained") + ")"
                isOrphan -> "[INFO] Orphan download (No matching library file)"
                else -> "[ACTIVE] Active download in progress"
            }

            items.add(StagingMediaItem(stagingFile, libraryFile, category, type, fileSize, isHardlink, isPhysicalDuplicate, isOrphan,
                isSeeding, isTorrentActive, torrentName, torrentStatusStr, matching, isSafeToClean, summary))
        }

        return StagingAnalysisReport(items, totalLogical, totalPhysical, potentialSavings, hlCount, dupCount, orphanCount,
            activeSeedingCount, safeCleanCount, safeCleanBytes, hlSupported, hlReason, retention)
    }

    fun isFileInStagingDirectory(file: File?): Boolean = isPathInStagingRoots(file, mediaRoot)

    @Synchronized
    fun cleanupStagingFile(item: StagingMediaItem?, force: Boolean): Boolean {
        if (item == null || !item.stagingFile.exists()) return false

        // Only inside the approved staging folders.
        if (!isFileInStagingDirectory(item.stagingFile)) {
            Log.e(TAG, "Refusing cleanup: file " + item.stagingFile.absolutePath + " is outside approved staging roots!")
            return false
        }

        // A physical duplicate is deleted only when the library file is verified identical.
        if (item.isPhysicalDuplicate) {
            val lib = item.libraryFile
            if (lib == null || !lib.exists() || !lib.isFile) {
                Log.e(TAG, "Refusing to delete staging duplicate: library destination does not exist!")
                return false
            }
            if (lib.length() <= 0 || lib.length() != item.stagingFile.length()) {
                Log.e(TAG, "Refusing to delete staging duplicate: destination size mismatch or 0-byte!")
                return false
            }
            try {
                if (item.stagingFile.canonicalFile == lib.canonicalFile) {
                    Log.e(TAG, "Refusing to delete staging duplicate: staging and library resolve to identical canonical file!")
                    return false
                }
            } catch (_: IOException) {
                Log.e(TAG, "Refusing to delete staging duplicate: failed to verify canonical paths!")
                return false
            }
            if (!verifyFileContentMatch(item.stagingFile, lib)) {
                Log.e(TAG, "Refusing to delete staging duplicate: checksum / content verification failed!")
                return false
            }
        }

        val torrent = item.matchingTorrent
        if (torrent != null) {
            removeTransmissionTorrent(torrent.id, false)
        } else if (item.isSeeding && !force) {
            Log.w(TAG, "Refusing to delete staging file: active Transmission seeding torrent requires it!")
            return false
        }

        // Keep companion subtitles before the staging folder goes.
        preserveCompanionSubtitles(item.stagingFile, item.libraryFile)

        val deleted = item.stagingFile.delete()
        if (deleted) {
            Log.i(TAG, "Successfully removed staging file: " + item.stagingFile.absolutePath)
            cleanEmptyStagingParents(item.stagingFile.parentFile, item.category)
        }
        return deleted
    }

    @Synchronized
    fun repairDuplicateWithHardlink(item: StagingMediaItem?): Boolean {
        if (item == null || !item.isPhysicalDuplicate || item.libraryFile == null) return false
        val staging = item.stagingFile
        val library = item.libraryFile
        if (!staging.exists() || !library.exists()) return false
        if (staging.length() <= 0 || staging.length() != library.length()) return false

        if (!isHardlinkSupported) {
            Log.w(TAG, "Cannot repair duplicate with hardlink: hardlink unsupported on filesystem ($hardlinkSupportReason)")
            return false
        }

        val backup = File(staging.parentFile, staging.name + ".hardlink_tmp_" + System.currentTimeMillis())
        if (!staging.renameTo(backup)) {
            Log.e(TAG, "repairDuplicateWithHardlink: failed to create temporary backup for staging file")
            return false
        }
        return try {
            Os.link(library.absolutePath, staging.absolutePath)
            if (areFilesHardlinked(staging, library)) {
                backup.delete()
                true
            } else {
                staging.delete()
                backup.renameTo(staging)
                false
            }
        } catch (t: Throwable) {
            if (!staging.exists() && backup.exists()) backup.renameTo(staging)
            Log.e(TAG, "repairDuplicateWithHardlink failed, staging restored: " + t.message, t)
            false
        }
    }

    fun containsMediaFiles(dir: File?): Boolean = dirContainsMediaFiles(dir)

    fun deleteDirectoryContents(dir: File?): Boolean {
        if (dir == null || !dir.exists() || !dir.isDirectory) return false
        if (!isFileInStagingDirectory(dir)) {
            Log.e(TAG, "Refusing directory contents deletion: " + dir.absolutePath + " is outside staging roots!")
            return false
        }
        val files = dir.listFiles() ?: return true
        var allDeleted = true
        for (f in files) {
            if (f.isDirectory) {
                deleteDirectoryContents(f)
                if (!f.delete()) allDeleted = false
            } else if (!f.delete()) {
                allDeleted = false
            }
        }
        return allDeleted
    }

    private val isCleanupActive = java.util.concurrent.atomic.AtomicBoolean(false)

    fun cleanupAllSafeDuplicates(force: Boolean): Int {
        if (!isCleanupActive.compareAndSet(false, true)) {
            Log.w(TAG, "cleanupAllSafeDuplicates already in progress. Skipping duplicate run.")
            return 0
        }
        try {
            var cleaned = 0
            for (item in scanStagingAndDuplicates().items) {
                if (item.isSafeToClean || (force && item.isPhysicalDuplicate && !item.isSeeding)) {
                    if (cleanupStagingFile(item, force)) cleaned++
                }
            }
            cleanupStagingJunkAndEmptyDirs(radarrDownloadsDir)
            cleanupStagingJunkAndEmptyDirs(sonarrDownloadsDir)
            cleanupStagingJunkAndEmptyDirs(torrents)
            cleanEmptyDirsRecursive(downloadsDir)
            return cleaned
        } finally {
            isCleanupActive.set(false)
        }
    }

    fun autoPurgeVerifiedDuplicates(): Int {
        if (!isCleanupActive.compareAndSet(false, true)) {
            Log.w(TAG, "autoPurgeVerifiedDuplicates already in progress. Skipping duplicate run.")
            return 0
        }
        try {
            var cleaned = 0
            // only with "delete as soon as it is in the library"; longer keeps are handled by the downloads cleanup
            val purge = RETENTION_IMMEDIATE_ON_IMPORT == retentionPolicy
            for (item in scanStagingAndDuplicates().items) {
                val lib = item.libraryFile
                if (purge && item.isPhysicalDuplicate && lib != null && lib.exists() && lib.length() == item.sizeBytes) {
                    if (cleanupStagingFile(item, true)) {
                        cleaned++
                        Log.i(TAG, "[AutoPurge] Cleaned physical duplicate: " + item.stagingFile.name + " (" + formatBytes(item.sizeBytes) + ")")
                    }
                }
            }
            cleanupStagingJunkAndEmptyDirs(radarrDownloadsDir)
            cleanupStagingJunkAndEmptyDirs(sonarrDownloadsDir)
            cleanupStagingJunkAndEmptyDirs(torrents)
            cleanEmptyDirsRecursive(downloadsDir)
            return cleaned
        } finally {
            isCleanupActive.set(false)
        }
    }

    fun cleanupStagingJunkAndEmptyDirs(stagingRoot: File?) {
        if (stagingRoot == null || !stagingRoot.exists() || !stagingRoot.isDirectory) return
        val children = stagingRoot.listFiles() ?: return

        val activeTorrentPaths = HashSet<String>()
        for (t in queryTransmissionTorrents()) {
            if (t.isActive) {
                activeTorrentPaths.add(t.downloadDir.lowercase(Locale.US))
                activeTorrentPaths.add(t.name.lowercase(Locale.US))
            }
        }
        for (child in children) if (child.isDirectory) cleanupStagingFolderIfNoMedia(child, activeTorrentPaths)
    }

    private fun cleanupStagingFolderIfNoMedia(dir: File?, activeTorrentPaths: Set<String>) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return

        val path = dir.absolutePath
        val roots = listOf(radarrDownloadsDir, sonarrDownloadsDir, downloadsDir, torrents, mediaRoot).map { it.absolutePath }
        if (path in roots) return

        dir.listFiles()?.forEach { f -> if (f.isDirectory) cleanupStagingFolderIfNoMedia(f, activeTorrentPaths) }

        val dirNameLower = dir.name.lowercase(Locale.US)
        val dirPathLower = dir.absolutePath.lowercase(Locale.US)
        for (active in activeTorrentPaths) {
            if (dirPathLower.contains(active) || active.contains(dirNameLower)) {
                Log.d(TAG, "Skipping staging folder cleanup, active torrent in progress: " + dir.name)
                return
            }
        }

        if (!containsMediaFiles(dir)) {
            preserveSubtitlesFromOrphanFolder(dir)
            deleteDirectoryContents(dir)
            val deleted = dir.delete()
            Log.i(TAG, "Cleaned leftover staging junk folder: " + dir.absolutePath + " (success=" + deleted + ")")
        }
    }

    private fun isSubtitle(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.endsWith(".srt") || n.endsWith(".sub") || n.endsWith(".vtt")
    }

    private fun preserveCompanionSubtitles(stagingFile: File?, libraryFile: File?) {
        if (stagingFile == null || libraryFile == null) return
        val stagingParent = stagingFile.parentFile
        val libraryParent = libraryFile.parentFile
        if (stagingParent == null || libraryParent == null || !stagingParent.exists() || !libraryParent.exists()) return
        if (stagingParent == radarrDownloadsDir || stagingParent == sonarrDownloadsDir) return

        val files = stagingParent.listFiles() ?: return
        for (f in files) {
            if (isSubtitle(f.name)) {
                val targetSub = File(libraryParent, f.name)
                if (!targetSub.exists()) {
                    copyFileWithChannel(f, targetSub)
                    Log.i(TAG, "Preserved companion subtitle to library: " + targetSub.absolutePath)
                }
            }
        }
    }

    private fun preserveSubtitlesFromOrphanFolder(stagingDir: File?) {
        if (stagingDir == null || !stagingDir.exists() || !stagingDir.isDirectory) return
        val allFiles = ArrayList<File>()
        collectFilesRecursive(stagingDir, allFiles)
        val subFiles = allFiles.filter { isSubtitle(it.name) }
        if (subFiles.isEmpty()) return

        val matched = findMatchingLibraryDir(stagingDir.name)
        if (matched != null && matched.exists() && matched.isDirectory) {
            for (sub in subFiles) {
                val target = File(matched, sub.name)
                if (!target.exists()) {
                    copyFileWithChannel(sub, target)
                    Log.i(TAG, "Preserved companion subtitle to library: " + target.absolutePath)
                }
            }
        }
    }

    private fun findMatchingLibraryDir(stagingName: String?): File? {
        if (stagingName == null || stagingName.trim().isEmpty()) return null
        val strip = Regex("[\\[\\]\\(\\)\\._\\-]")
        val cleanName = stagingName.replace(strip, " ").lowercase(Locale.US).trim()
        for (library in listOf(moviesDir, tvDir)) {
            library.listFiles()?.forEach { d ->
                if (d.isDirectory) {
                    if (d.name.equals(stagingName, ignoreCase = true)) return d
                    val clean = d.name.replace(strip, " ").lowercase(Locale.US).trim()
                    if (cleanName.contains(clean) || clean.contains(cleanName)) return d
                }
            }
        }
        return null
    }

    private fun cleanEmptyStagingParents(dir: File?, category: String) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        val path = dir.absolutePath
        // Never delete the radarr/sonarr/downloads/media roots themselves.
        if (path in listOf(radarrDownloadsDir, sonarrDownloadsDir, downloadsDir, mediaRoot).map { it.absolutePath }) return

        // No media left in this staging subfolder: clean the junk and remove it.
        if (!containsMediaFiles(dir)) {
            preserveSubtitlesFromOrphanFolder(dir)
            deleteDirectoryContents(dir)
            val deleted = dir.delete()
            Log.i(TAG, "Cleaned staging parent with leftover companion files: $path (success=$deleted)")
            cleanEmptyStagingParents(dir.parentFile, category)
            return
        }

        val list = dir.listFiles()
        if (list != null && list.isEmpty()) {
            val parent = dir.parentFile
            dir.delete()
            cleanEmptyStagingParents(parent, category)
        }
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

        val hlProbe = probeHardlinkSupport()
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

        sb.append("Filesystem & Hardlinks:\n")
        sb.append("  ").append(mark(hlProbe.sameFilesystem)).append(" Same filesystem\n")
        sb.append("  ").append(mark(hlProbe.supported)).append(" Hardlink support: ").append(hlProbe.reason).append("\n\n")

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
            sb.toString(), hlProbe.supported, hlProbe.reason, hlProbe.sameFilesystem, breakdown.directorySizes,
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

    class OrphanCandidate(
        @JvmField val folderPath: String,
        @JvmField val fileCount: Int,
        @JvmField val totalSizeBytes: Long,
        @JvmField val reason: String,
    )

    class OrphanFolderReport {
        @JvmField var foldersDeleted = 0 // kept for old callers (same as quarantined)
        @JvmField var foldersQuarantined = 0
        @JvmField var filesDeleted = 0 // kept for old callers (same as quarantined)
        @JvmField var filesQuarantined = 0
        @JvmField var bytesReclaimed = 0L
        @JvmField val quarantinedPaths: MutableList<String> = ArrayList()

        override fun toString(): String =
            "OrphanFolderReport{foldersQuarantined=$foldersQuarantined, filesQuarantined=$filesQuarantined, " +
                "bytesReclaimed=$bytesReclaimed, quarantinedPaths=${quarantinedPaths.size}}"
    }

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
        const val PREF_RETENTION_POLICY = "staging_retention_policy"
        const val PREF_TM_DIR_MIGRATED = "transmission_dir_torrents_v1"

        // Download staging retention policies
        const val RETENTION_IMMEDIATE_ON_IMPORT = "immediate" // purge the staging duplicate when the library has the file
        const val RETENTION_UNTIL_TORRENT_REMOVED = "torrent_removed"
        const val RETENTION_24_HOURS = "24h"
        const val RETENTION_3_DAYS = "3d"
        const val RETENTION_7_DAYS = "7d"
        const val RETENTION_MANUAL = "manual"

        const val DEFAULT_MEDIA_ROOT = "/storage/emulated/0/JellyarrMedia"
        const val LEGACY_MEDIA_ROOT = "/data/data/com.jellyarr.app/files/home/FishbowlMedia"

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

        const val QUARANTINE_DIR_NAME = ".quarantine"
        const val QUARANTINE_RETENTION_MS = 7 * 24 * 60 * 60 * 1000L // 7-day retention guarantee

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
        fun formatBytes(bytes: Long): String = com.jellyarr.app.util.Fmt.bytes(bytes)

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

        /** Whether the directory has in-progress downloads, partial files or archives. */
        @JvmStatic
        fun hasActiveDownloadArtifacts(dir: File?): Boolean {
            if (dir == null || !dir.exists() || !dir.isDirectory) return false
            val children = dir.listFiles() ?: return true // unreadable: assume active
            for (child in children) {
                if (child.isDirectory) {
                    if (hasActiveDownloadArtifacts(child)) return true
                } else {
                    val name = child.name.lowercase(Locale.ROOT)
                    if (INCOMPLETE_OR_ACTIVE_EXTENSIONS.any { name.endsWith(it) }) return true
                }
            }
            return false
        }

        /** Legacy alias for [hasActiveDownloadArtifacts]. */
        @JvmStatic
        fun hasActiveOrRecentFiles(dir: File?): Boolean = hasActiveDownloadArtifacts(dir)

        /** Whether a directory (searched recursively) holds media; true when it cannot be read, to protect it. */
        @JvmStatic
        fun containsMediaFile(dir: File?, allowAudio: Boolean): Boolean {
            if (dir == null || !dir.exists() || !dir.isDirectory) return false
            val children = dir.listFiles() ?: return true
            for (child in children) {
                if (child.isDirectory) {
                    if (containsMediaFile(child, allowAudio)) return true
                } else {
                    val name = child.name.lowercase(Locale.ROOT)
                    if (MEDIA_VIDEO_EXTENSIONS.any { name.endsWith(it) }) return true
                    if (allowAudio && MEDIA_AUDIO_EXTENSIONS.any { name.endsWith(it) }) return true
                }
            }
            return false
        }

        /** Orphan candidate: readable, writable, no active files and no media. */
        @JvmStatic
        fun isOrphanFolder(dir: File?, allowAudio: Boolean): Boolean {
            if (dir == null || !dir.exists() || !dir.isDirectory) return false
            if (QUARANTINE_DIR_NAME == dir.name || dir.name.startsWith(".")) return false
            if (!dir.canRead() || !dir.canWrite()) return false
            if (dir.listFiles() == null) return false
            if (hasActiveOrRecentFiles(dir)) return false
            if (containsMediaFile(dir, allowAudio)) return false
            return true
        }

        /** The quarantine folder (.quarantine) under the media root, created when missing. */
        @JvmStatic
        fun getQuarantineDirectory(mediaRoot: File?): File {
            val qDir = File(mediaRoot, QUARANTINE_DIR_NAME)
            if (!qDir.exists()) qDir.mkdirs()
            return qDir
        }

        private fun countFilesInDir(dir: File?): Int {
            if (dir == null || !dir.exists()) return 0
            if (!dir.isDirectory) return 1
            return dir.listFiles()?.sumOf { countFilesInDir(it) } ?: 0
        }

        private fun countBytesInDir(dir: File?): Long {
            if (dir == null || !dir.exists()) return 0L
            if (!dir.isDirectory) return dir.length()
            return dir.listFiles()?.sumOf { countBytesInDir(it) } ?: 0L
        }

        private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        private fun appendHistory(qDir: File, line: String) {
            try {
                FileOutputStream(File(qDir, "cleanup_history.log"), true).use { it.write(line.toByteArray(StandardCharsets.UTF_8)) }
            } catch (_: Throwable) {}
        }

        /** Moves an orphan folder into the quarantine, with a manifest entry and a log line. Never deletes media. */
        private fun quarantineDirectory(orphanDir: File?, mediaRoot: File?, report: OrphanFolderReport): Boolean {
            if (orphanDir == null || !orphanDir.exists() || mediaRoot == null) return false
            val quarantineDir = getQuarantineDirectory(mediaRoot)
            val quarantineId = System.currentTimeMillis().toString() + "_" + orphanDir.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val target = File(quarantineDir, quarantineId)

            val fileCount = countFilesInDir(orphanDir)
            val byteCount = countBytesInDir(orphanDir)

            var moved = orphanDir.renameTo(target)
            if (!moved) {
                try {
                    Files.move(orphanDir.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    moved = true
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to move orphan to quarantine: " + t.message)
                }
            }
            if (!moved) return false

            report.foldersDeleted++
            report.foldersQuarantined++
            report.filesDeleted += fileCount
            report.filesQuarantined += fileCount
            report.bytesReclaimed += byteCount
            report.quarantinedPaths.add(target.absolutePath)

            recordQuarantineEntry(mediaRoot, quarantineId, orphanDir.absolutePath, target.absolutePath, fileCount, byteCount)
            Log.i(TAG, "Quarantined orphan media folder (no media files found): " + orphanDir.absolutePath + " -> " + target.name)
            return true
        }

        @Synchronized
        private fun recordQuarantineEntry(mediaRoot: File, quarantineId: String, originalPath: String, quarantinedPath: String, fileCount: Int, byteCount: Long) {
            try {
                val qDir = getQuarantineDirectory(mediaRoot)
                appendHistory(qDir, String.format(Locale.ROOT, "[%s] QUARANTINED: %s -> %s (%d files, %d bytes)\n", stamp(), originalPath, quarantineId, fileCount, byteCount))

                val manifestFile = File(qDir, "quarantine_manifest.json")
                var array = JSONArray()
                if (manifestFile.exists()) {
                    try { array = JSONArray(String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8)) } catch (_: Throwable) {}
                }
                val record = JSONObject()
                record.put("quarantineId", quarantineId)
                record.put("originalPath", originalPath)
                record.put("quarantinedPath", quarantinedPath)
                record.put("timestamp", System.currentTimeMillis())
                record.put("fileCount", fileCount)
                record.put("byteCount", byteCount)
                array.put(record)
                safeAtomicWrite(manifestFile, array.toString(2).toByteArray(StandardCharsets.UTF_8))
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to record quarantine entry: " + t.message)
            }
        }

        /** Restores a quarantined folder to its original location. */
        @JvmStatic
        @Synchronized
        fun restoreFromQuarantine(mediaRoot: File?, quarantineId: String?): Boolean {
            if (mediaRoot == null || quarantineId == null || quarantineId.trim().isEmpty()) return false
            try {
                val qDir = getQuarantineDirectory(mediaRoot)
                val manifestFile = File(qDir, "quarantine_manifest.json")
                if (!manifestFile.exists()) return false

                val array = JSONArray(String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8))
                val updated = JSONArray()
                var restored = false

                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    if (quarantineId == obj.optString("quarantineId")) {
                        val qPath = File(obj.optString("quarantinedPath"))
                        val origPath = File(obj.optString("originalPath"))
                        if (qPath.exists()) {
                            val origParent = origPath.parentFile
                            if (origParent != null && !origParent.exists()) origParent.mkdirs()
                            var ok = qPath.renameTo(origPath)
                            if (!ok) {
                                try {
                                    Files.move(qPath.toPath(), origPath.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                    ok = true
                                } catch (_: Throwable) {}
                            }
                            if (ok) {
                                restored = true
                                appendHistory(qDir, String.format(Locale.ROOT, "[%s] RESTORED: %s -> %s\n", stamp(), quarantineId, origPath.absolutePath))
                                continue // not back into the manifest
                            }
                        }
                    }
                    updated.put(obj)
                }

                if (restored) {
                    safeAtomicWrite(manifestFile, updated.toString(2).toByteArray(StandardCharsets.UTF_8))
                    return true
                }
            } catch (t: Throwable) {
                Log.e(TAG, "restoreFromQuarantine failed: " + t.message, t)
            }
            return false
        }

        /** Deletes quarantined entries older than [maxAgeMs] (default policy: 7 days). */
        @JvmStatic
        @Synchronized
        fun purgeExpiredQuarantine(mediaRoot: File?, maxAgeMs: Long): Int {
            if (mediaRoot == null) return 0
            var purged = 0
            try {
                val qDir = getQuarantineDirectory(mediaRoot)
                val manifestFile = File(qDir, "quarantine_manifest.json")
                if (!manifestFile.exists()) return 0

                val array = JSONArray(String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8))
                val active = JSONArray()
                val now = System.currentTimeMillis()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val timestamp = obj.optLong("timestamp", 0L)
                    val qPath = File(obj.optString("quarantinedPath"))
                    if (now - timestamp > maxAgeMs) {
                        if (qPath.exists()) deleteDirectoryRecursively(qPath)
                        purged++
                        appendHistory(qDir, String.format(Locale.ROOT, "[%s] PURGED_EXPIRED: %s (exceeded %d days retention)\n",
                            stamp(), obj.optString("quarantineId"), maxAgeMs / (24 * 3600 * 1000L)))
                    } else {
                        active.put(obj)
                    }
                }
                if (purged > 0) safeAtomicWrite(manifestFile, active.toString(2).toByteArray(StandardCharsets.UTF_8))
            } catch (t: Throwable) {
                Log.w(TAG, "purgeExpiredQuarantine error: " + t.message)
            }
            return purged
        }

        /** Non-destructive preview of the folders that would be quarantined. */
        @JvmStatic
        fun previewOrphanMediaFolders(mediaRoot: File?): List<OrphanCandidate> {
            val candidates = ArrayList<OrphanCandidate>()
            if (mediaRoot == null || !isStorageAccessReliable(mediaRoot)) return candidates
            val scanDirs = arrayOf(File(mediaRoot, SUB_MOVIES), File(mediaRoot, SUB_TV), File(mediaRoot, SUB_MUSIC),
                File(mediaRoot, SUB_DOWNLOADS_RADARR), File(mediaRoot, SUB_DOWNLOADS_SONARR))
            for (dir in scanDirs) {
                if (dir.exists() && dir.isDirectory) previewDirRecursive(dir, dir.name == SUB_MUSIC, candidates)
            }
            return candidates
        }

        private fun previewDirRecursive(dir: File?, allowAudio: Boolean, candidates: MutableList<OrphanCandidate>) {
            if (dir == null || !dir.exists() || !dir.isDirectory) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (!child.isDirectory) continue
                if (isOrphanFolder(child, allowAudio)) {
                    candidates.add(OrphanCandidate(child.absolutePath, countFilesInDir(child), countBytesInDir(child),
                        "Folder contains only non-media metadata (.nfo, posters, subtitles) or is empty"))
                } else {
                    previewDirRecursive(child, allowAudio, candidates)
                }
            }
        }

        /** Quarantines the subfolders of [parentDir] that hold no media (only .nfo, artwork, subtitles, or nothing). */
        @JvmStatic
        fun cleanMediaSubfolders(parentDir: File?, allowAudio: Boolean): OrphanFolderReport {
            val report = OrphanFolderReport()
            cleanMediaSubfoldersInternal(parentDir, allowAudio, report, resolveMediaRoot(parentDir))
            return report
        }

        @JvmStatic
        fun resolveMediaRoot(dir: File?): File? {
            if (dir == null) return null
            var curr: File? = dir
            while (curr != null) {
                if ("JellyarrMedia" == curr.name || "FishbowlMedia" == curr.name) return curr
                curr = curr.parentFile
            }
            return dir
        }

        private fun cleanMediaSubfoldersInternal(parentDir: File?, allowAudio: Boolean, report: OrphanFolderReport, mediaRoot: File?) {
            if (parentDir == null || !parentDir.exists() || !parentDir.isDirectory || !parentDir.canRead() || !parentDir.canWrite()) return
            val children = parentDir.listFiles() ?: return
            for (child in children) {
                if (!child.isDirectory) continue
                if (QUARANTINE_DIR_NAME == child.name || child.name.startsWith(".")) continue

                // Bottom-up for nested structures (TV/Show/Season)
                child.listFiles { f -> f.isDirectory }?.forEach { grandChild ->
                    if (isOrphanFolder(grandChild, allowAudio)) quarantineDirectory(grandChild, mediaRoot, report)
                }
                // then the folder itself (Movies/Name, or TV/Show once its seasons are gone)
                if (isOrphanFolder(child, allowAudio)) quarantineDirectory(child, mediaRoot, report)
            }
        }

        /** Quarantines the orphan folders of Movies, TV, the radarr/sonarr staging and Music, then purges expired entries. */
        @JvmStatic
        fun cleanupOrphanMediaFolders(mediaRoot: File?): OrphanFolderReport {
            val report = OrphanFolderReport()
            if (mediaRoot == null || !isStorageAccessReliable(mediaRoot)) return report
            try {
                cleanMediaSubfoldersInternal(File(mediaRoot, SUB_MOVIES), false, report, mediaRoot)
                cleanMediaSubfoldersInternal(File(mediaRoot, SUB_TV), false, report, mediaRoot)
                cleanMediaSubfoldersInternal(File(mediaRoot, SUB_DOWNLOADS_RADARR), false, report, mediaRoot)
                cleanMediaSubfoldersInternal(File(mediaRoot, SUB_DOWNLOADS_SONARR), false, report, mediaRoot)
                cleanMediaSubfoldersInternal(File(mediaRoot, SUB_MUSIC), true, report, mediaRoot)
                purgeExpiredQuarantine(mediaRoot, QUARANTINE_RETENTION_MS)
            } catch (t: Throwable) {
                Log.w(TAG, "cleanupOrphanMediaFolders notice: " + t.message)
            }
            return report
        }

        @JvmStatic
        fun isPathInStagingRoots(file: File?, mediaRoot: File?): Boolean {
            if (file == null || mediaRoot == null) return false
            return try {
                val targetPath = file.canonicalPath
                listOf(SUB_DOWNLOADS_RADARR, SUB_DOWNLOADS_SONARR, SUB_DOWNLOADS_TORRENTS, SUB_DOWNLOADS).any { sub ->
                    val rootPath = File(mediaRoot, sub).canonicalFile.canonicalPath
                    targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Failed to resolve canonical path for staging check: " + file.absolutePath, e)
                false
            }
        }

        /** SHA-256 comparison, streamed so large media never sits in memory. */
        @JvmStatic
        fun verifyFileContentMatch(src: File?, dst: File?): Boolean {
            if (src == null || dst == null) return false
            if (!src.exists() || !dst.exists() || !src.isFile || !dst.isFile) return false
            val srcLen = src.length()
            val dstLen = dst.length()
            if (srcLen <= 0 || dstLen <= 0 || srcLen != dstLen) return false

            try {
                if (src.canonicalFile == dst.canonicalFile) {
                    Log.w(TAG, "verifyFileContentMatch: Source and destination resolve to identical canonical file!")
                    return false
                }
            } catch (e: IOException) {
                Log.e(TAG, "verifyFileContentMatch canonical check error: " + e.message)
                return false
            }

            return try {
                val mdSrc = java.security.MessageDigest.getInstance("SHA-256")
                val mdDst = java.security.MessageDigest.getInstance("SHA-256")
                val bufSrc = ByteArray(65536)
                val bufDst = ByteArray(65536)
                java.io.BufferedInputStream(FileInputStream(src)).use { inSrc ->
                    java.io.BufferedInputStream(FileInputStream(dst)).use { inDst ->
                        while (true) {
                            val readSrc = inSrc.read(bufSrc)
                            if (readSrc <= 0) break
                            val readDst = inDst.read(bufDst, 0, readSrc)
                            if (readDst != readSrc) return false
                            mdSrc.update(bufSrc, 0, readSrc)
                            mdDst.update(bufDst, 0, readDst)
                        }
                    }
                }
                java.security.MessageDigest.isEqual(mdSrc.digest(), mdDst.digest())
            } catch (t: Throwable) {
                Log.e(TAG, "verifyFileContentMatch calculation error: " + t.message, t)
                false
            }
        }

        @JvmStatic
        fun dirContainsMediaFiles(dir: File?): Boolean {
            if (dir == null || !dir.exists() || !dir.isDirectory) return false
            val files = dir.listFiles() ?: return false
            for (f in files) {
                if (f.isDirectory) {
                    if (dirContainsMediaFiles(f)) return true
                } else if (f.isFile) {
                    val name = f.name.lowercase(Locale.US)
                    if (MEDIA_EXTENSIONS.any { name.endsWith(it) } || IN_PROGRESS_OR_ARCHIVE_EXTENSIONS.any { name.endsWith(it) }) return true
                }
            }
            return false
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
