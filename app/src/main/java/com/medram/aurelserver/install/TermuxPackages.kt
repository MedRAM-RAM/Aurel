package com.medram.aurelserver.install

import android.content.Context
import android.system.Os
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Termux packages (.deb) that the native services need (Transmission and its libraries...): where to download them,
 * whether they are already in our prefix, and installing them.
 */
object TermuxPackages {
    private const val TAG = "TermuxPackages"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    internal val MIRRORS = listOf(
        "https://packages-cf.termux.dev/apt/termux-main/",
        "https://packages.termux.dev/apt/termux-main/",
        "https://grimler.se/termux/termux-main/",
    )

    /** Fallback pool paths, used only when the mirror's index cannot be read: the install always prefers the newest version in the index. */
    private val POOL = mapOf(
        "transmission" to "pool/main/t/transmission/transmission_4.1.5_aarch64.deb",
        "libpsl" to "pool/main/libp/libpsl/libpsl_0.23.3_aarch64.deb",
        "libidn2" to "pool/main/libi/libidn2/libidn2_2.3.8-1_aarch64.deb",
        "miniupnpc" to "pool/main/m/miniupnpc/miniupnpc_2.3.5_aarch64.deb",
        "natpmpc" to "pool/main/n/natpmpc/natpmpc_20230423-2_aarch64.deb",
        "libc++" to "pool/main/libc/libc++/libc++_30_aarch64.deb",
        "7zip" to "pool/main/7/7zip/7zip_26.06_aarch64.deb",
        "nodejs-lts" to "pool/main/n/nodejs-lts/nodejs-lts_24.23.0_aarch64.deb",
        "zlib" to "pool/main/z/zlib/zlib_1.4_aarch64.deb",
        "openssl" to "pool/main/o/openssl/openssl_1:3.6.5_aarch64.deb",
        "libicu" to "pool/main/libi/libicu/libicu_79.1_aarch64.deb",
        "libcrypt" to "pool/main/libc/libcrypt/libcrypt_0.2-6_aarch64.deb",
        "libandroid-posix-semaphore" to "pool/main/liba/libandroid-posix-semaphore/libandroid-posix-semaphore_0.1-4_aarch64.deb",
        "ncurses-ui-libs" to "pool/main/n/ncurses-ui-libs/ncurses-ui-libs_6.6.20260307+really6.5.20250830_aarch64.deb",
        "zstd" to "pool/main/z/zstd/zstd_1.6.0_aarch64.deb",
        "c-ares" to "pool/main/c/c-ares/c-ares_1.34.9_aarch64.deb",
        "python" to "pool/main/p/python/python_3.14.10-2_aarch64.deb",
        "libbz2" to "pool/main/libb/libbz2/libbz2_1.0.8-8_aarch64.deb",
        "libexpat" to "pool/main/libe/libexpat/libexpat_2.11.0_aarch64.deb",
        "libevent" to "pool/main/libe/libevent/libevent_2.1.13_aarch64.deb",
        "libffi" to "pool/main/libf/libffi/libffi_3.8.3_aarch64.deb",
        "liblzma" to "pool/main/libl/liblzma/liblzma_5.8.5_aarch64.deb",
        "libsqlite" to "pool/main/libs/libsqlite/libsqlite_3.55.0_aarch64.deb",
        "libandroid-support" to "pool/main/liba/libandroid-support/libandroid-support_29-1_aarch64.deb",
        "ncurses" to "pool/main/n/ncurses/ncurses_6.6.20260307+really6.5.20250830_aarch64.deb",
        "readline" to "pool/main/r/readline/readline_8.3.6_aarch64.deb",
    )

    /** Pool paths read from the mirror's package index (all packages, filled on the first lookup). */
    private val indexCache = HashMap<String, String>()

    private fun cached(pkg: String): String? = synchronized(indexCache) { indexCache[pkg] }

