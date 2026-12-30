package com.medram.aurelserver

import com.medram.aurelserver.services.Ports
import android.content.Context
import android.os.PowerManager
import android.os.StatFs
import android.system.Os
import android.util.Log
import com.medram.aurelserver.util.Files
import com.medram.aurelserver.util.Fmt
import com.termux.shared.termux.TermuxConstants
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Enumeration

object JellyfinBootstrapper {

    private const val TAG = "JellyfinBootstrapper"
    private const val INITIALIZED_MARKER_FILE = ".jellyfin_initialized_v12.4.0"
    private const val LEGACY_V123_MARKER_FILE = ".jellyfin_initialized_v12.3.0"
    private val ASSET_PARTS = arrayOf(
        "jellyfin-bootstrap.tar.xz.part_aa",
        "jellyfin-bootstrap.tar.xz.part_ab",
        "jellyfin-bootstrap.tar.xz.part_ac"
    )
    internal const val MIN_REQUIRED_BYTES = 1000L * 1024L * 1024L // ~1.0 GB minimum required free space

    /** The runtime archive (.NET + Jellyfin + FFmpeg) is a release asset, not part of the APK. */
    const val RUNTIME_URL = "https://github.com/MedRAM-RAM/Aurel/releases/download/runtime-12.4.0/jellyfin-bootstrap.tar.xz"
    const val RUNTIME_SHA256 = "b46a06d949ee20c7c49d2a21c7da1259d026c9e55715f2efcabc10edf7230444"
    private const val RUNTIME_SIZE = 137019436L
    private const val RUNTIME_DIR = "runtime-download"
    private const val MODE_755 = 493 // 0755

    @Volatile
    private var lastError: String? = null

    private val EXTRACT_LOCK = Any()

    @Volatile
    private var isInitializedCached: Boolean? = null

    fun interface ProgressCallback {
        fun onProgress(statusMessage: String, percent: Int)
    }

    @JvmStatic
    fun getLastError(): String? = lastError

    private fun setLastError(error: String?) { lastError = error }

    private fun formatSize(bytes: Long): String = Fmt.bytes(bytes)

    /** Concatenates the split asset parts lazily so the archive is never copied to disk. */
    private fun openPartsStream(context: Context, parts: List<String>): InputStream {
        val it = parts.iterator()
        return SequenceInputStream(object : Enumeration<InputStream> {
            override fun hasMoreElements(): Boolean = it.hasNext()
            override fun nextElement(): InputStream = try {
                context.assets.open(it.next())
            } catch (e: IOException) {
                throw RuntimeException(e)
            }
        })
    }

    /** True when this build still carries the archive inside the APK (older builds); newer ones download it. */
    private fun hasBundledParts(context: Context): Boolean {
        try {
            val all = context.assets.list("")
            if (all != null) for (a in all) if (a.startsWith("jellyfin-bootstrap.tar.xz.part_")) return true
        } catch (ignored: Exception) {}
        return false
    }

