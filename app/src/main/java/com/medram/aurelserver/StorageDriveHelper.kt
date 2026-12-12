package com.medram.aurelserver

import android.content.Context
import android.content.UriPermission
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale

object StorageDriveHelper {

    private const val APP_FILES = "Android/data/com.medram.aurelserver/files"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private val MEDIA_SUBDIRS = arrayOf("Movies", "Music", "Shows", "Downloads")

    @JvmStatic
    fun normalizeStoragePath(path: String?): String? {
        if (path == null) return null
        var clean = path.trim()
        if (clean.isEmpty()) return clean

        // Strip trailing slash unless root "/"
        while (clean.length > 1 && clean.endsWith("/")) clean = clean.substring(0, clean.length - 1)

        when {
            // 1. Convert internal kernel vold mount /mnt/media_rw/<UUID> to public POSIX /storage/<UUID>
            clean.startsWith("/mnt/media_rw/") -> clean = "/storage/" + clean.substring("/mnt/media_rw/".length)
            // 2. Convert /mnt/pass_through/<uid>/<UUID> or /mnt/pass_through/<uid>/emulated/0
            clean.startsWith("/mnt/pass_through/") -> {
                val rest = clean.substring("/mnt/pass_through/".length)
                val nextSlash = rest.indexOf('/')
                if (nextSlash != -1) clean = "/storage/" + rest.substring(nextSlash + 1)
            }
            // 3. Convert /mnt/user/<uid>/<UUID> or /mnt/user/<uid>/emulated/0
            clean.startsWith("/mnt/user/") -> {
                val rest = clean.substring("/mnt/user/".length)
                val nextSlash = rest.indexOf('/')
                if (nextSlash != -1) clean = "/storage/" + rest.substring(nextSlash + 1)
            }
            // 4. Convert legacy /storage/emulated/legacy or /sdcard to /storage/emulated/0
            clean == "/storage/emulated/legacy" || clean.startsWith("/storage/emulated/legacy/") ->
                clean = "/storage/emulated/0" + clean.substring("/storage/emulated/legacy".length)
            clean == "/sdcard" || clean.startsWith("/sdcard/") -> clean = "/storage/emulated/0" + clean.substring("/sdcard".length)
        }
        return clean
    }

    private fun norm(path: String): String = normalizeStoragePath(path) ?: path

    class DriveInfo(
        @JvmField val uuid: String?,
        @JvmField val name: String,
        @JvmField val rootPath: String,
        @JvmField val isPrimary: Boolean,
        @JvmField val isRemovable: Boolean,
        @JvmField val state: String?,
        @JvmField val totalBytes: Long,
        @JvmField val freeBytes: Long,
        mediaFolders: List<String>?,
    ) {
        @JvmField val mediaFolders: List<String> = mediaFolders ?: emptyList()
    }

    class PathVerification @JvmOverloads constructor(
        @JvmField val exists: Boolean,
        @JvmField val canRead: Boolean,
        @JvmField val isDirectory: Boolean,
        @JvmField val itemCount: Int,
        @JvmField val mediaFileCount: Int,
        @JvmField val hasPermissionError: Boolean,
        @JvmField val isSafVerified: Boolean = false,
        @JvmField val isAppSpecific: Boolean = false,
        @JvmField val posixAccessible: Boolean = canRead && !hasPermissionError,
        @JvmField val isUsbStorage: Boolean = false,
        note: String? = "",
    ) {
        @JvmField val note: String = note ?: ""
    }

    private fun statOf(path: String): Pair<Long, Long> = try {
        val s = StatFs(path)
        s.totalBytes to s.availableBytes
    } catch (t: Throwable) {
        0L to 0L
    }