    /** Pool path of a package from the mirror's index (Packages.gz, then Packages), or null. */
    private fun lookupInIndex(pkgName: String): String? {
        val target = pkgName.trim().lowercase(Locale.ROOT)
        if (target.isEmpty()) return null
        for (mirror in MIRRORS) {
            for (idx in listOf("Packages.gz", "Packages")) {
                val url = mirror + "dists/stable/main/binary-aarch64/" + idx
                try {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", UA)
                    if (conn.responseCode == 200) {
                        val raw: InputStream = BufferedInputStream(conn.inputStream, 65536)
                        (if (idx.endsWith(".gz")) GZIPInputStream(raw) else raw).use { input ->
                            parseIndex(input, target)?.let { return it }
                        }
                    } else {
                        conn.disconnect()
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Index lookup from $url failed for $pkgName: " + t.message)
                }
            }
        }
        return null
    }

    /** Reads a Packages index: caches every package's pool path, returns [pkgName]'s. */
    private fun parseIndex(input: InputStream, pkgName: String): String? {
        var cur: String? = null
        var found: String? = null
        input.bufferedReader(Charsets.UTF_8).forEachLine { raw ->
            val line = raw.trim()
            when {
                line.startsWith("Package: ") -> cur = line.substring(9).trim().lowercase(Locale.ROOT)
                line.startsWith("Filename: ") && cur != null -> {
                    val fn = line.substring(10).trim()
                    synchronized(indexCache) { indexCache[cur!!] = fn }
                    if (pkgName.equals(cur, ignoreCase = true)) found = fn
                    cur = null
                }
                line.isEmpty() -> cur = null
            }
        }
        return found
    }

    /** A .deb starts with the ar magic "!<arch>". */
    @JvmStatic
    fun isArArchive(f: File): Boolean = runCatching {
        f.inputStream().use { val h = ByteArray(7); it.read(h) == 7 && String(h, Charsets.ISO_8859_1) == "!<arch>" }
    }.getOrDefault(false)

    private fun symlink(target: String, link: File) {
        runCatching { Os.remove(link.absolutePath) }
        Os.symlink(target, link.absolutePath)
    }

    private fun readlink(f: File): String? = runCatching { Os.readlink(f.absolutePath) }.getOrNull()

    /** libicuuc.so -> libicuuc.so.79.1 (and the .so.79 link): .NET looks the ICU libraries up by these names. */
    @JvmStatic
    fun ensureIcuSymlinks(prefixDir: File?) {
        val libDir = File(prefixDir ?: return, "lib")
        val all = libDir.listFiles() ?: return
        for (base in listOf("libicuuc.so", "libicudata.so", "libicui18n.so", "libicuio.so")) {
            val best = all.filter { it.name.startsWith("$base.") && !it.name.endsWith(".tmp") }.maxByOrNull { it.name } ?: continue
            runCatching {
                val name = best.name
                val dot = name.indexOf('.', base.length + 1)
                if (dot > 0) {
                    val major = File(libDir, name.substring(0, dot))
                    if (!major.exists()) symlink(name, major)
                }
                val baseLink = File(libDir, base)
                val current = readlink(baseLink)
                val relink = if (current != null) current != name else !baseLink.exists()
                if (relink) symlink(name, baseLink)
            }
        }
    }

    private fun ensurePythonSymlinks(prefixDir: File) {
        val bin = File(prefixDir, "bin")
        if (!bin.exists()) return
        val py3 = File(bin, "python3")
        if (!py3.exists()) {
            bin.listFiles()?.firstOrNull { it.name.startsWith("python3.") && !it.name.contains("config") }
                ?.let { runCatching { symlink(it.name, py3) } }
        }
        val py = File(bin, "python")
        if (!py.exists() && py3.exists()) runCatching { symlink("python3", py) }
    }

    private fun containsBytes(f: File, max: Long, marker: String): Boolean = runCatching {
        f.inputStream().use { input ->
            val data = ByteArray(minOf(f.length(), max).toInt())
            val n = input.read(data)
            n > 0 && String(data, 0, n, Charsets.ISO_8859_1).contains(marker)
        }
    }.getOrDefault(false)

    /** True when the package's main file is already in the prefix (then it is not downloaded again). */
    @JvmStatic
    fun isInstalled(pkgName: String, prefixDir: File?): Boolean {
        if (prefixDir == null || !prefixDir.exists()) return false
        val bin = File(prefixDir, "bin")
        val lib = File(prefixDir, "lib")
        fun l(n: String) = File(lib, n).exists()
        return when (pkgName.lowercase(Locale.ROOT)) {
            "libc++" -> {
                val f = File(lib, "libc++_shared.so")
                f.exists() && (f.length() >= 1_400_000L || containsBytes(f, 2_097_152L, "_ZNSt6__ndk113__hash_memory"))
            }
            "zlib" -> l("libz.so") && l("libz.so.1")
            "openssl" -> (l("libssl.so.3") || l("libcrypto.so.3")) && l("ossl-modules/legacy.so")
            "c-ares" -> l("libcares.so")
            "libicu" -> {
                fun ok() = (l("libicui18n.so.79") || l("libicui18n.so.79.1")) && l("libicuuc.so") && l("libicudata.so")
                if (!ok()) ensureIcuSymlinks(prefixDir)
                ok()
            }
            "libsqlite" -> l("libsqlite3.so")
            "nodejs-lts" -> File(bin, "node").exists()
            "python" -> {
                fun ok() = File(bin, "python3").exists() || File(bin, "python").exists()
                if (!ok()) ensurePythonSymlinks(prefixDir)
                ok()
            }
            "7zip" -> File(bin, "7z").exists()
            "transmission" -> File(bin, "transmission-daemon").exists()
            "libxml2" -> l("libxml2.so.16")
            "libiconv" -> l("libiconv.so")
            "libandroid-glob" -> l("libandroid-glob.so")
            "libevent" -> l("libevent.so")
            "miniupnpc" -> l("libminiupnpc.so")
            "natpmpc" -> l("libnatpmp.so")
            "libpsl" -> l("libpsl.so")
            "libidn2" -> l("libidn2.so")
            "libbz2" -> l("libbz2.so")
            "libcrypt" -> l("libcrypt.so")
            "libexpat" -> {
                if (l("libexpat.so.1.13.1")) return true
                val f = File(lib, "libexpat.so").takeIf { it.exists() } ?: File(lib, "libexpat.so.1")
                f.exists() && containsBytes(f, 262_144L, "XML_GetCurrentLineNumber64")
            }
            "libandroid-support" -> l("libandroid-support.so")
            "libandroid-posix-semaphore" -> l("libandroid-posix-semaphore.so")
            "ncurses" -> l("libncursesw.so") || l("libncurses.so")
            "ncurses-ui-libs" -> l("libformw.so") || l("libmenuw.so") || l("libpanelw.so") || l("libncursesw.so")
            "libffi" -> l("libffi.so")
            "liblzma" -> l("liblzma.so")
            "zstd" -> l("libzstd.so")
            "readline" -> l("libreadline.so")
            else -> false
        }
    }

    /** Downloads [pkgName] (trying every mirror, then a fresh index lookup) and unpacks it into [prefixDir]. */
    @JvmStatic
    @Throws(Exception::class)
    fun install(context: Context, pkgName: String, prefixDir: File, progress: InstallProgress?, step: String) {
        if (isInstalled(pkgName, prefixDir)) {
            Log.i(TAG, "$pkgName already in the prefix, not downloaded")
            return
        }
        fetchAndExtract(context, pkgName, prefixDir, progress, step, null)
    }

    private val SSL_SONAME = Regex("lib(?:ssl|crypto)\\.so\\.\\d+")

    /**
     * The versioned OpenSSL libraries (libssl.so.4, libcrypto.so.4...) that [binary] links and [libDir] lacks.
     * Read from the names in the binary's string table, so it also works for a binary that cannot be loaded.
     */
    @JvmStatic
    fun missingOpenSslLibs(binary: File, libDir: File): List<String> {
        if (!binary.isFile) return emptyList()
        val text = runCatching { String(binary.readBytes(), Charsets.ISO_8859_1) }.getOrNull() ?: return emptyList()
        return SSL_SONAME.findAll(text).map { it.value }.distinct().filter { !File(libDir, it).exists() }.sorted().toList()
    }

    /**
     * Adds the OpenSSL libraries [binary] needs from Termux's newest openssl package: only those library files,
     * so the runtime's own OpenSSL 3 (used by curl, .NET and Jellyfin), its links and modules stay as they are.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun ensureOpenSslFor(context: Context, binary: File, prefixDir: File, progress: InstallProgress?) {
        val lib = File(prefixDir, "lib")
        val missing = missingOpenSslLibs(binary, lib)
        if (missing.isEmpty()) return
        val wanted = missing.map { "lib/$it" }.toSet()
        fetchAndExtract(context, "openssl", prefixDir, progress, "Installing ${missing.joinToString()}...") { it in wanted }
        val still = missingOpenSslLibs(binary, lib)
        if (still.isNotEmpty()) throw IOException("The openssl package has no " + still.joinToString())
        for (n in missing) runCatching { Os.chmod(File(lib, n).absolutePath, "755".toInt(8)) }
    }

    @Throws(Exception::class)
    private fun fetchAndExtract(
        context: Context, pkgName: String, prefixDir: File, progress: InstallProgress?, step: String,
        only: ((String) -> Boolean)?,
    ) {
        fun checkCancel(deb: File? = null) {
            if (progress?.isCancelled == true) {
                deb?.delete()
                throw InterruptedException("Installation cancelled")
            }
        }
        checkCancel()
        val pkg = pkgName.lowercase(Locale.ROOT)
        // The newest version in the mirror's index comes first (Termux removes old versions); the built-in list is
        // only the fallback when the index cannot be read.
        var rel = cached(pkg) ?: lookupInIndex(pkg) ?: POOL[pkg]
            ?: throw IOException("Unable to resolve debian package URL for: $pkgName")
        progress?.setMessage(step)
        val deb = File(context.cacheDir, "$pkgName.deb")
        val cb = object : Downloader.Callback {
            override fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double) {
                progress?.updateDownloadProgress(step, currentBytes, totalBytes, speedKbps)
            }
            override fun isCancelled() = progress?.isCancelled == true
        }
        var lastErr: Exception? = null
        fun tryMirrors(path: String): Boolean {
            for (mirror in MIRRORS) {
                checkCancel(deb)
                try {
                    Downloader.download(mirror + path, deb, cb)
                    // A mirror may answer a missing file with an HTML page and status 200: only a real .deb (an ar archive) counts.
                    if (deb.length() > 0 && isArArchive(deb)) return true
                    lastErr = IOException("$mirror$path is not a package (the mirror sent another file)")
                    deb.delete()
                } catch (ie: InterruptedException) {
                    deb.delete()
                    throw ie
                } catch (e: Exception) {
                    lastErr = e
                    Log.w(TAG, "Download failed from $mirror$path: " + e.message)
                }
            }
            return false
        }
        var ok = tryMirrors(rel)
        if (!ok) {
            Log.w(TAG, "All mirrors failed for $pkgName ($rel), looking it up in the index again")
            synchronized(indexCache) { indexCache.remove(pkg) }
            val fresh = lookupInIndex(pkg)
            if (fresh != null && fresh != rel) {
                rel = fresh
                ok = tryMirrors(rel)
            }
            val known = POOL[pkg]
            if (!ok && known != null && known != rel) ok = tryMirrors(known)
        }
        if (!ok) {
            deb.delete()
            throw lastErr ?: IOException("Failed to download package $pkgName from all mirrors")
        }
        checkCancel(deb)
        progress?.setStep(com.medram.aurelserver.ui.F.tf("Unpacking {0}…", pkgName), "")
        Archives.extractDeb(deb, prefixDir, only)
        deb.delete()
    }
}
