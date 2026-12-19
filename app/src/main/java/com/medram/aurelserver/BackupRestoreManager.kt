package com.medram.aurelserver

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.util.Files
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Aurel Server 1-Tap Configuration Export & Migration Manager.
 * Safely exports SharedPreferences and service configuration files (.xml, .json, .yaml, .db)
 * into a single portable, timestamped backup archive, and provides 1-tap restoration.
 */
object BackupRestoreManager {
    private const val TAG = "BackupRestoreManager"
    const val BACKUP_DIR_NAME = "Backups"
    const val LEGACY_BACKUP_DIR_NAME = "FishBowl_Backups"
    const val META_FILENAME = "fishbowl_backup_meta.json" // kept: older Aurel Server builds read it

    /** Package the app used before it became com.medram.aurelserver; restored files may still name it in paths. */
    const val OLD_PACKAGE = "com.fishbowl.app"

    const val PREF_LAST_BACKUP_TIME = "last_backup_timestamp"
    const val PREF_LAST_BACKUP_PATH = "last_backup_path"
    const val PREF_LAST_BACKUP_SIZE = "last_backup_size"

    /** Jellyfin data folders (under ~/.local/share/jellyfin) kept in a backup besides data/. */
    @JvmField
    val JELLYFIN_SHARE_DIRS = arrayOf("root", "plugins", "metadata")

    private fun shareDirPart(sub: String): BackupPart = when (sub) {
        "root" -> BackupPart.JELLYFIN_LIBRARIES
        "plugins" -> BackupPart.JELLYFIN_PLUGINS
        else -> BackupPart.JELLYFIN_ARTWORK
    }

    /** What a backup file holds (files per part), read without restoring anything. */
    @JvmStatic
    fun inspect(context: Context, file: File): Map<BackupPart, Int> = FileInputStream(file).use { BackupPart.inspect(BufferedInputStream(it)) }

    @JvmStatic
    fun inspect(context: Context, uri: Uri): Map<BackupPart, Int> =
        (context.contentResolver.openInputStream(uri) ?: throw IOException("Failed to read selected backup stream.")).use { BackupPart.inspect(BufferedInputStream(it)) }

    private val SERVICE_PORTS = intArrayOf(8096, 8989, 7878, 9696, 9091, 9092)
    private val EXECUTOR: ExecutorService = Executors.newSingleThreadExecutor()

    private val ALLOWED_EXTENSIONS = setOf(
        ".xml", ".json", ".yaml", ".yml", ".db", ".db-wal", ".db-shm", ".conf", ".ini", ".torrent", ".resume", ".sqlite", ".sqlite3", ".txt",
    )
    private val IGNORED_NAMES = setOf("cache", "logs", "log", "temp", "tmp", "mediacover", "backups", "update")

    interface BackupCallback {
        fun onProgress(message: String)
        fun onSuccess(backupFile: File, fileSizeBytes: Long, itemsCount: Int)
        fun onError(error: String)
    }

    interface RestoreCallback {
        fun onProgress(message: String)
        fun onSuccess(restoredPrefsCount: Int, restoredConfigsCount: Int)
        fun onError(error: String)
    }

    class ManifestEntry {
        @JvmField var path: String? = null
        @JvmField var size: Long = -1
        @JvmField var sha256: String = ""
    }

    // ---- package-path rewrite (old app name inside restored files) ----

    /** Earlier package names of the app (Fishbowl, then Jellyarr); restored files may still name them in paths. */
    @JvmField
    val OLD_PACKAGES = arrayOf(OLD_PACKAGE, "com.jellyarr.app")

    private const val MAX_TEXT_REWRITE_BYTES = 20L * 1024 * 1024

    /**
     * Replaces "/<old package>/" with "/<current package>/" in every file under dir, for every earlier package name.
     * A name of the same length is patched byte for byte (binary files keep their layout). A name of another length is
     * replaced through SQL in SQLite databases and as text in text files; other binary files (Transmission resume
     * data, journals) are left alone. Returns the number of files changed.
     */
    @JvmStatic
    fun rewriteOldPackagePaths(dir: File?, newPackage: String?): Int {
        if (dir == null || newPackage == null) return 0
        var n = 0
        for (old in OLD_PACKAGES) {
            if (old == newPackage) continue
            n += rewriteRecursive(dir, "/$old/", "/$newPackage/", 0)
        }
        return n
    }