    @JvmStatic
    fun getMountedDrives(context: Context?): List<DriveInfo> {
        val drives = ArrayList<DriveInfo>()
        if (context == null) return drives

        val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager?
        if (sm != null) {
            for (vol in sm.storageVolumes) {
                val state = vol.state
                if (!Environment.MEDIA_MOUNTED.equals(state, ignoreCase = true) &&
                    !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state, ignoreCase = true)
                ) continue

                var path: String? = null
                val uuid: String? = vol.uuid

                // Standard POSIX mapping: Always prioritize /storage/<UUID> over internal /mnt/media_rw mounts
                if (vol.isPrimary) {
                    path = "/storage/emulated/0"
                } else if (uuid != null && uuid.trim().isNotEmpty()) {
                    path = "/storage/" + uuid.trim()
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try { path = vol.directory?.absolutePath } catch (ignored: Throwable) {}
                }

                if (path == null) {
                    if (vol.isPrimary) path = Environment.getExternalStorageDirectory().absolutePath
                    else if (!uuid.isNullOrEmpty()) path = "/storage/$uuid"
                }
                if (path == null) continue

                // Always normalize to ensure internal /mnt/media_rw/ or mount namespaces never leak through
                path = norm(path)

                val desc = vol.getDescription(context).let {
                    if (it.isNullOrBlank()) (if (vol.isPrimary) "Internal Storage" else "External Storage") else it
                }

                var total = 0L
                var free = 0L
                getDriveStatFs(context, path)?.let { stat ->
                    try {
                        total = stat.totalBytes
                        free = stat.availableBytes
                    } catch (ignored: Throwable) {}
                }

                // If this is an external drive, auto-provision media folders so it works seamlessly like internal storage
                if (!vol.isPrimary) {
                    try { provisionAppDataMediaFolders(context, path) } catch (ignored: Throwable) {}
                }

                val folders = scanTopLevelMediaFolders(context, path, vol.uuid, vol.isPrimary)
                drives.add(DriveInfo(vol.uuid, desc, path, vol.isPrimary, vol.isRemovable, state, total, free, folders))
            }
        }

        // Secondary detection via getExternalFilesDirs to catch any unlisted OTG mounts
        try {
            for (ext in ContextCompat.getExternalFilesDirs(context, null)) {
                if (ext == null) continue
                val full = norm(ext.absolutePath)
                if (full.startsWith("/storage/emulated/0")) continue
                val idx = full.indexOf("/Android/data")
                if (idx <= 0) continue
                val rootPath = full.substring(0, idx)
                if (drives.any { it.rootPath.equals(rootPath, ignoreCase = true) }) continue

                var (total, free) = statOf(rootPath)
                if (total <= 0) {
                    val s = statOf(full)
                    total = s.first
                    free = s.second
                }
                val segs = rootPath.split("/")
                val uuid = segs.lastOrNull()
                val driveLabel = if (uuid != null) "USB Drive ($uuid)" else "USB Drive"
                val folders = scanTopLevelMediaFolders(context, rootPath, uuid, false)
                drives.add(DriveInfo(uuid, driveLabel, rootPath, false, true, "mounted", total, free, folders))
            }
        } catch (ignored: Throwable) {}

