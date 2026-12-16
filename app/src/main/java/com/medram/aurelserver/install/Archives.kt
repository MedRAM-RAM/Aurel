package com.medram.aurelserver.install

import android.system.Os
import android.util.Log
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Unpacks .tar.gz, .zip and .deb files, refusing entries that would land outside the target folder. */
object Archives {
    private const val TAG = "Archives"

    /** Prefixes a Termux package uses for its files; they are stripped so the files land in our own prefix. */
    private val USR_PREFIXES = listOf("data/data/com.termux/files/usr/", "data/data/com.medram.aurelserver/files/usr/", "data/data/com.jellyarr.app/files/usr/", "usr/")

    private fun inside(file: File, root: String): Boolean {
        val p = file.canonicalPath
        return p == root || p.startsWith(root + File.separator)
    }

    private fun removeQuietly(f: File) {
        runCatching { Os.remove(f.absolutePath) }
        runCatching { f.delete() }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun extractTarGz(archive: File, targetDir: File) {
        targetDir.mkdirs()
        val root = targetDir.canonicalPath
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { ti ->
            while (true) {
                val entry = ti.nextEntry ?: break
                val name = entry.name ?: continue
                if (name.contains("..")) continue
                val cur = File(targetDir, name)
                if (!inside(cur, root)) throw SecurityException("Archive entry is outside target directory: $name")
                when {
                    entry.isSymbolicLink -> runCatching {
                        removeQuietly(cur)
                        Os.symlink(entry.linkName, cur.absolutePath)
                    }
                    entry.isDirectory -> cur.mkdirs()
                    else -> {
                        cur.parentFile?.mkdirs()
                        runCatching { Os.remove(cur.absolutePath) }
                        BufferedOutputStream(FileOutputStream(cur)).use { ti.copyTo(it, 32768) }
                        if (entry.mode and "111".toInt(8) != 0) cur.setExecutable(true, false)
                    }
                }
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun extractZip(zip: File, targetDir: File) {
        targetDir.mkdirs()
        val root = targetDir.canonicalPath
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            while (true) {
                val ze = zis.nextEntry ?: break
                val name = ze.name
                if (name == null || name.contains("..")) continue
                val cur = File(targetDir, name)
                if (!inside(cur, root)) throw SecurityException("Zip entry is outside target directory: $name")
                if (ze.isDirectory) {
                    cur.mkdirs()
                } else {
                    cur.parentFile?.mkdirs()
                    FileOutputStream(cur).use { zis.copyTo(it, 32768) }
                }
                zis.closeEntry()
            }
        }
    }

    /** Unpacks the data part of a Termux .deb into [prefixDir] (bin/, lib/...), rewriting absolute symlinks. */
    @JvmStatic
    @Throws(Exception::class)
    @JvmOverloads
    fun extractDeb(deb: File, prefixDir: File, only: ((String) -> Boolean)? = null) {
        prefixDir.mkdirs()
        val root = prefixDir.canonicalPath
        ArArchiveInputStream(BufferedInputStream(FileInputStream(deb))).use { ais ->
            while (true) {
                val ar = ais.nextEntry ?: break
                val arName = ar.name
                if (!arName.startsWith("data.tar")) continue
                val data: InputStream = when {
                    arName.endsWith(".xz") -> XZCompressorInputStream(ais)
                    arName.endsWith(".gz") -> GzipCompressorInputStream(ais)
                    else -> ais
                }
                TarArchiveInputStream(data).use { tis ->
                    while (true) {
                        val te = tis.nextEntry ?: break
                        var path = te.name.removePrefix("./")
                        USR_PREFIXES.firstOrNull { path.startsWith(it) }?.let { path = path.substring(it.length) }
                        if (path.isEmpty() || path.contains("..")) continue
                        if (only != null && !only(path)) continue
                        val out = File(prefixDir, path)
                        if (!inside(out, root)) throw SecurityException("Archive entry is outside prefix directory: ${te.name}")
                        when {
                            te.isSymbolicLink -> try {
                                out.parentFile?.mkdirs()
                                removeQuietly(out)
                                var link = te.linkName
                                if (link != null) {
                                    val abs = link.removePrefix("/")
                                    USR_PREFIXES.firstOrNull { abs.startsWith(it) && (link!!.startsWith("/") || it != "usr/") }
                                        ?.let { link = File(prefixDir, abs.substring(it.length)).absolutePath }
                                }
                                Os.symlink(link, out.absolutePath)
                            } catch (t: Throwable) {
                                Log.w(TAG, "Failed symlink for entry $path: " + t.message)
                            }
                            te.isDirectory -> out.mkdirs()
                            else -> {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { tis.copyTo(it, 32768) }
                                if (te.mode and "111".toInt(8) != 0 || path.startsWith("bin/")) out.setExecutable(true, false)
                            }
                        }
                    }
                }
                break
            }
        }
    }
}