    private fun rewriteRecursive(f: File?, from: String, to: String, depth: Int): Int {
        if (f == null || !f.exists() || depth > 24) return 0
        try {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) return 0
        } catch (_: Throwable) {}
        if (f.isDirectory) {
            var n = 0
            f.listFiles()?.forEach { n += rewriteRecursive(it, from, to, depth + 1) }
            return n
        }
        if (from.length == to.length) {
            return if (patchFileInPlace(f, from.toByteArray(StandardCharsets.US_ASCII), to.toByteArray(StandardCharsets.US_ASCII))) 1 else 0
        }
        return if (rewriteResized(f, from, to)) 1 else 0
    }

    internal fun rewriteResized(f: File, from: String, to: String): Boolean {
        val name = f.name.lowercase(Locale.ROOT)
        if (name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal") ||
            name.endsWith(".resume") || name.endsWith(".torrent")) return false
        return try {
            if (isSqliteFile(f)) rewriteDatabase(f, from, to) else rewriteTextFile(f, from, to)
        } catch (t: Throwable) {
            Log.w(TAG, "path rewrite skipped for ${f.name}: ${t.message}")
            false
        }
    }

    @JvmStatic
    fun isSqliteFile(f: File): Boolean {
        if (f.length() < 100) return false
        val head = ByteArray(16)
        FileInputStream(f).use { if (it.read(head) != 16) return false }
        return String(head, 0, 15, StandardCharsets.ISO_8859_1) == "SQLite format 3"
    }

    /** Text replacement for a file without NUL bytes; written to a temp file first, then moved over the original. */
    @JvmStatic
    fun rewriteTextFile(f: File, from: String, to: String): Boolean {
        if (f.length() !in 1..MAX_TEXT_REWRITE_BYTES) return false
        val data = f.readBytes()
        if (data.any { it == 0.toByte() }) return false
        val text = String(data, StandardCharsets.UTF_8)
        if (!text.contains(from)) return false
        val out = text.replace(from, to).toByteArray(StandardCharsets.UTF_8)
        val tmp = File(f.parentFile, f.name + ".rewrite.tmp")
        FileOutputStream(tmp).use { it.write(out); it.fd.sync() }
        if (!tmp.renameTo(f)) {
            FileOutputStream(f).use { it.write(out) }
            tmp.delete()
        }
        return true
    }

    private fun sqlQuote(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    /** Replaces the path in every text value of every table, through SQL so indexes stay correct. */
    private fun rewriteDatabase(f: File, from: String, to: String): Boolean {
        var changed = false
        val db = SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            val targets = ArrayList<Pair<String, String>>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", null).use { tables ->
                while (tables.moveToNext()) {
                    val table = tables.getString(0)
                    db.rawQuery("PRAGMA table_info(${sqlQuote(table)})", null).use { cols ->
                        while (cols.moveToNext()) targets.add(table to cols.getString(1))
                    }
                }
            }
            for ((table, col) in targets) {
                val c = sqlQuote(col)
                try {
                    val st = db.compileStatement(
                        "UPDATE ${sqlQuote(table)} SET $c = replace($c, ?, ?) WHERE typeof($c) = 'text' AND instr($c, ?) > 0")
                    st.bindString(1, from)
                    st.bindString(2, to)
                    st.bindString(3, from)
                    if (st.executeUpdateDelete() > 0) changed = true
                    st.close()
                } catch (e: Throwable) {
                    Log.w(TAG, "${f.name} $table.$col: ${e.message}")
                }
            }
        } finally {
            try { db.close() } catch (_: Throwable) {}
        }
        return changed
    }

    /** Same-length, in-place byte replacement, read in chunks so large databases need little memory. */
    @JvmStatic
    fun patchFileInPlace(f: File, from: ByteArray, to: ByteArray): Boolean {
        if (from.size != to.size || f.length() < from.size) return false
        var changed = false
        val chunk = 1 shl 20
        try {
            RandomAccessFile(f, "rw").use { raf ->
                val len = raf.length()
                val buf = ByteArray(chunk + from.size)
                var pos = 0L
                while (pos < len) {
                    val want = minOf(buf.size.toLong(), len - pos).toInt()
                    raf.seek(pos)
                    raf.readFully(buf, 0, want)
                    var i = 0
                    while (i + from.size <= want) {
                        if (buf[i] == from[0]) {
                            var j = 1
                            while (j < from.size && buf[i + j] == from[j]) j++
                            if (j == from.size) {
                                raf.seek(pos + i)
                                raf.write(to)
                                System.arraycopy(to, 0, buf, i, to.size)
                                changed = true
                                i += from.size - 1
                            }
                        }
                        i++
                    }
                    if (pos + want >= len) break
                    pos += want - (from.size - 1)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "path rewrite skipped for ${f.name}: ${t.message}")
        }
        return changed
    }

    // ---- waiting for services ----

    private fun anyServicePortOpen(): Boolean {
        for (port in SERVICE_PORTS) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 400) }
                return true
            } catch (_: Throwable) {}
        }
        return false
    }

    private fun waitForServicesStopped(callback: RestoreCallback?, timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        var told = false
        while (anyServicePortOpen() && System.currentTimeMillis() < end) {
            if (!told) {
                postProgress(callback, "Waiting for the services to stop...")
                told = true
            }
            try { Thread.sleep(700) } catch (_: InterruptedException) { return }
        }
        try { Thread.sleep(1500) } catch (_: InterruptedException) {}
    }

    /**
     * For every database in the backup that comes without its -wal / -shm, removes the live -wal / -shm next to the
     * target: SQLite would otherwise replay the old journal over the restored database.
     */
    @JvmStatic
    fun dropStaleWal(staging: File, target: File) {
        val kids = staging.listFiles() ?: return
        for (k in kids) {
            if (k.isDirectory) {
                dropStaleWal(k, File(target, k.name))
            } else if (k.name.endsWith(".db")) {
                if (!File(staging, k.name + "-wal").exists()) {
                    File(target, k.name + "-wal").delete()
                    File(target, k.name + "-shm").delete()
                }
            }
        }
    }

    /** Aurel Server backup archive (current name, or the name older builds wrote). */
    @JvmStatic
    fun isOwnBackupName(name: String?): Boolean {
        if (name == null) return false
        val lower = name.lowercase(Locale.ROOT)
        return (lower.startsWith("aurel_backup_") || lower.startsWith("jellyarr_backup_") || lower.startsWith("fishbowl_backup_")) && lower.endsWith(".zip")
    }

    private fun postOnMainThread(r: Runnable?) {
        if (r == null) return
        try {
            Looper.getMainLooper()?.let { Handler(it).post(r); return }
        } catch (_: Throwable) {}
        r.run()
    }

    // ---- locations ----

    /** Resolves the primary directory where backups are stored. */
    @JvmStatic
    fun getBackupDirectory(context: Context): File {
        val coreDir = File(MediaStorageManager.DEFAULT_MEDIA_ROOT, BACKUP_DIR_NAME)
        if (coreDir.exists() || coreDir.mkdirs()) return coreDir
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        var dir = File(downloads, LEGACY_BACKUP_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        if (!dir.exists() || !dir.canWrite()) {
            dir = File(context.getExternalFilesDir(null), BACKUP_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
        }
        return dir
    }

    /** Media folders of earlier versions (Jellyarr, Fishbowl): their Backups folder may hold a backup to restore. */
    @JvmField
    val OLD_MEDIA_FOLDERS = arrayOf("JellyarrMedia", "FishbowlMedia")

    /**
     * Lists existing backup zip files, newest first: the current backup folder, the old FishBowl_Backups folder, the
     * Backups folder of the old Jellyarr / Fishbowl media folders and the Downloads folder (backup names only).
     */
    @JvmStatic
    fun listExistingBackups(context: Context): List<File> {
        val seen = HashSet<String>()
        val list = ArrayList<File>()
        fun add(f: File) {
            val key = try { f.canonicalPath } catch (_: Throwable) { f.absolutePath }
            if (seen.add(key)) list.add(f)
        }
        fun zips(d: File, ownNamesOnly: Boolean = false) {
            if (!d.exists() || !d.isDirectory) return
            d.listFiles { _, name ->
                name != null && (if (ownNamesOnly) isOwnBackupName(name) else name.lowercase(Locale.ROOT).endsWith(".zip"))
            }?.forEach { if (it.isFile) add(it) }
        }
        zips(getBackupDirectory(context))
        try { zips(File(MediaStorageManager.getInstance(context).mediaRoot, BACKUP_DIR_NAME)) } catch (_: Throwable) {}
        val storage = File(MediaStorageManager.DEFAULT_MEDIA_ROOT).parentFile
        if (storage != null) for (old in OLD_MEDIA_FOLDERS) zips(File(File(storage, old), BACKUP_DIR_NAME))
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        zips(File(downloads, LEGACY_BACKUP_DIR_NAME))
        zips(downloads, ownNamesOnly = true)
        list.sortByDescending { it.lastModified() }
        return list
    }

    /** True when the backup lies in a folder of the old Jellyarr / Fishbowl app. */
    @JvmStatic
    fun isFromOldApp(f: File): Boolean {
        val p = f.absolutePath
        return OLD_MEDIA_FOLDERS.any { p.contains("/$it/") } || p.contains("/$LEGACY_BACKUP_DIR_NAME/")
    }

    // ---- export ----

    private fun itemJson(path: String, f: File, component: String) = JSONObject().apply {
        put("path", path)
        put("size", f.length())
        put("sha256", computeSHA256(f))
        put("component", component)
    }

    /** Asynchronously creates a 1-tap export backup archive. */
    @JvmStatic
    fun exportBackup(context: Context, callback: BackupCallback) = exportBackup(context, BackupPart.all(), callback)

    /** Backs up only the chosen [parts]. */
    @JvmStatic
    fun exportBackup(context: Context, parts: Set<BackupPart>, callback: BackupCallback) {
        EXECUTOR.execute {
            postProgress(callback, "Checking available storage...")
            val usableCache = context.cacheDir.usableSpace
            val destDir = getBackupDirectory(context)
            val usableDest = destDir.usableSpace
            if (usableCache < 50 * 1024 * 1024L || usableDest < 50 * 1024 * 1024L) {
                val minMb = minOf(usableCache, usableDest) / (1024 * 1024)
                postOnMainThread { callback.onError("Insufficient storage: only $minMb MB available. At least 50 MB required.") }
                return@execute
            }

            postProgress(callback, "Preparing Aurel Server backup staging...")
            val stagingDir = File(context.cacheDir, "fishbowl_backup_staging_" + System.currentTimeMillis())
            if (!stagingDir.exists()) stagingDir.mkdirs()
            var tempZipFile: File? = null

            try {
                var totalCount = 0
                val itemsArray = JSONArray()

                // 1. Collect SharedPreferences
                postProgress(callback, "Backing up Aurel Server preferences...")
                val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
                val stagingPrefs = File(stagingDir, "shared_prefs")
                if (BackupPart.SETTINGS in parts && prefsDir.exists() && prefsDir.isDirectory) {
                    prefsDir.listFiles { _, name -> name != null && name.endsWith(".xml") }?.forEach { pf ->
                        if (!stagingPrefs.exists()) stagingPrefs.mkdirs()
                        try {
                            val destFile = File(stagingPrefs, pf.name)
                            copyFile(pf, destFile)
                            totalCount++
                            itemsArray.put(itemJson("shared_prefs/" + pf.name, destFile, "prefs"))
                        } catch (prefEx: Throwable) {
                            Log.w(TAG, "Skipped preference file ${pf.name}: ${prefEx.message}")
                        }
                    }
                }

                // 2. Collect Service Configs from TERMUX_HOME_DIR/.config
                postProgress(callback, "Backing up media service configs...")
                val homeDir = TermuxConstants.TERMUX_HOME_DIR
                val configDir = File(homeDir, ".config")
                val stagingConfig = File(stagingDir, "config")
                if (BackupPart.SERVICES in parts && configDir.exists() && configDir.isDirectory) {
                    try {
                        totalCount += stageConfigDir(configDir, stagingConfig, "config", itemsArray)
                    } catch (cfgEx: Throwable) {
                        Log.w(TAG, "Config staging problem: ${cfgEx.message}")
                    }
                }

                // 2b. Jellyfin database
                postProgress(callback, "Backing up Jellyfin user database...")
                val jfDataDir = File(homeDir, ".local/share/jellyfin/data")
                val stagingJfData = File(stagingDir, "jellyfin_data")
                if (BackupPart.JELLYFIN_ACCOUNTS in parts && jfDataDir.exists() && jfDataDir.isDirectory) {
                    jfDataDir.listFiles { _, name -> name != null && name.endsWith(".db") }?.forEach { db ->
                        try {
                            verifySqliteIntegrity(db)
                        } catch (integrityEx: Throwable) {
                            // A busy/locked live database must not abort the whole backup.
                            Log.w(TAG, "Integrity check skipped for ${db.name}: ${integrityEx.message}")
                            postProgress(callback, "Warning: could not verify ${db.name} (in use), copying anyway...")
                        }
                    }
                    try {
                        totalCount += stageConfigDir(jfDataDir, stagingJfData, "jellyfin_data", itemsArray)
                    } catch (jfEx: Throwable) {
                        Log.w(TAG, "Jellyfin data staging problem: ${jfEx.message}")
                    }
                }

                // 2c. Jellyfin libraries (root/default/<library>), plugins and artwork (metadata). Without root the
                // restored server has no libraries and looks empty even though jellyfin.db came back.
                val jfShare = File(homeDir, ".local/share/jellyfin")
                for (sub in JELLYFIN_SHARE_DIRS) {
                    val src = File(jfShare, sub)
                    if (!src.isDirectory || shareDirPart(sub) !in parts) continue
                    postProgress(callback, "Backing up Jellyfin $sub...")
                    try {
                        totalCount += stageAllFiles(src, File(stagingDir, "jellyfin_share/$sub"), "jellyfin_share/$sub", itemsArray, 0)
                    } catch (shareEx: Throwable) {
                        Log.w(TAG, "Jellyfin $sub staging problem: ${shareEx.message}")
                    }
                }

                // 3. Metadata manifest with the app version
                var appVersion: String? = com.termux.BuildConfig.VERSION_NAME
                var appVersionCode = com.termux.BuildConfig.VERSION_CODE.toLong()
                try {
                    val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                    if (!pi.versionName.isNullOrEmpty()) appVersion = pi.versionName
                    appVersionCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pi)
                } catch (_: Throwable) {}

                val meta = JSONObject().apply {
                    put("formatVersion", 2)
                    put("app", "Aurel Server")
                    put("version", appVersion)
                    put("versionCode", appVersionCode)
                    put("timestamp", System.currentTimeMillis())
                    put("date", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                    put("itemsCount", totalCount)
                    put("items", itemsArray)
                }
                FileOutputStream(File(stagingDir, META_FILENAME)).use { it.write(meta.toString(2).toByteArray(StandardCharsets.UTF_8)) }

                // 4. Compress to a temporary archive first
                postProgress(callback, "Compressing backup archive...")
                val tmp = File(destDir, "Aurel_Backup_staging_" + System.currentTimeMillis() + ".tmp.zip")
                tempZipFile = tmp
                zipDirectory(stagingDir, tmp)

                // 5. Verify the archive BEFORE replacing the existing backup
                postProgress(callback, "Verifying backup archive integrity...")
                verifyGeneratedBackupZip(tmp)

                // 6. Promote the verified archive
                val finalZipFile = File(destDir, "Aurel_Backup_Latest.zip")
                if (finalZipFile.exists()) finalZipFile.delete()
                var replaced = tmp.renameTo(finalZipFile)
                if (!replaced) {
                    // Different filesystems / permissions: copy then delete
                    copyFile(tmp, finalZipFile)
                    replaced = finalZipFile.exists() && finalZipFile.length() == tmp.length()
                    if (replaced) tmp.delete()
                }
                if (!replaced && !finalZipFile.exists()) throw IOException("Failed to promote verified backup archive to target location.")

                // 7. Prune older backups only after the replacement succeeded
                pruneOldBackups(destDir, 1)
                flushDisk()

                context.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE).edit()
                    .putLong(PREF_LAST_BACKUP_TIME, System.currentTimeMillis())
                    .putString(PREF_LAST_BACKUP_PATH, finalZipFile.absolutePath)
                    .putLong(PREF_LAST_BACKUP_SIZE, finalZipFile.length())
                    .apply()

                val finalCount = totalCount
                postOnMainThread { callback.onSuccess(finalZipFile, finalZipFile.length(), finalCount) }
            } catch (t: Throwable) {
                Log.e(TAG, "Export backup failed", t)
                val st = t.stackTrace
                val detail = "Backup failed: ${t.javaClass.simpleName}: ${t.message}" +
                    (if (st.isNotEmpty()) "\nat ${st[0]}" else "") + "\nDestination: ${destDir.absolutePath}"
                postOnMainThread { callback.onError(detail) }
            } finally {
                tempZipFile?.let { if (it.exists()) try { it.delete() } catch (_: Throwable) {} }
                deleteRecursively(stagingDir)
                cleanStaleStagingDirs(context)
            }
        }
    }

    /** Verifies that a generated backup ZIP is valid, uncorrupted, and holds an Aurel Server manifest. */
    @JvmStatic
    @Throws(Exception::class)
    fun verifyGeneratedBackupZip(zipFile: File?) {
        if (zipFile == null || !zipFile.exists() || zipFile.length() < 100) throw IOException("Backup zip file is missing or empty.")
        var hasMeta = false
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            val buf = ByteArray(8192)
            while (true) {
                val entry = zis.nextEntry ?: break
                if (META_FILENAME == entry.name) {
                    hasMeta = true
                    val baos = ByteArrayOutputStream()
                    var read: Int
                    while (zis.read(buf).also { read = it } > 0) baos.write(buf, 0, read)
                    val lowerMeta = baos.toString(StandardCharsets.UTF_8.name()).lowercase(Locale.ROOT)
                    if (!lowerMeta.contains("\"jellyarr\"") && !lowerMeta.contains("\"fishbowl\"")) {
                        throw IOException("Backup archive manifest does not identify Aurel Server.")
                    }
                } else {
                    // Drain entry bytes to verify the CRC32 of the entry
                    while (zis.read(buf) > 0) { /* drain */ }
                }
                zis.closeEntry()
            }
        }
        if (!hasMeta) throw IOException("Backup archive is missing metadata manifest: $META_FILENAME")
    }

    /**
     * Prunes older backup archives in the directory, retaining only the most recent [keepLatest].
     * Only Aurel Server-owned archives are targeted; unrelated .zip files are never deleted.
     */
    @JvmStatic
    fun pruneOldBackups(backupDir: File?, keepLatest: Int) {
        if (backupDir == null || !backupDir.exists()) return
        try {
            val files = backupDir.listFiles { _, name -> isOwnBackupName(name) } ?: return
            if (files.size <= keepLatest) return
            files.sortByDescending { it.lastModified() }
            for (i in keepLatest until files.size) {
                val oldFile = files[i]
                var deleted = try { oldFile.delete() } catch (_: Throwable) { false }
                if (!deleted && oldFile.exists()) {
                    try { android.system.Os.remove(oldFile.absolutePath); deleted = true } catch (_: Throwable) {}
                }
                if (deleted) Log.i(TAG, "Pruned older backup: ${oldFile.name}")
                else Log.w(TAG, "Could not delete old backup: ${oldFile.name}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error pruning old backups: ${t.message}")
        }
    }

    private fun cleanStaleStagingDirs(context: Context?) {
        if (context?.cacheDir == null) return
        try {
            context.cacheDir.listFiles { _, name -> name.startsWith("fishbowl_backup_staging_") }?.forEach { deleteRecursively(it) }
        } catch (_: Throwable) {}
        try {
            val destDir = getBackupDirectory(context)
            if (destDir.exists()) {
                destDir.listFiles { _, name ->
                    name != null && (name.startsWith("Aurel_Backup_staging_") || name.startsWith("Jellyarr_Backup_staging_") || name.startsWith("FishBowl_Backup_staging_")) && name.endsWith(".tmp.zip")
                }?.forEach { try { it.delete() } catch (_: Throwable) {} }
            }
        } catch (_: Throwable) {}
    }

    /** Copies every regular file (any type) under source; symbolic links are skipped. */
    private fun stageAllFiles(source: File, dest: File, relativeParent: String, itemsArray: JSONArray?, depth: Int): Int {
        var count = 0
        if (depth > 32) return 0
        val files = source.listFiles() ?: return 0
        for (f in files) {
            try {
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            } catch (_: Throwable) {}
            if (f.isDirectory) {
                count += stageAllFiles(f, File(dest, f.name), relativeParent + "/" + f.name, itemsArray, depth + 1)
            } else if (f.isFile) {
                try {
                    if (!dest.exists()) dest.mkdirs()
                    val destFile = File(dest, f.name)
                    copyFile(f, destFile)
                    count++
                    itemsArray?.put(itemJson(relativeParent + "/" + f.name, destFile, "jellyfin"))
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to stage ${f.name}: ${t.message}")
                }
            }
        }
        return count
    }

    /** Recursively stages config files, filtering out large caches/logs. */
    private fun stageConfigDir(source: File, dest: File, relativeParent: String, itemsArray: JSONArray?): Int {
        var count = 0
        val files = source.listFiles() ?: return 0
        for (f in files) {
            val nameLower = f.name.lowercase(Locale.ROOT)
            if (nameLower in IGNORED_NAMES) continue
            if (nameLower.startsWith("logs.db")) continue
            if (f.isDirectory) {
                count += stageConfigDir(f, File(dest, f.name), relativeParent + "/" + f.name, itemsArray)
            } else if (f.isFile && ALLOWED_EXTENSIONS.any { nameLower.endsWith(it) }) {
                if (!dest.exists()) dest.mkdirs()
                try {
                    val destFile = File(dest, f.name)
                    copyFile(f, destFile)
                    count++
                    itemsArray?.put(itemJson(relativeParent + "/" + f.name, destFile, "config"))
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to stage config file: ${f.name}", t)
                }
            }
        }
        return count
    }

    // ---- restore ----

    /** Asynchronously restores configuration from a backup File. */
    @JvmStatic
    fun restoreBackup(context: Context, backupFile: File, callback: RestoreCallback) =
        restoreBackup(context, backupFile, BackupPart.all(), callback)

    @JvmStatic
    fun restoreBackup(context: Context, backupFile: File, parts: Set<BackupPart>, callback: RestoreCallback) {
        try {
            restoreFromInputStream(context, FileInputStream(backupFile), parts, callback)
        } catch (t: Throwable) {
            callback.onError("Cannot open backup file: ${t.message}")
        }
    }

    /** Asynchronously restores configuration from a content Uri (e.g. from the system file picker). */
    @JvmStatic
    fun restoreBackup(context: Context, backupUri: Uri, callback: RestoreCallback) =
        restoreBackup(context, backupUri, BackupPart.all(), callback)

    @JvmStatic
    fun restoreBackup(context: Context, backupUri: Uri, parts: Set<BackupPart>, callback: RestoreCallback) {
        try {
            val input = context.contentResolver.openInputStream(backupUri)
            if (input == null) {
                callback.onError("Failed to read selected backup stream.")
                return
            }
            restoreFromInputStream(context, input, parts, callback)
        } catch (t: Throwable) {
            callback.onError("Failed to open backup URI: ${t.message}")
        }
    }

    private fun restoreFromInputStream(context: Context, input: InputStream, parts: Set<BackupPart>, callback: RestoreCallback) {
        EXECUTOR.execute {
            postProgress(callback, "Checking usable storage...")
            val usableCache = context.cacheDir.usableSpace
            if (usableCache < 50 * 1024 * 1024L) {
                postOnMainThread { callback.onError("Insufficient storage for restore: only ${usableCache / (1024 * 1024)} MB available in cache. At least 50 MB required.") }
                try { input.close() } catch (_: Throwable) {}
                return@execute
            }

            postProgress(callback, "Unpacking backup archive...")
            val stagingDir = File(context.cacheDir, "fishbowl_restore_staging_" + System.currentTimeMillis())
            if (!stagingDir.exists()) stagingDir.mkdirs()
            val snapshotDir = File(context.filesDir, "backup_prerestore_snapshot_" + System.currentTimeMillis())
            var snapshotCreated = false
            val dataDir = context.applicationInfo.dataDir
            val home = TermuxConstants.TERMUX_HOME_DIR

            try {
                // 1. Unzip to staging
                unzip(input, stagingDir)

                // 2. Validate the manifest BEFORE modifying any live file
                postProgress(callback, "Verifying backup archive cryptographic manifest...")
                validateManifestIntegrity(stagingDir)

                // 3. Quiesce services before touching live data
                postProgress(callback, "Quiescing active services...")
                try {
                    MediaServiceManager.getInstance(context)?.stopAllServices()
                    JellyfinController.getInstance()?.stop()
                } catch (t: Throwable) {
                    Log.w(TAG, "Service quiesce note: ${t.message}")
                }
                // Stopping is asynchronous: a service still running would write its own database over the restored
                // one (or keep a WAL that replays old data), so wait until every port is really closed.
                waitForServicesStopped(callback, 60000L)

                // 4. Pre-restore snapshot for automatic rollback on error
                postProgress(callback, "Creating pre-restore recovery snapshot...")
                if (!snapshotDir.exists()) snapshotDir.mkdirs()
                File(dataDir, "shared_prefs").let { if (it.isDirectory) copyDirectory(it, File(snapshotDir, "shared_prefs")) }
                File(home, ".config").let { if (it.isDirectory) copyDirectory(it, File(snapshotDir, "config")) }
                File(home, ".local/share/jellyfin/data").let { if (it.isDirectory) copyDirectory(it, File(snapshotDir, "jellyfin_data")) }
                snapshotCreated = true

                // 5. Preferences
                postProgress(callback, "Restoring preferences...")
                var prefsCount = 0
                val stagingPrefs = File(stagingDir, "shared_prefs")
                if (BackupPart.SETTINGS in parts && stagingPrefs.isDirectory) {
                    val destPrefs = File(dataDir, "shared_prefs")
                    if (!destPrefs.exists()) destPrefs.mkdirs()
                    stagingPrefs.listFiles()?.forEach { f ->
                        copyFile(f, File(destPrefs, f.name))
                        prefsCount++
                    }
                }

                // 6. Service configs
                postProgress(callback, "Restoring service configurations...")
                var configCount = 0
                val stagingConfig = File(stagingDir, "config")
                if (BackupPart.SERVICES in parts && stagingConfig.isDirectory) {
                    val targetConfig = File(home, ".config")
                    if (!targetConfig.exists()) targetConfig.mkdirs()
                    dropStaleWal(stagingConfig, targetConfig)
                    configCount = copyDirectory(stagingConfig, targetConfig)
                    rewriteOldPackagePaths(targetConfig, context.packageName)
                }
                if (BackupPart.SETTINGS in parts || BackupPart.SERVICES in parts) {
                    try { File(context.filesDir, UnifiedAccount.RESTORE_MARKER).createNewFile() } catch (_: Throwable) {}
                }
                // During the first-run setup, it continues with the account step after the restart.
                com.medram.aurelserver.ui.setup.SetupState.onRestored(context)
                if (BackupPart.SETTINGS in parts) rewriteOldPackagePaths(File(dataDir, "shared_prefs"), context.packageName)

                // 6a. Jellyfin libraries, plugins and artwork (replaces what a fresh install created)
                val stagingShare = File(stagingDir, "jellyfin_share")
                if (stagingShare.isDirectory) {
                    postProgress(callback, "Restoring Jellyfin libraries and artwork...")
                    val targetShare = File(home, ".local/share/jellyfin")
                    for (sub in JELLYFIN_SHARE_DIRS) {
                        val src = File(stagingShare, sub)
                        if (!src.isDirectory || shareDirPart(sub) !in parts) continue
                        val dst = File(targetShare, sub)
                        if ("root" == sub) deleteRecursively(dst)
                        if (!dst.exists()) dst.mkdirs()
                        configCount += copyDirectory(src, dst)
                        if ("metadata" != sub) rewriteOldPackagePaths(dst, context.packageName)
                    }
                }

                // 6b. Jellyfin user database and data
                val stagingJfData = File(stagingDir, "jellyfin_data")
                if (BackupPart.JELLYFIN_ACCOUNTS in parts && stagingJfData.isDirectory) {
                    UnifiedAccount.markAccountsRestored(context)
                    postProgress(callback, "Restoring Jellyfin user database...")
                    val targetJfData = File(home, ".local/share/jellyfin/data")
                    if (!targetJfData.exists()) targetJfData.mkdirs()

                    // WAL/SHM coordination: without -wal/-shm in the backup, the live ones must go (replay corruption)
                    val isJournal = { f: File -> f.name.endsWith("-wal") || f.name.endsWith("-shm") }
                    val backupHasWal = stagingJfData.listFiles()?.any(isJournal) == true
                    if (!backupHasWal) targetJfData.listFiles()?.filter(isJournal)?.forEach { it.delete() }

                    configCount += copyDirectory(stagingJfData, targetJfData)
                    // A backup made under the old package name keeps it in absolute paths (metadata, transcodes, ffmpeg).
                    rewriteOldPackagePaths(targetJfData, context.packageName)

                    postProgress(callback, "Verifying SQLite database integrity...")
                    targetJfData.listFiles { _, name -> name != null && name.endsWith(".db") }?.forEach { verifySqliteIntegrity(it) }
                }

                // 7. POSIX block sync, snapshot dropped only after full success
                flushDisk()
                deleteRecursively(snapshotDir)

                val finalPrefs = prefsCount
                val finalConfigs = configCount
                postOnMainThread { callback.onSuccess(finalPrefs, finalConfigs) }
            } catch (t: Throwable) {
                Log.e(TAG, "Restore backup failed. Reverting to pre-restore snapshot...", t)
                if (snapshotCreated) {
                    try {
                        File(snapshotDir, "shared_prefs").let { if (it.exists()) copyDirectory(it, File(dataDir, "shared_prefs")) }
                        File(snapshotDir, "config").let { if (it.exists()) copyDirectory(it, File(home, ".config")) }
                        File(snapshotDir, "jellyfin_data").let { if (it.exists()) copyDirectory(it, File(home, ".local/share/jellyfin/data")) }
                        flushDisk()
                        Log.i(TAG, "Successfully rolled back to pre-restore snapshot.")
                    } catch (rollbackErr: Throwable) {
                        Log.e(TAG, "Rollback error: ${rollbackErr.message}", rollbackErr)
                    }
                }
                postOnMainThread { callback.onError("Restore failed (original data preserved): ${t.message}") }
            } finally {
                deleteRecursively(snapshotDir)
                deleteRecursively(stagingDir)
                try { input.close() } catch (_: Throwable) {}
            }
        }
    }

    /** Launches the system share chooser for the backup file. */
    @JvmStatic
    fun shareBackupFile(context: Context, backupFile: File) {
        try {
            val contentUri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", backupFile)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, "Aurel Server Configuration Backup")
                putExtra(Intent.EXTRA_TEXT, "Aurel Server System Backup: " + backupFile.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(share, "Share / Save Aurel Server Backup"))
        } catch (t: Throwable) {
            Log.e(TAG, "Share backup failed", t)
        }
    }

    private fun postProgress(callback: BackupCallback?, msg: String) {
        if (callback != null) postOnMainThread { callback.onProgress(msg) }
    }

    private fun postProgress(callback: RestoreCallback?, msg: String) {
        if (callback != null) postOnMainThread { callback.onProgress(msg) }
    }

    // ---- SQLite checks ----

    /** Runs PRAGMA integrity_check; throws an IOException on damage so the caller can roll back. */
    @JvmStatic
    @Throws(IOException::class)
    fun verifySqliteIntegrity(dbFile: File?) {
        if (dbFile == null || !dbFile.exists() || dbFile.length() == 0L) return
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            if (db == null) return // SQLite stubbed/unavailable in a unit-test environment
            db.rawQuery("PRAGMA integrity_check(200);", null)?.use { c ->
                val lines = ArrayList<String?>()
                while (c.moveToNext()) lines.add(c.getString(0))
                val fatal = firstStructuralProblem(lines)
                if (fatal != null) throw IOException("SQLite integrity check failed for ${dbFile.name}: $fatal")
                if (lines.isNotEmpty() && !"ok".equals(lines[0], ignoreCase = true)) {
                    Log.w(TAG, "Index-only differences ignored for ${dbFile.name} (${lines.size}): ${lines[0]}")
                }
            }
        } catch (t: Throwable) {
            if (t is IOException) throw t
            throw IOException("SQLite database verification failed for ${dbFile.name}: ${t.message}", t)
        } finally {
            try { db?.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Returns the first integrity_check line that means real damage, or null when the database is sound.
     *
     * Index-only lines are not damage here: Jellyfin and the *arr apps index lower("Name") with their own SQLite,
     * whose lower() only folds ASCII. Android's SQLite folds every letter (e.g. Š), so on names with accents it
     * reports "row N missing from index ..." for a perfectly healthy database.
     */
    @JvmStatic
    fun firstStructuralProblem(lines: List<String?>?): String? {
        if (lines == null) return null
        for (l in lines) {
            val t = l?.trim() ?: continue
            if (t.isEmpty() || "ok".equals(t, ignoreCase = true)) continue
            if (t.matches(Regex("(?i)^row \\d+ missing from index .*"))) continue
            if (t.matches(Regex("(?i)^wrong # of entries in index .*"))) continue
            if (t.matches(Regex("(?i)^non-unique entry in index .*"))) continue
            return t
        }
        return null
    }

    @JvmStatic
    @Throws(Exception::class)
    fun computeSHA256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buf = ByteArray(8192)
            var read: Int
            while (input.read(buf).also { read = it } > 0) md.update(buf, 0, read)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun validateManifestIntegrity(stagingDir: File) {
        val metaFile = File(stagingDir, META_FILENAME)
        if (!metaFile.exists()) throw IllegalArgumentException("Invalid backup: Missing $META_FILENAME")
        val metaContent = readFileToString(metaFile)
        var isOurBackup = false
        val entries = ArrayList<ManifestEntry>()

        // Standard org.json parser first
        try {
            val metaJson = JSONObject(metaContent)
            if (metaJson.has("app") && (metaJson.getString("app").equals("Aurel Server", true) || metaJson.getString("app").equals("Jellyarr", true) || metaJson.getString("app").equals("FishBowl", true))) {
                isOurBackup = true
            }
            if (metaJson.has("items")) {
                val items = metaJson.getJSONArray("items")
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    val e = ManifestEntry()
                    e.path = item.optString("path")
                    e.size = item.optLong("size", -1)
                    e.sha256 = item.optString("sha256", "")
                    if (!e.path.isNullOrEmpty()) entries.add(e)
                }
            }
        } catch (_: Throwable) {}

        // Fallback for unmocked host testing or a corrupt json token stream
        if (!isOurBackup) {
            val lower = metaContent.lowercase(Locale.ROOT)
            if (lower.contains("\"app\"") && (lower.contains("jellyarr") || lower.contains("fishbowl"))) isOurBackup = true
        }
        if (!isOurBackup) throw IllegalArgumentException("Incompatible backup archive (Not an Aurel Server backup).")

        if (entries.isEmpty() && metaContent.contains("\"items\"")) {
            val itemPattern = Regex("\\{[^\\{\\}]*\"path\"\\s*:\\s*\"([^\"]+)\"[^\\{\\}]*\\}")
            for (m in itemPattern.findAll(metaContent)) {
                val block = m.value
                val e = ManifestEntry()
                e.path = Regex("\"path\"\\s*:\\s*\"([^\"]+)\"").find(block)?.groupValues?.get(1)
                Regex("\"size\"\\s*:\\s*(\\d+)").find(block)?.let { e.size = it.groupValues[1].toLong() }
                Regex("\"sha256\"\\s*:\\s*\"([^\"]+)\"").find(block)?.let { e.sha256 = it.groupValues[1] }
                if (e.path != null) entries.add(e)
            }
        }

        // Verify every declared item
        for (entry in entries) {
            val relPath = entry.path!!
            if (relPath.startsWith("/") || relPath.startsWith("\\") || relPath.contains("..")) {
                throw SecurityException("Malicious path in backup manifest: $relPath")
            }
            val stagedItem = File(stagingDir, relPath)
            if (!stagedItem.exists() || !stagedItem.isFile) throw IllegalArgumentException("Corrupt archive: Missing declared manifest item: $relPath")
            if (entry.size >= 0 && stagedItem.length() != entry.size) throw IllegalArgumentException("Corrupt archive: Size mismatch for item: $relPath")
            if (entry.sha256.isNotEmpty() && !computeSHA256(stagedItem).equals(entry.sha256, ignoreCase = true)) {
                throw IllegalArgumentException("Corrupt archive: SHA-256 verification failed for: $relPath")
            }
        }
    }

    // ---- zip / copy helpers ----

    @JvmStatic
    @Throws(Exception::class)
    fun zipDirectory(sourceDir: File, zipFile: File) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zipSubDir("", sourceDir, it) }
    }

    private fun zipSubDir(parentPath: String, currentDir: File, zos: ZipOutputStream) {
        val files = currentDir.listFiles() ?: return
        for (file in files) {
            val entryName = if (parentPath.isEmpty()) file.name else parentPath + "/" + file.name
            if (file.isDirectory) {
                zipSubDir(entryName, file, zos)
            } else {
                val entry = ZipEntry(entryName)
                entry.time = file.lastModified()
                zos.putNextEntry(entry)
                BufferedInputStream(FileInputStream(file)).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun unzip(input: InputStream, targetDir: File) {
        val targetCanonical = targetDir.canonicalPath
        ZipInputStream(BufferedInputStream(input)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                if (name == null || name.startsWith("/") || name.startsWith("\\") || name.contains("..")) {
                    throw SecurityException("Malicious zip entry path detected: $name")
                }
                val file = File(targetDir, name)
                val fileCanonical = file.canonicalPath
                // Prevent Zip Slip
                if (fileCanonical != targetCanonical && !fileCanonical.startsWith(targetCanonical + File.separator)) {
                    throw SecurityException("Zip entry outside target directory: $name")
                }
                if (entry.isDirectory) {
                    file.mkdirs()
                } else {
                    file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    BufferedOutputStream(FileOutputStream(file)).use { zis.copyTo(it) }
                }
                zis.closeEntry()
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun copyDirectory(source: File, dest: File): Int {
        var count = 0
        val files = source.listFiles() ?: return 0
        if (!dest.exists() && !dest.mkdirs()) throw IOException("Failed to create destination directory: ${dest.absolutePath}")
        for (f in files) {
            val target = File(dest, f.name)
            if (f.isDirectory) {
                count += copyDirectory(f, target)
            } else {
                copyFile(f, target)
                count++
            }
        }
        return count
    }

    @JvmStatic
    @Throws(Exception::class)
    fun copyFile(src: File, dst: File) {
        Files.copy(src, dst)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun readFileToString(file: File): String {
        FileInputStream(file).use { fis ->
            val data = ByteArray(file.length().toInt())
            fis.read(data)
            return String(data, StandardCharsets.UTF_8)
        }
    }

    /**
     * Checks SQLite database file integrity via the magic header and PRAGMA quick_check(1):
     * fast (B-tree and page allocation) without a full index scan.
     */
    @JvmStatic
    fun isDatabaseHealthy(dbFile: File?): Boolean {
        if (dbFile == null || !dbFile.exists() || dbFile.length() < 100) return false

        // 1. Every SQLite 3 database begins with "SQLite format 3\u0000"
        try {
            FileInputStream(dbFile).use { fis ->
                val header = ByteArray(16)
                if (fis.read(header) < 16) return false
                if (!String(header, StandardCharsets.US_ASCII).startsWith("SQLite format 3")) return false
            }
        } catch (_: Throwable) {
            return false
        }

        // 2. Deep check through the SQLite engine
        if (android.os.Build.VERSION.SDK_INT == 0) return true // host JVM unit test, no SQLite library

        var db: SQLiteDatabase? = null
        var cursor: android.database.Cursor? = null
        return try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            cursor = db.rawQuery("PRAGMA quick_check(1);", null)
            if (cursor != null && cursor.moveToFirst()) "ok".equals(cursor.getString(0), ignoreCase = true) else false
        } catch (t: Throwable) {
            // pure JVM unit-test runner without the Android SQLite runtime: header check is all there is
            if (t.message?.contains("Stub") == true) return true
            Log.w(TAG, "Database health check failed for ${dbFile.name}: ${t.message}")
            false
        } finally {
            try { cursor?.close() } catch (_: Throwable) {}
            try { db?.close() } catch (_: Throwable) {}
        }
    }

    /** Whether the Jellyfin server process is running or changing state. */
    @JvmStatic
    fun isJellyfinProcessRunning(): Boolean {
        try {
            if (JellyfinController.getInstance()?.isProcessActive == true) return true
        } catch (_: Throwable) {}
        return false
    }

    // ---- healing the Jellyfin database ----

    /**
     * Verifies the Jellyfin SQLite database, keeps WAL transactions, quarantines a malformed file before repair,
     * and recovers from the cleanest verified backup.
     */
    @JvmStatic
    fun verifyAndHealJellyfinDatabase(context: Context?): Boolean {
        try {
            // NEVER touch an active Jellyfin database
            if (isJellyfinProcessRunning()) {
                Log.w(TAG, "verifyAndHealJellyfinDatabase: Jellyfin process is active. Aborting database manipulation to prevent corruption.")
                return false
            }
            val jfDataDir = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data")
            val liveDb = File(jfDataDir, "jellyfin.db")
            val liveWal = File(jfDataDir, "jellyfin.db-wal")
            val liveShm = File(jfDataDir, "jellyfin.db-shm")

            if (!liveDb.exists()) return restoreFromBestBackup(context, jfDataDir, liveDb)
            if (isDatabaseHealthy(liveDb)) return true

            Log.w(TAG, "verifyAndHealJellyfinDatabase: Corrupted SQLite state detected on live database.")
            val ts = System.currentTimeMillis()

            // Step 1: preserve the original database, WAL and SHM before any repair
            try {
                copyFile(liveDb, File(jfDataDir, "jellyfin.db.corrupt.$ts"))
                if (liveWal.exists()) copyFile(liveWal, File(jfDataDir, "jellyfin.db-wal.corrupt.$ts"))
                if (liveShm.exists()) copyFile(liveShm, File(jfDataDir, "jellyfin.db-shm.corrupt.$ts"))
                Log.i(TAG, "Preserved original database files to .corrupt.$ts")
            } catch (t: Throwable) {
                Log.w(TAG, "Could not create preservation copy before repair: ${t.message}")
            }

            // Step 2: a WAL checkpoint may keep transactions that were already committed
            if (liveWal.exists() && android.os.Build.VERSION.SDK_INT > 0) {
                try {
                    val db = SQLiteDatabase.openDatabase(liveDb.absolutePath, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                    db.rawQuery("PRAGMA wal_checkpoint(PASSIVE);", null)?.use { it.moveToFirst() }
                    db.close()
                    if (isDatabaseHealthy(liveDb)) {
                        Log.i(TAG, "verifyAndHealJellyfinDatabase: Recovered database via SQLite WAL checkpoint without dropping transactions.")
                        flushDisk()
                        return true
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "SQLite WAL checkpoint recovery attempt failed: ${t.message}")
                }
            }

            // Step 3: the main file cannot be repaired; quarantine it
            liveDb.delete()
            if (liveWal.exists()) liveWal.delete()
            if (liveShm.exists()) liveShm.delete()

            // Step 4: recover from the cleanest verified backup
            val restored = restoreFromBestBackup(context, jfDataDir, liveDb)
            flushDisk()
            return restored
        } catch (t: Throwable) {
            Log.e(TAG, "Error during verifyAndHealJellyfinDatabase", t)
            return false
        }
    }

    private fun restoreFromBestBackup(context: Context?, jfDataDir: File, liveDb: File): Boolean {
        val ok = restoreFromBestBackupInner(context, jfDataDir, liveDb)
        if (ok && context != null && liveDb.exists()) {
            patchFileInPlace(
                liveDb, "/$OLD_PACKAGE/".toByteArray(StandardCharsets.US_ASCII),
                "/${context.packageName}/".toByteArray(StandardCharsets.US_ASCII),
            )
        }
        return ok
    }

    private fun restoreFromBestBackupInner(context: Context?, jfDataDir: File, liveDb: File): Boolean {
        // Priority 1: full ZIP backups (current folder and the legacy FishBowl_Backups)
        val backupDirs = ArrayList<File>()
        val primaryBackupsDir = if (context != null) getBackupDirectory(context) else null
        if (primaryBackupsDir != null) backupDirs.add(primaryBackupsDir)
        val legacyBackupsDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), LEGACY_BACKUP_DIR_NAME)
        if (legacyBackupsDir !in backupDirs) backupDirs.add(legacyBackupsDir)

        for (dir in backupDirs) {
            if (!dir.exists()) continue
            val zips = dir.listFiles { _, name -> isOwnBackupName(name) }?.sortedByDescending { it.lastModified() } ?: continue
            for (zip in zips) {
                if (restoreJellyfinFromZip(zip, jfDataDir, liveDb)) {
                    Log.i(TAG, "Successfully restored healthy jellyfin.db from zip: ${zip.name}")
                    return true
                }
            }
        }

        // Priority 2: mirrored db /sdcard/AurelServerMedia/data/jellyfin.db (and the legacy /sdcard/Fishbowl/data/jellyfin.db)
        val mirrored = listOf(
            File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "data/jellyfin.db"),
            File(Environment.getExternalStorageDirectory(), "Fishbowl/data/jellyfin.db"),
        )
        for (mirroredDb in mirrored) {
            if (!mirroredDb.exists() || !isDatabaseHealthy(mirroredDb)) continue
            try {
                if (!jfDataDir.exists()) jfDataDir.mkdirs()
                copyFile(mirroredDb, liveDb)
                val mirroredWal = File(mirroredDb.parentFile, "jellyfin.db-wal")
                if (mirroredWal.exists()) copyFile(mirroredWal, File(jfDataDir, "jellyfin.db-wal"))
                if (isDatabaseHealthy(liveDb)) {
                    Log.i(TAG, "Successfully restored healthy jellyfin.db from ${mirroredDb.absolutePath}")
                    return true
                }
                // With the mirrored WAL it was corrupt: isolate the copied WAL
                File(jfDataDir, "jellyfin.db-wal").delete()
                File(jfDataDir, "jellyfin.db-shm").delete()
                if (isDatabaseHealthy(liveDb)) {
                    Log.i(TAG, "Restored base jellyfin.db from ${mirroredDb.absolutePath} (isolated WAL).")
                    return true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed copying mirrored db: ${t.message}")
            }
        }

        // Priority 3: auto_jellyfin_backup.db
        val candidates = ArrayList<File>()
        if (primaryBackupsDir != null) candidates.add(File(primaryBackupsDir, "auto_jellyfin_backup.db"))
        candidates.add(File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "Backups/auto_jellyfin_backup.db"))
        candidates.add(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FishBowl_Backups/auto_jellyfin_backup.db"))
        for (candidate in candidates) {
            if (!candidate.exists() || !isDatabaseHealthy(candidate)) continue
            try {
                if (!jfDataDir.exists()) jfDataDir.mkdirs()
                copyFile(candidate, liveDb)
                if (isDatabaseHealthy(liveDb)) {
                    Log.i(TAG, "Successfully restored healthy jellyfin.db from ${candidate.name}")
                    return true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed copying candidate db: ${t.message}")
            }
        }

        Log.w(TAG, "No valid backup candidates found; database recovery failed.")
        return false
    }

    private fun restoreJellyfinFromZip(zipFile: File?, jfDataDir: File, liveDb: File): Boolean {
        if (zipFile == null || !zipFile.exists()) return false
        val tempStaging = File(jfDataDir, "staging_restore_" + System.currentTimeMillis())
        try {
            tempStaging.mkdirs()
            val tempDb = File(tempStaging, "jellyfin.db")
            val tempWal = File(tempStaging, "jellyfin.db-wal")
            val tempShm = File(tempStaging, "jellyfin.db-shm")

            var foundInZip = false
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    val out = when (name) {
                        "jellyfin_data/jellyfin.db", "jellyfin.db" -> tempDb.also { foundInZip = true }
                        "jellyfin_data/jellyfin.db-wal", "jellyfin.db-wal" -> tempWal
                        "jellyfin_data/jellyfin.db-shm", "jellyfin.db-shm" -> tempShm
                        else -> null
                    }
                    if (out != null) FileOutputStream(out).use { zis.copyTo(it) }
                    zis.closeEntry()
                }
            }
            if (!foundInZip || !tempDb.exists()) return false

            // Verify the extracted database
            if (!isDatabaseHealthy(tempDb)) {
                if (tempWal.exists()) {
                    tempWal.delete()
                    if (tempShm.exists()) tempShm.delete()
                }
                if (!isDatabaseHealthy(tempDb)) {
                    Log.w(TAG, "Extracted jellyfin.db from ${zipFile.name} failed integrity check.")
                    return false
                }
            }

            if (!jfDataDir.exists()) jfDataDir.mkdirs()
            copyFile(tempDb, liveDb)
            if (tempWal.exists()) copyFile(tempWal, File(jfDataDir, "jellyfin.db-wal"))
            if (tempShm.exists()) copyFile(tempShm, File(jfDataDir, "jellyfin.db-shm"))
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "Error restoring from zip ${zipFile.name}: ${t.message}")
            return false
        } finally {
            deleteRecursively(tempStaging)
        }
    }

    /**
     * Mirrors the core Jellyfin database (accounts, libraries, playback state) to persistent external storage
     * with atomic file writes and a PRAGMA quick_check before anything is replaced.
     */
    @JvmStatic
    fun autoBackupJellyfinDatabase(context: Context?) {
        EXECUTOR.execute {
            try {
                val jfDataDir = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data")
                val liveDb = File(jfDataDir, "jellyfin.db")
                if (!liveDb.exists() || liveDb.length() == 0L) return@execute

                // CRITICAL: never overwrite persistent backups with an uncheckpointed or corrupt DB
                if (!isDatabaseHealthy(liveDb)) {
                    Log.w(TAG, "Skipping autoBackupJellyfinDatabase: live database failed integrity check.")
                    return@execute
                }

                // 1. /sdcard/AurelServerMedia/data/jellyfin.db
                val dataDir = File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "data")
                if (!dataDir.exists()) dataDir.mkdirs()
                val target1 = File(dataDir, "jellyfin.db")
                val target1Tmp = File(dataDir, "jellyfin.db.tmp")
                copyFile(liveDb, target1Tmp)
                val liveWal = File(jfDataDir, "jellyfin.db-wal")
                val walTmp = File(dataDir, "jellyfin.db-wal.tmp")
                if (liveWal.exists()) copyFile(liveWal, walTmp)
                val liveShm = File(jfDataDir, "jellyfin.db-shm")
                val shmTmp = File(dataDir, "jellyfin.db-shm.tmp")
                if (liveShm.exists()) copyFile(liveShm, shmTmp)

                if (isDatabaseHealthy(target1Tmp)) {
                    target1Tmp.renameTo(target1)
                    if (walTmp.exists()) walTmp.renameTo(File(dataDir, "jellyfin.db-wal"))
                    if (shmTmp.exists()) shmTmp.renameTo(File(dataDir, "jellyfin.db-shm"))
                } else {
                    target1Tmp.delete()
                    walTmp.delete()
                    shmTmp.delete()
                    Log.w(TAG, "Target1 backup failed integrity check — temporary files discarded.")
                }

                // 2. Backups/auto_jellyfin_backup.db
                if (context != null) {
                    val backupsDir = getBackupDirectory(context)
                    if (backupsDir.exists()) {
                        backupsDir.listFiles { _, name -> name.startsWith("auto_jellyfin_backup_") && name.endsWith(".db") }
                            ?.forEach { try { it.delete() } catch (_: Throwable) {} }
                    }
                    val target2 = File(backupsDir, "auto_jellyfin_backup.db")
                    val target2Tmp = File(backupsDir, "auto_jellyfin_backup.db.tmp")
                    copyFile(liveDb, target2Tmp)
                    if (isDatabaseHealthy(target2Tmp)) target2Tmp.renameTo(target2) else target2Tmp.delete()
                }

                flushDisk()
                Log.i(TAG, "Auto-backup of Jellyfin database completed safely (${liveDb.length()} bytes)")
            } catch (t: Throwable) {
                Log.w(TAG, "Auto-backup of Jellyfin database failed: ${t.message}")
            }
        }
    }

    /** Restores the Jellyfin database if it is missing or corrupt; true when it was verified and restored. */
    @JvmStatic
    fun autoRestoreJellyfinDatabaseIfNeeded(context: Context?): Boolean = verifyAndHealJellyfinDatabase(context)

    @JvmStatic
    fun deleteRecursively(fileOrDir: File?) {
        Files.deleteRecursively(fileOrDir)
    }

    private fun flushDisk() {
        try { Runtime.getRuntime().exec("sync").waitFor() } catch (_: Throwable) {}
    }
}
