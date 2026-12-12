package com.medram.aurelserver.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** File helpers shared by the whole app (instead of a private copy per class). */
object Files {
    /** True when [f] itself is a symbolic link (pure java.io, works on every API level). */
    @JvmStatic
    fun isSymlink(f: File): Boolean = try {
        val parent = f.parentFile
        val inCanonicalDir = if (parent == null) f else File(parent.canonicalFile, f.name)
        inCanonicalDir.canonicalFile != inCanonicalDir.absoluteFile
    } catch (e: IOException) {
        false
    }

    /**
     * Deletes a file or folder tree. A symbolic link is removed as a link and never followed, so a link that points
     * to shared storage can not make the delete walk into (and wipe) the target folder. Returns true when the path is
     * gone afterwards.
     */
    @JvmStatic
    fun deleteRecursively(f: File?): Boolean {
        if (f == null || !f.exists() && !isSymlink(f)) return true
        try {
            f.setWritable(true, false)
        } catch (ignored: Throwable) {
            // best effort
        }
        if (f.isDirectory && !isSymlink(f)) {
            f.listFiles()?.forEach { deleteRecursively(it) }
        }
        return f.delete()
    }

    /** Copies [src] to [dst], creating the parent folder. */
    @JvmStatic
    @Throws(IOException::class)
    fun copy(src: File, dst: File) {
        val parent = dst.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
    }

    /** The whole file as UTF-8 text with "\n" line ends, or null when it can not be read. */
    @JvmStatic
    fun readText(f: File): String? = try {
        FileInputStream(f).use { input ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                bos.write(buf, 0, n)
            }
            String(bos.toByteArray(), Charsets.UTF_8)
        }
    } catch (t: Throwable) {
        null
    }

    /** Writes UTF-8 text; returns false on failure. */
    @JvmStatic
    fun writeText(f: File, content: String): Boolean = try {
        FileOutputStream(f).use { it.write(content.toByteArray(Charsets.UTF_8)) }
        true
    } catch (t: Throwable) {
        false
    }
}