    @JvmStatic
    @Throws(Exception::class)
    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val r = input.read(b)
                if (r == -1) break
                md.update(b, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Downloads the runtime archive into [archive]: several connections when the server allows ranges, one
     * resumable connection otherwise; up to 5 tries, each continuing where the last stopped. Checks the SHA-256.
     */
    @Throws(Exception::class)
    private fun downloadRuntime(archive: File, callback: ProgressCallback?) {
        val dir = archive.parentFile
        if (dir != null && !dir.exists()) dir.mkdirs()
        if (archive.exists() && archive.length() == RUNTIME_SIZE && !ParallelDownloader.segFile(archive).exists() &&
            RUNTIME_SHA256 == sha256(archive)
        ) {
            return // a complete, checked copy from an earlier try
        }
        var lastReport = 0L
        val prog = ParallelDownloader.Progress { done, total ->
            val now = System.currentTimeMillis()
            if (callback != null && !(now - lastReport < 500 && done < total)) {
                lastReport = now
                val pct = 12 + (26L * done / maxOf(1L, total)).toInt()
                callback.onProgress("Downloading the library: ${formatSize(done)} of ${formatSize(total)}", pct)
            }
        }
        var parallel = true
        for (attempt in 1..5) {
            try {
                if (parallel) {
                    val pr = ParallelDownloader.probe(RUNTIME_URL)
                    if (pr != null) {
                        ParallelDownloader.download(pr.url, archive, pr.total, { false }, prog)
                        break
                    }
                    parallel = false
                }
                singleDownload(archive, prog)
                break
            } catch (e: Exception) {
                Log.w(TAG, "Runtime download try $attempt failed: $e")
                if (attempt >= 3) parallel = false
                if (attempt == 5) throw e
                Thread.sleep(2000L * attempt)
            }
        }
        if (archive.length() != RUNTIME_SIZE || RUNTIME_SHA256 != sha256(archive)) {
            archive.delete()
            ParallelDownloader.segFile(archive).delete()
            throw IOException("The downloaded runtime failed its checksum; try again")
        }
    }

    /** One connection, continuing a partial file with a Range request. */
    @Throws(Exception::class)
    private fun singleDownload(archive: File, prog: ParallelDownloader.Progress) {
        ParallelDownloader.segFile(archive).delete()
        var have = if (archive.exists()) archive.length() else 0L
        if (have > RUNTIME_SIZE) { archive.delete(); have = 0 }
        val c = URL(RUNTIME_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Aurel Server-Setup")
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val rc = c.responseCode
            if (rc == 416) { archive.delete(); throw IOException("HTTP 416") }
            if (rc != 200 && rc != 206) throw IOException("HTTP $rc")
            val append = rc == 206
            if (!append) have = 0
            BufferedInputStream(c.inputStream, 1 shl 18).use { input ->
                FileOutputStream(archive, append).use { out ->
                    val b = ByteArray(1 shl 16)
                    var done = have
                    while (true) {
                        val r = input.read(b)
                        if (r == -1) break
                        out.write(b, 0, r)
                        done += r
                        prog.onProgress(done, RUNTIME_SIZE)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }

    @JvmStatic
    fun isInitialized(context: Context?): Boolean {
        if (isInitializedCached == true) return true
        val marker = File(TermuxConstants.TERMUX_FILES_DIR, INITIALIZED_MARKER_FILE)
        val jellyfinDll = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/jellyfin/jellyfin.dll")
        val dotnetBin = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/dotnet/dotnet")
        val ffmpegBin = File(TermuxConstants.TERMUX_PREFIX_DIR, "opt/jellyfin/bin/ffmpeg")
        val ready = marker.exists() && jellyfinDll.exists() && dotnetBin.exists() && ffmpegBin.exists()
        if (ready) isInitializedCached = true
        return ready
    }

    private fun deleteMarkers() {
        for (name in arrayOf(INITIALIZED_MARKER_FILE, LEGACY_V123_MARKER_FILE, ".jellyfin_initialized_v10.11.11", ".jellyfin_initialized_v12.1.0")) {
            val f = File(TermuxConstants.TERMUX_FILES_DIR, name)
            if (f.exists()) f.delete()
        }
    }

    /**
     * Completely purges the replaceable runtime files and marker to allow a clean reinstall.
     * Note: Does NOT touch persistent user data in ~/.local/share/jellyfin or configs in ~/.config/jellyfin.
     */
    @JvmStatic
    fun reinstallRuntime(context: Context, callback: ProgressCallback?): Boolean {
        synchronized(EXTRACT_LOCK) {
            isInitializedCached = false
            lastError = null
            callback?.onProgress("Removing the old files…", 0)
            com.medram.aurelserver.install.RuntimePackages.setDisabled(context, true)
            deleteMarkers()
            val prefixDir = TermuxConstants.TERMUX_PREFIX_DIR
            if (prefixDir.exists()) Files.deleteRecursively(prefixDir)
            return initializeInternal(context, callback)
        }
    }

    private fun ensureParentWritable(file: File?) {
        val parent = file?.parentFile ?: return
        if (!parent.exists()) parent.mkdirs()
        try {
            parent.setWritable(true, false)
            parent.setExecutable(true, false)
        } catch (ignored: Exception) {}
    }

    /*
     * Cross-package migration is NOT possible due to Android UID sandbox isolation: /data/data/com.termux/ cannot be
     * read by com.medram.aurelserver. Aurel Server starts with a fresh independent server instance under its own sandbox.
     */

    private fun symlinkQuietly(target: String, link: File) {
        try { Os.symlink(target, link.absolutePath) } catch (ignored: Exception) {}
    }

    @JvmStatic
    fun ensureNetworkConfig(context: Context?) {
        try {
            val etcDir = File(TermuxConstants.TERMUX_PREFIX_DIR, "etc")
            if (!etcDir.exists()) etcDir.mkdirs()

            File(etcDir, "hosts").writeBytes("127.0.0.1 localhost\n::1 ip6-localhost\n".toByteArray())
            File(etcDir, "resolv.conf").writeBytes("nameserver 8.8.8.8\nnameserver 1.1.1.1\n".toByteArray())

            // Ensure CA Root certificate symlinks for OpenSSL and .NET SslStream
            val certPem = File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/tls/cert.pem")
            if (certPem.exists()) {
                val sslDir = File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/ssl")
                if (!sslDir.exists()) sslDir.mkdirs()
                val sslCertsDir = File(sslDir, "certs")
                if (!sslCertsDir.exists()) sslCertsDir.mkdirs()

                val sslCertPem = File(sslDir, "cert.pem")
                if (!sslCertPem.exists()) symlinkQuietly(certPem.absolutePath, sslCertPem)

                val caCertsCrt = File(sslCertsDir, "ca-certificates.crt")
                if (!caCertsCrt.exists()) symlinkQuietly(certPem.absolutePath, caCertsCrt)

                val pkiDir = File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/pki/tls/certs")
                if (!pkiDir.exists()) pkiDir.mkdirs()
                val pkiBundle = File(pkiDir, "ca-bundle.crt")
                if (!pkiBundle.exists()) symlinkQuietly(certPem.absolutePath, pkiBundle)
            }

            // Ensure Jellyfin network configuration explicitly enables binding across all interfaces (0.0.0.0)
            ensureJellyfinNetworkXml()
            ensureStorageSymlinks()
            ensureNativeLibrarySymlinks()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write network config: " + e.message, e)
        }
    }

    @JvmStatic
    fun ensureStorageSymlinks() {
        try {
            val homeDir = TermuxConstants.TERMUX_HOME_DIR
            if (!homeDir.exists()) homeDir.mkdirs()

            // 1. Symlink /storage/emulated/0 to ~/storage/shared
            val storageDir = File(homeDir, "storage")
            if (!storageDir.exists()) storageDir.mkdirs()

            val sharedLink = File(storageDir, "shared")
            if (!sharedLink.exists()) {
                try {
                    Os.symlink("/storage/emulated/0", sharedLink.absolutePath)
                    Log.i(TAG, "Created storage symlink ~/storage/shared -> /storage/emulated/0")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to create ~/storage/shared symlink: " + e.message)
                }
            }

            // 2. Symlink /storage to ~/storage/external (for SD cards / USB OTG)
            val extLink = File(storageDir, "external")
            if (!extLink.exists()) {
                try {
                    Os.symlink("/storage", extLink.absolutePath)
                    Log.i(TAG, "Created storage symlink ~/storage/external -> /storage")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to create ~/storage/external symlink: " + e.message)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create storage symlinks: " + e.message, e)
        }
    }

    @JvmStatic
    fun ensureJellyfinNetworkXml() {
        try {
            val configDir = File(TermuxConstants.TERMUX_HOME_DIR, ".config/jellyfin")
            if (!configDir.exists()) configDir.mkdirs()

            val xmlContent = """<?xml version="1.0" encoding="utf-8"?>
<NetworkConfiguration xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">
  <RequireHttps>false</RequireHttps>
  <InternalHttpPort>${Ports.jellyfin}</InternalHttpPort>
  <InternalHttpsPort>8920</InternalHttpsPort>
  <PublicHttpPort>${Ports.jellyfin}</PublicHttpPort>
  <PublicHttpsPort>8920</PublicHttpsPort>
  <AutoRunWebApp>false</AutoRunWebApp>
  <EnableRemoteAccess>true</EnableRemoteAccess>
  <EnableUPnP>false</EnableUPnP>
  <LocalNetworkAddresses />
  <LocalNetworkSubnets />
  <KnownProxies />
  <IgnoreVirtualInterfaces>false</IgnoreVirtualInterfaces>
  <VirtualInterfaceNames />
  <EnablePublishedServerUriByRequest>true</EnablePublishedServerUriByRequest>
</NetworkConfiguration>"""
            // no router port mapping (EnableUPnP): it needs the internet and is of no use on a home network
            File(configDir, "network.xml").writeBytes(xmlContent.toByteArray())
            Log.i(TAG, "Written network.xml enabling remote access and virtual interface binding.")
            JellyfinEncodingConfig.ensureDefaultEncodingXml(null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write network.xml: " + e.message, e)
        }
    }

    /** Gives Jellyfin its port and leaves everything else in network.xml as it is. */
    fun writeJellyfinPort(port: Int) {
        val file = File(TermuxConstants.TERMUX_HOME_DIR, ".config/jellyfin/network.xml")
        try {
            if (!file.exists()) return ensureJellyfinNetworkXml()
            val old = file.readText()
            val new = withPort(old, port)
            if (new != old) file.writeText(new)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write the port to network.xml: " + e.message, e)
        }
    }

    internal fun withPort(xml: String, port: Int): String =
        listOf("InternalHttpPort", "PublicHttpPort").fold(xml) { text, tag ->
            val line = Regex("<$tag>.*?</$tag>|<$tag\\s*/>")
            if (line.containsMatchIn(text)) text.replace(line, "<$tag>$port</$tag>")
            else text.replace("</NetworkConfiguration>", "  <$tag>$port</$tag>\n</NetworkConfiguration>")
        }

    @JvmStatic
    fun ensureNativeLibrarySymlinks() {
        try {
            val libDir = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib")
            if (!libDir.exists() || !libDir.isDirectory) return

            // 1. Repair libexpat.so.1 soname symlink if missing or pointing to non-existent target
            val expatLink = File(libDir, "libexpat.so.1")
            val repairExpat = try {
                !expatLink.exists() || !expatLink.canonicalFile.exists()
            } catch (t: Throwable) {
                true
            }

            if (repairExpat) {
                val candidates = libDir.listFiles { _, name -> name.startsWith("libexpat.so.1.") && !name.endsWith(".tmp") }
                if (candidates != null && candidates.isNotEmpty()) {
                    val best = candidates.firstOrNull { it.isFile && it.length() > 0 } ?: candidates[0]
                    try {
                        expatLink.delete()
                        Os.symlink(best.name, expatLink.absolutePath)
                        Log.i(TAG, "Repaired native library symlink: libexpat.so.1 -> " + best.name)
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed to repair libexpat.so.1 symlink: " + e.message)
                    }
                }
            }

            // 2. Also ensure libexpat.so points to a valid file
            val expatSo = File(libDir, "libexpat.so")
            if (!expatSo.exists() && expatLink.exists()) {
                try { Os.symlink("libexpat.so.1", expatSo.absolutePath) } catch (ignored: Throwable) {}
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ensureNativeLibrarySymlinks error: " + t.message)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun initializeIfNeeded(context: Context, callback: ProgressCallback? = null): Boolean {
        synchronized(EXTRACT_LOCK) {
            return initializeInternal(context, callback)
        }
    }

    private fun initializeInternal(context: Context, callback: ProgressCallback?): Boolean {
        lastError = null
        isInitializedCached = false // files can be deleted while the app runs: look again, and install what is missing
        ensureNetworkConfig(context)
        patchJellyfin124Version(context)
        if (isInitialized(context)) {
            Log.i(TAG, "Jellyfin environment already initialized.")
            callback?.onProgress("Everything is ready", 100)
            return true
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager?
        var wakeLock: PowerManager.WakeLock? = null
        if (pm != null) {
            try {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aurel Server:BootstrapWakeLock")
                wakeLock.acquire(40 * 60 * 1000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to acquire bootstrap WakeLock: " + e.message)
            }
        }

        try {
            val filesDir = TermuxConstants.TERMUX_FILES_DIR
            try {
                if (!filesDir.exists()) filesDir.mkdirs()
                val availableBytes = StatFs(filesDir.absolutePath).availableBytes
                Log.i(TAG, "Available internal storage: " + formatSize(availableBytes))
                if (availableBytes < MIN_REQUIRED_BYTES) {
                    val err = "Insufficient internal storage: " + formatSize(availableBytes) +
                        " free, but at least " + formatSize(MIN_REQUIRED_BYTES) + " is required to unpack Jellyfin runtime."
                    Log.e(TAG, err)
                    setLastError(err)
                    callback?.onProgress(err, 0)
                    return false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to inspect available storage: " + e.message)
            }

            callback?.onProgress("Getting ready…", 10)
            Log.i(TAG, "Initializing Jellyfin self-contained environment...")
            deleteMarkers()
            val marker = File(TermuxConstants.TERMUX_FILES_DIR, INITIALIZED_MARKER_FILE)

            val prefixDir = TermuxConstants.TERMUX_PREFIX_DIR
            // Purge incomplete or uninitialized prefix directory to guarantee clean slate and avoid EACCES collisions
            if (prefixDir.exists()) {
                Log.i(TAG, "Purging uninitialized/incomplete prefix directory before extraction: $prefixDir")
                Files.deleteRecursively(prefixDir)
            }
            if (!prefixDir.exists()) prefixDir.mkdirs()
            try {
                prefixDir.setWritable(true, false)
                prefixDir.setExecutable(true, false)
            } catch (ignored: Exception) {}

            val partFiles = ArrayList<String>()
            var archive: File? = null
            if (hasBundledParts(context)) {
                Log.i(TAG, "Locating split bootstrap asset parts...")
                try {
                    context.assets.list("")?.let { all ->
                        for (asset in all) if (asset.startsWith("jellyfin-bootstrap.tar.xz.part_")) partFiles.add(asset)
                        Collections.sort(partFiles)
                    }
                } catch (ignored: Exception) {}
                if (partFiles.isEmpty()) Collections.addAll(partFiles, *ASSET_PARTS)
                Log.i(TAG, "Found bootstrap asset parts: $partFiles")
            } else {
                archive = File(context.filesDir, "$RUNTIME_DIR/jellyfin-bootstrap.tar.xz")
                callback?.onProgress("Downloading the library…", 12)
                try {
                    downloadRuntime(archive, callback)
                } catch (e: Exception) {
                    val err = "Could not download the Jellyfin runtime: " + (e.message ?: e.javaClass.simpleName) +
                        ". Check the internet connection and try again."
                    Log.e(TAG, err, e)
                    setLastError(err)
                    callback?.onProgress(err, 0)
                    return false
                }
            }

            callback?.onProgress("Unpacking the library…", 40)
            Log.i(TAG, "Streaming bootstrap archive parts through XZ + tar (no intermediate cache copy)...")
            val source = if (archive != null) FileInputStream(archive) else openPartsStream(context, partFiles)
            BufferedInputStream(source, 1 shl 16).use { fileIn ->
                XZCompressorInputStream(fileIn).use { xzIn ->
                    TarArchiveInputStream(xzIn).use { tarIn ->
                        extractTar(tarIn, prefixDir, callback)
                    }
                }
            }
            if (archive != null) {
                archive.delete() // 130 MB no longer needed
                ParallelDownloader.segFile(archive).delete()
            }

            callback?.onProgress("Setting up the folders…", 90)
            val dotnetBin = File(prefixDir, "lib/dotnet/dotnet")
            if (dotnetBin.exists()) Os.chmod(dotnetBin.absolutePath, MODE_755)
            val ffmpegBin = File(prefixDir, "opt/jellyfin/bin/ffmpeg")
            if (ffmpegBin.exists()) Os.chmod(ffmpegBin.absolutePath, MODE_755)

            val libDir = File(prefixDir, "lib")
            if (!libDir.exists()) libDir.mkdirs()
            val prefixMono = File(libDir, "libMonoPosixHelper.so")
            if (!prefixMono.exists()) {
                try {
                    context.assets.open("libMonoPosixHelper.so").use { input ->
                        FileOutputStream(prefixMono).use { out -> input.copyTo(out) }
                    }
                } catch (ignored: Throwable) {}
            }
            if (prefixMono.exists()) {
                try { Os.chmod(prefixMono.absolutePath, MODE_755) } catch (ignored: Throwable) {}
            }

            val jellyfinDll = File(prefixDir, "lib/jellyfin/jellyfin.dll")
            Log.i(TAG, "Post-extraction check: dotnetBin=${dotnetBin.absolutePath} exists=${dotnetBin.exists()}, " +
                "jellyfinDll=${jellyfinDll.absolutePath} exists=${jellyfinDll.exists()}")

            ensureNativeLibrarySymlinks()
            patchJellyfin124Version(context)

            val skipLatest = com.medram.aurelserver.install.RuntimePackages.isDisabled(context)
            if (skipLatest) com.medram.aurelserver.install.RuntimePackages.setDisabled(context, false) // one-shot, set by a clean reinstall
            if (!skipLatest) {
                callback?.onProgress("Getting the newest version…", 95)
                val updated = com.medram.aurelserver.install.RuntimePackages.updateToLatest(
                    context, prefixDir, { false },
                    com.medram.aurelserver.install.RuntimePackages.Progress { m, p -> callback?.onProgress(m, 90 + p / 10) },
                )
                if (updated) ensureNativeLibrarySymlinks()
            }

            marker.parentFile?.let { if (!it.exists()) it.mkdirs() }
            marker.createNewFile()
            isInitializedCached = null

            if (!isInitialized(context)) {
                val missing = ArrayList<String>()
                if (!marker.exists()) missing.add("marker file")
                if (!jellyfinDll.exists()) missing.add("jellyfin.dll")
                if (!dotnetBin.exists()) missing.add("dotnet binary")
                if (!ffmpegBin.exists()) missing.add("ffmpeg binary")
                val missingFiles = if (missing.isEmpty()) "unknown components" else missing.joinToString(", ")
                val valErr = "Extraction finished but validation failed: missing $missingFiles"
                Log.e(TAG, valErr)
                setLastError(valErr)
                callback?.onProgress(valErr, 0)
                return false
            }

            ensureNetworkConfig(context)
            BackupRestoreManager.autoRestoreJellyfinDatabaseIfNeeded(context)
            Log.i(TAG, "Jellyfin self-contained environment initialized successfully!")
            callback?.onProgress("Everything is ready", 100)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Jellyfin bootstrap environment", e)
            val fullErr = "Bootstrap extraction failed: " + (e.message ?: e.javaClass.simpleName)
            setLastError(fullErr)
            callback?.onProgress(fullErr, 0)
            return false
        } finally {
            if (wakeLock != null && wakeLock.isHeld) {
                try { wakeLock.release() } catch (ignored: Exception) {}
            }
        }
    }

    /** Unpacks every entry under [prefixDir], refusing paths that would leave it (zip slip). */
    @Throws(Exception::class)
    private fun extractTar(tarIn: TarArchiveInputStream, prefixDir: File, callback: ProgressCallback?) {
        val buffer = ByteArray(65536)
        var extractedCount = 0
        val canonicalDestPath = prefixDir.canonicalPath
        while (true) {
            val entry = tarIn.nextTarEntry ?: break
            var name = entry.name
            while (name.startsWith("./") || name.startsWith("/")) {
                name = if (name.startsWith("./")) name.substring(2) else name.substring(1)
            }
            val targetFile = File(prefixDir, name)
            if (name.contains("..") || !targetFile.toPath().normalize().startsWith(prefixDir.toPath().normalize())) {
                throw SecurityException("Zip slip detected in archive entry: $name")
            }
            val canonicalTargetPath = targetFile.canonicalPath
            if (!canonicalTargetPath.startsWith(canonicalDestPath + File.separator) && canonicalTargetPath != canonicalDestPath) {
                throw SecurityException("Zip slip detected in archive entry: $name")
            }

            if (entry.isDirectory) {
                targetFile.mkdirs()
                try {
                    targetFile.setWritable(true, false)
                    targetFile.setReadable(true, false)
                    targetFile.setExecutable(true, false)
                } catch (ignored: Exception) {}
            } else if (entry.isSymbolicLink) {
                ensureParentWritable(targetFile)
                if (targetFile.exists()) Files.deleteRecursively(targetFile)
                try {
                    Os.symlink(entry.linkName, targetFile.absolutePath)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to create symlink $targetFile -> ${entry.linkName}: ${e.message}")
                }
            } else {
                ensureParentWritable(targetFile)
                if (targetFile.exists() && !targetFile.delete()) {
                    try {
                        targetFile.setWritable(true, false)
                        targetFile.delete()
                    } catch (ignored: Exception) {}
                }
                BufferedOutputStream(FileOutputStream(targetFile)).use { out ->
                    while (true) {
                        val count = tarIn.read(buffer, 0, buffer.size)
                        if (count == -1) break
                        out.write(buffer, 0, count)
                    }
                }
                val mode = entry.mode
                if (mode != 0) {
                    try { Os.chmod(targetFile.absolutePath, mode) } catch (ignored: Exception) {}
                }
            }
            extractedCount++
            if (callback != null && extractedCount % 100 == 0) {
                val pct = minOf(88, 40 + extractedCount / 50)
                callback.onProgress("Unpacking the library: $extractedCount files", pct)
            }
        }
        Log.i(TAG, "Extracted $extractedCount entries from tar.xz!")
    }

    @JvmStatic
    fun patchJellyfin124Version(context: Context?) {
        try {
            val jfLibDir = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/jellyfin")
            if (!jfLibDir.exists() || !jfLibDir.isDirectory) return

            val patchMarker = File(jfLibDir, ".version_12_4_0_patched")
            if (patchMarker.exists()) return

            Log.i(TAG, "Applying Jellyfin 12.4.0 in-place version patcher...")

            // ECMA-335 CLI Assembly & AssemblyRef table binary row pattern:
            // Major=12 (0x000c), Minor=3 (0x0003), Build=0 (0x0000), Revision=0 (0x0000)
            val oldAsm = byteArrayOf(0x0c, 0x00, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00)
            val newAsm = byteArrayOf(0x0c, 0x00, 0x04, 0x00, 0x00, 0x00, 0x00, 0x00)

            val replacements = listOf(
                oldAsm to newAsm,
                "12.3.0".toByteArray(StandardCharsets.UTF_16LE) to "12.4.0".toByteArray(StandardCharsets.UTF_16LE),
                "12.3".toByteArray(StandardCharsets.UTF_16LE) to "12.4".toByteArray(StandardCharsets.UTF_16LE),
                "12.3.0".toByteArray(StandardCharsets.UTF_8) to "12.4.0".toByteArray(StandardCharsets.UTF_8),
            )
            patchDirectory(jfLibDir, replacements)

            val webDir = File(jfLibDir, "jellyfin-web")
            if (webDir.exists() && webDir.isDirectory) patchWebDirectory(webDir)

            patchMarker.createNewFile()
            Log.i(TAG, "Jellyfin 12.4.0 in-place version patcher completed successfully!")
        } catch (t: Throwable) {
            Log.w(TAG, "Notice during Jellyfin 12.4.0 version patching: " + t.message)
        }
    }

    private fun patchDirectory(dir: File, replacements: List<Pair<ByteArray, ByteArray>>) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) {
                if ("jellyfin-web" != f.name) patchDirectory(f, replacements)
            } else if (f.isFile) {
                val name = f.name
                if (name.endsWith(".dll")) {
                    for ((old, new) in replacements) replaceInFile(f, old, new)
                } else if (name.endsWith(".json")) {
                    // only the plain UTF-8 version string (the last pair)
                    replaceInFile(f, replacements.last().first, replacements.last().second)
                }
            }
        }
    }

    private fun patchWebDirectory(webDir: File) {
        val files = webDir.listFiles() ?: return
        val pairs = listOf(
            "children:\"12.3\"" to "children:\"12.4\"",
            "buster:\"12.3\"" to "buster:\"12.4\"",
            "concat(\"12.3\")" to "concat(\"12.4\")",
            "\"12.3.0\"" to "\"12.4.0\"",
        ).map { (a, b) -> a.toByteArray(StandardCharsets.UTF_8) to b.toByteArray(StandardCharsets.UTF_8) }
        for (f in files) {
            if (f.isFile && f.name.endsWith(".js")) {
                for ((old, new) in pairs) replaceInFile(f, old, new)
            }
        }
    }

    private fun replaceInFile(file: File, target: ByteArray, replacement: ByteArray) {
        if (target.size != replacement.size || !file.exists() || !file.canRead() || !file.canWrite()) return
        try {
            val data = file.readBytes()
            val n = data.size
            val m = target.size
            var modified = false
            var i = 0
            while (i <= n - m) {
                var match = true
                for (j in 0 until m) {
                    if (data[i + j] != target[j]) { match = false; break }
                }
                if (match) {
                    System.arraycopy(replacement, 0, data, i, m)
                    modified = true
                    i += m
                } else {
                    i++
                }
            }
            if (modified) file.writeBytes(data)
        } catch (ignored: Throwable) {}
    }
}