        // Fallback if list is empty
        if (drives.isEmpty()) {
            val primaryPath = "/storage/emulated/0"
            val (total, free) = statOf(primaryPath)
            val folders = scanTopLevelMediaFolders(context, primaryPath, null, true)
            drives.add(DriveInfo(null, "Internal Storage", primaryPath, true, false, "mounted", total, free, folders))
        }
        return drives
    }

    @JvmStatic
    fun getDriveStatFs(context: Context?, drivePath: String?): StatFs? {
        if (drivePath.isNullOrEmpty()) return null
        try {
            val stat = StatFs(drivePath)
            if (stat.totalBytes > 0) return stat
        } catch (ignored: Throwable) {}

        if (context != null) {
            try {
                for (ext in ContextCompat.getExternalFilesDirs(context, null)) {
                    if (ext == null) continue
                    val p = norm(ext.absolutePath)
                    if (p.startsWith(drivePath)) {
                        val stat = StatFs(p)
                        if (stat.totalBytes > 0) return stat
                    }
                }
            } catch (ignored: Throwable) {}
        }
        return null
    }

    @JvmStatic
    fun getPrimaryExternalDrive(context: Context?): DriveInfo? {
        if (context == null) return null
        val drives = getMountedDrives(context)
        return drives.firstOrNull { !it.isPrimary && it.totalBytes > 0 } ?: drives.firstOrNull { !it.isPrimary }
    }

    @JvmStatic
    fun setupExternalDriveSameAsInternal(context: Context?, driveRootPath: String?): List<String> =
        provisionAppDataMediaFolders(context, driveRootPath)

    /** Persisted read-permission tree URIs of the external-storage provider. */
    private fun externalTrees(context: Context): List<Uri> =
        context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && EXTERNAL_STORAGE_AUTHORITY == it.uri.authority }
            .map(UriPermission::getUri)

    @JvmStatic
    fun getTreeDocumentForPath(context: Context?, driveRootPath: String?): DocumentFile? {
        if (context == null || driveRootPath == null) return null
        val clean = norm(driveRootPath)
        if (!clean.startsWith("/storage/")) return null
        val after = clean.substring("/storage/".length)
        val slash = after.indexOf('/')
        val uuid = if (slash != -1) after.substring(0, slash) else after
        if ("emulated".equals(uuid, ignoreCase = true) || uuid.isEmpty()) return null

        try {
            for (uri in externalTrees(context)) {
                val docId = DocumentsContract.getTreeDocumentId(uri) ?: continue
                val parts = docId.split(":")
                if (parts.isNotEmpty() && parts[0].equals(uuid, ignoreCase = true)) {
                    val treeDoc = DocumentFile.fromTreeUri(context, uri)
                    if (treeDoc != null && treeDoc.exists()) return treeDoc
                }
            }
        } catch (ignored: Throwable) {}
        return null
    }

    private fun getOrCreateSubDir(parent: DocumentFile?, name: String?): DocumentFile? {
        if (parent == null || name.isNullOrEmpty()) return null
        val found = parent.findFile(name)
        if (found != null && found.isDirectory) return found
        return try { parent.createDirectory(name) } catch (ignored: Throwable) { null }
    }

    @JvmStatic
    fun provisionAppDataMediaFolders(context: Context?, driveRootPath: String?): List<String> {
        val created = ArrayList<String>()
        if (driveRootPath == null || driveRootPath.trim().isEmpty()) return created
        val cleanRoot = norm(driveRootPath)

        if (context != null) {
            // Triggers Android framework to create the app package dir on external storage
            try { ContextCompat.getExternalFilesDirs(context, null) } catch (ignored: Throwable) {}
        }

        val baseAppDir = File(cleanRoot, APP_FILES)
        if (!baseAppDir.exists()) baseAppDir.mkdirs()

        // If standard POSIX mkdirs() failed on an external USB volume, attempt creation via SAF DocumentFile
        if (!baseAppDir.exists() && context != null && !cleanRoot.startsWith("/storage/emulated/")) {
            try {
                val treeDoc = getTreeDocumentForPath(context, cleanRoot)
                val androidDir = getOrCreateSubDir(treeDoc, "Android")
                val dataDir = getOrCreateSubDir(androidDir, "data")
                val appDir = getOrCreateSubDir(dataDir, context.packageName)
                val filesDir = getOrCreateSubDir(appDir, "files")
                if (filesDir != null) for (sub in MEDIA_SUBDIRS) getOrCreateSubDir(filesDir, sub)
            } catch (ignored: Throwable) {}
        }

        for (sub in MEDIA_SUBDIRS) {
            val dir = File(baseAppDir, sub)
            if (!dir.exists()) {
                try { dir.mkdirs() } catch (ignored: Throwable) {}
            }
            if (dir.exists()) created.add(norm(dir.absolutePath))
        }
        return created
    }

    private fun scanTopLevelMediaFolders(context: Context?, rootPath: String, uuid: String?, isPrimary: Boolean): List<String> {
        val list = ArrayList<String>()
        val root = File(rootPath)

        // 1. For Internal Storage (Primary): consolidate completely into core AurelServerMedia
        if (isPrimary) {
            list.add("AurelServerMedia")
            for (sub in arrayOf("Movies", "TV", "Music", "Downloads")) list.add("AurelServerMedia/$sub")
            val coreMedia = File(root, "AurelServerMedia")
            if (coreMedia.exists() && coreMedia.canRead()) {
                val hidden = setOf("data", "password", "backups", "movies", "tv", "music", "downloads")
                coreMedia.listFiles()?.forEach { s ->
                    if (s.isDirectory && !s.isHidden && s.name.lowercase(Locale.ROOT) !in hidden) list.add("AurelServerMedia/" + s.name)
                }
            }
            return list
        }

        // 2. Direct POSIX listing (works on secondary drives where readable)
        if (root.exists() && root.canRead()) {
            root.listFiles()?.forEach { f ->
                if (f.isDirectory && !f.isHidden && !"Android".equals(f.name, ignoreCase = true) && !f.name.startsWith(".")) list.add(f.name)
            }
        }

        // 3. For external drives: check persisted SAF URI permissions to discover real folders
        if (context != null) {
            try {
                for (uri in externalTrees(context)) {
                    val docId = DocumentsContract.getTreeDocumentId(uri) ?: continue
                    val parts = docId.split(":")
                    val docUuid = parts[0]
                    if (uuid == null || !uuid.equals(docUuid, ignoreCase = true)) continue
                    val treeDoc = DocumentFile.fromTreeUri(context, uri)
                    if (treeDoc == null || !treeDoc.exists() || !treeDoc.isDirectory) continue
                    if (parts.size > 1 && parts[1].isNotEmpty()) {
                        val folderName = parts[1]
                        if (!list.contains(folderName)) list.add(folderName)
                    } else {
                        // Granted at drive root: list all top-level folders
                        for (c in treeDoc.listFiles()) {
                            val n = c.name ?: continue
                            if (c.isDirectory && !n.startsWith(".") && !"Android".equals(n, ignoreCase = true) && !list.contains(n)) list.add(n)
                        }
                    }
                }
            } catch (ignored: Throwable) {}
        }

        // 4. Also scan the guaranteed Android app data folder on external storage
        val appFiles = File(root, APP_FILES)
        if (!appFiles.exists()) {
            try { appFiles.mkdirs() } catch (ignored: Throwable) {}
        }
        if (appFiles.exists() && appFiles.canRead()) {
            appFiles.listFiles()?.forEach { s ->
                if (s.isDirectory && !s.name.startsWith(".")) {
                    val rel = "$APP_FILES/" + s.name
                    if (!list.contains(rel)) list.add(rel)
                }
            }
        }
        if (!list.contains(APP_FILES)) list.add(APP_FILES)

        list.sortWith(String.CASE_INSENSITIVE_ORDER)
        return list
    }

    @JvmStatic
    fun resolveTreeUriToPath(context: Context?, treeUri: Uri?): String? {
        if (treeUri == null) return null
        if (EXTERNAL_STORAGE_AUTHORITY != treeUri.authority) return null
        try {
            var docId: String? = null
            try { docId = DocumentsContract.getTreeDocumentId(treeUri) } catch (ignored: Throwable) {}
            if (docId == null) {
                try { docId = DocumentsContract.getDocumentId(treeUri) } catch (ignored: Throwable) {}
            }
            if (docId != null) {
                val parts = docId.split(":")
                val type = parts[0]
                val relPath = (if (parts.size > 1) parts[1] else "").trimStart('/')

                if ("primary".equals(type, ignoreCase = true)) {
                    return norm(if (relPath.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$relPath")
                }

                // Match against mounted drives
                for (drive in getMountedDrives(context)) {
                    val matches = (drive.uuid != null && drive.uuid.equals(type, ignoreCase = true)) ||
                        drive.rootPath.lowercase(Locale.ROOT).contains(type.lowercase(Locale.ROOT))
                    if (matches) return norm(if (relPath.isEmpty()) drive.rootPath else drive.rootPath + "/" + relPath)
                }
                return norm(if (relPath.isEmpty()) "/storage/$type" else "/storage/$type/$relPath")
            }
        } catch (ignored: Throwable) {}
        return null
    }

    @JvmStatic
    fun verifyPath(path: String?): PathVerification = verifyPath(null, path)

    private fun refused(note: String) = PathVerification(false, false, false, 0, 0, false, false, false, false, false, note)

    @JvmStatic
    fun verifyPath(context: Context?, path: String?): PathVerification {
        if (path == null || path.trim().isEmpty()) return refused("Path is empty")
        val cleanPath = norm(path)
        if (cleanPath.contains("..") || cleanPath.contains("\u0000") || !cleanPath.startsWith("/")) return refused("Invalid path format")
        val f: File
        val canonicalPath: String
        try {
            f = File(cleanPath).canonicalFile
            canonicalPath = f.canonicalPath
        } catch (t: Throwable) {
            return refused("Invalid path resolution")
        }

        val isAllowedCanonical = canonicalPath.startsWith("/storage/") || canonicalPath.startsWith("/sdcard") ||
            canonicalPath.startsWith("/data/data/com.medram.aurelserver") || canonicalPath.startsWith("/data/user/0/com.medram.aurelserver")
        if (!isAllowedCanonical || canonicalPath.contains("\u0000") || cleanPath.contains("..")) return refused("Path prefix not allowed")

        val isUsb = cleanPath.startsWith("/storage/") && !cleanPath.startsWith("/storage/emulated/")
        val isAppSpecific = canonicalPath.contains("/Android/data/com.medram.aurelserver/")

        // 1. Direct POSIX check
        val posixExists = try { f.exists() } catch (ignored: Throwable) { false }

        if (posixExists) {
            val isDir = f.isDirectory
            var canRead = f.canRead()
            var itemCount = 0
            var mediaCount = 0
            var permissionError = false

            if (isDir) {
                val subs = f.listFiles()
                if (subs == null) {
                    permissionError = true
                    canRead = false
                } else {
                    itemCount = subs.size
                    mediaCount = countMediaFiles(subs, 0)
                }
            } else if (isMediaFile(f.name)) {
                mediaCount = 1
            }

            if (canRead && !permissionError) {
                val note = if (isAppSpecific) "App-specific directory (Native POSIX Jellyfin ready)" else "Verified via direct filesystem (Native POSIX ready)"
                return PathVerification(true, canRead, isDir, itemCount, mediaCount, false, false, isAppSpecific, true, isUsb, note)
            }
        }

        // 2. SAF verification fallback for external USB OTG paths
        if (context != null && cleanPath.startsWith("/storage/")) {
            val afterStorage = cleanPath.substring("/storage/".length)
            val slash = afterStorage.indexOf('/')
            val uuid = if (slash != -1) afterStorage.substring(0, slash) else afterStorage
            val relPath = if (slash != -1) afterStorage.substring(slash + 1) else ""

            if (!"emulated".equals(uuid, ignoreCase = true) && uuid.isNotEmpty()) {
                try {
                    for (uri in externalTrees(context)) {
                        val docId = DocumentsContract.getTreeDocumentId(uri) ?: continue
                        val parts = docId.split(":")
                        val docUuid = parts[0]
                        val docRel = (if (parts.size > 1) parts[1] else "").trimStart('/')
                        if (!docUuid.equals(uuid, ignoreCase = true)) continue

                        val treeDoc = DocumentFile.fromTreeUri(context, uri)
                        if (treeDoc == null || !treeDoc.exists()) continue
                        var target: DocumentFile? = null
                        if (relPath.isEmpty() || relPath.equals(docRel, ignoreCase = true)) target = treeDoc
                        else if (docRel.isEmpty()) target = findDocumentFileByPath(treeDoc, relPath)

                        if (target != null && target.exists()) {
                            val isDir = target.isDirectory
                            var itemCount = 0
                            var mediaCount = 0
                            if (isDir) {
                                val children = target.listFiles()
                                itemCount = children.size
                                mediaCount = countDocumentMediaFiles(children, 0)
                            } else if (isMediaFile(target.name)) {
                                mediaCount = 1
                            }
                            // SAF granted in Java framework, but native POSIX access is blocked by Android Scoped Storage
                            return PathVerification(
                                true, false, isDir, itemCount, mediaCount, true, true, false, false, isUsb,
                                "Verified via SAF (Android framework only). Native POSIX access is blocked by Android Scoped Storage; Jellyfin cannot read this path directly."
                            )
                        }
                    }
                } catch (ignored: Throwable) {}
            }
        }

        if (posixExists) {
            return PathVerification(
                true, false, f.isDirectory, 0, 0, true, false, isAppSpecific, false, isUsb,
                "Permission blocked by Android SELinux / Scoped Storage (Native Jellyfin cannot read this path)"
            )
        }
        return PathVerification(false, false, false, 0, 0, false, false, false, false, isUsb, "Directory not detected on disk")
    }

    private fun findDocumentFileByPath(root: DocumentFile?, relPath: String?): DocumentFile? {
        if (root == null || relPath.isNullOrEmpty()) return root
        var current: DocumentFile = root
        for (seg in relPath.split("/")) {
            if (seg.isEmpty()) continue
            val next = current.findFile(seg)
            if (next == null || !next.exists()) return null
            current = next
        }
        return current
    }

    private fun countDocumentMediaFiles(files: Array<DocumentFile>?, depth: Int): Int {
        if (files == null || depth > 2) return 0
        var count = 0
        for (f in files) {
            val name = f.name
            if (f.isDirectory && name != null && !name.startsWith(".")) {
                count += countDocumentMediaFiles(f.listFiles(), depth + 1)
            } else if (f.isFile && isMediaFile(name)) {
                count++
            }
            if (count >= 500) break
        }
        return count
    }

    private fun countMediaFiles(files: Array<File>?, depth: Int): Int {
        if (files == null || depth > 2) return 0
        var count = 0
        for (f in files) {
            if (f.isDirectory && !f.isHidden && !f.name.startsWith(".")) {
                count += countMediaFiles(f.listFiles(), depth + 1)
            } else if (f.isFile && isMediaFile(f.name)) {
                count++
            }
            if (count >= 500) break
        }
        return count
    }

    private val VIDEO_EXT = arrayOf(
        ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".webm", ".flv", ".m4v", ".ts", ".mpg", ".mpeg", ".m2ts", ".vob", ".3gp", ".iso"
    )
    private val OTHER_MEDIA_EXT = arrayOf(
        ".mp3", ".flac", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".wma", ".alac", ".aiff", ".ape", ".dsf",
        ".jpg", ".jpeg", ".png", ".webp", ".epub", ".cbz", ".cbr", ".pdf"
    )

    @JvmStatic
    fun isVideoFile(name: String?): Boolean {
        if (name == null) return false
        val n = name.lowercase(Locale.ROOT)
        return VIDEO_EXT.any { n.endsWith(it) }
    }

    @JvmStatic
    fun isMediaFile(name: String?): Boolean {
        if (name == null) return false
        val n = name.lowercase(Locale.ROOT)
        return VIDEO_EXT.any { n.endsWith(it) } || OTHER_MEDIA_EXT.any { n.endsWith(it) }
    }

    @JvmStatic
    fun formatCapacity(freeBytes: Long, totalBytes: Long): String {
        if (totalBytes <= 0) return "Available"
        val gb = 1024.0 * 1024.0 * 1024.0
        return String.format(Locale.ROOT, "%.1f GB free of %.1f GB", freeBytes / gb, totalBytes / gb)
    }
}
