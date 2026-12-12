package com.medram.aurelserver.storage

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Moves the content of one media folder into another (merge), safely and resumably.
 *
 *  - On the same volume each entry is renamed (instant, no extra space).
 *  - Across volumes files are copied to a temporary name, the size is verified, the temp file is renamed into
 *    place and only then the source file is deleted. An interrupted move never loses a file.
 *  - Folders are merged. A file that already exists at the destination with the same size is treated as already
 *    moved (the source copy is removed), so a cancelled move can simply be started again. A different file with
 *    the same name is kept as "name (2).ext".
 *
 * Plain java.io, no Android dependencies, so it is unit tested on the JVM.
 */
object MediaMover {

    fun interface Listener {
        /** Called after every file; [current] is the file just handled (may be null). */
        fun onProgress(filesDone: Long, filesTotal: Long, bytesDone: Long, bytesTotal: Long, current: String?)
    }

    class Stats {
        @JvmField var files: Long = 0
        @JvmField var bytes: Long = 0
        @JvmField var truncated: Boolean = false
    }

    class Result {
        @JvmField var filesMoved: Long = 0
        @JvmField var bytesMoved: Long = 0
        @JvmField var filesSkippedIdentical: Long = 0
        @JvmField var filesRenamed: Long = 0
        @JvmField var cancelled: Boolean = false
        @JvmField val errors: MutableList<String> = ArrayList()

        fun ok(): Boolean = !cancelled && errors.isEmpty()
    }

    private const val BUF = 256 * 1024
    private const val TMP_SUFFIX = ".jellyarr-part"

    /** Size and file count of a folder (canonical paths stop symlink loops). Stops counting after [maxFiles]. */
    @JvmStatic
    fun measure(dir: File?, maxFiles: Long): Stats {
        val s = Stats()
        if (dir != null && dir.isDirectory) walk(dir, s, maxFiles, 0, HashSet())
        return s
    }

    private fun walk(dir: File, s: Stats, maxFiles: Long, depth: Int, seen: MutableSet<String>) {
        if (depth > 16 || s.files >= maxFiles) {
            s.truncated = true
            return
        }
        try {
            if (!seen.add(dir.canonicalPath)) return
        } catch (_: IOException) {
            return
        }
        val kids = dir.listFiles() ?: return
        for (k in kids) {
            if (s.files >= maxFiles) {
                s.truncated = true
                return
            }
            if (k.isDirectory) {
                walk(k, s, maxFiles, depth + 1, seen)
            } else if (k.isFile) {
                s.files++
                s.bytes += k.length()
            }
        }
    }

    /** True when [child] is [parent] or lies inside it. */
    @JvmStatic
    fun isInside(child: File, parent: File): Boolean = try {
        val c = child.canonicalPath
        val p = parent.canonicalPath
        c == p || c.startsWith(if (p.endsWith(File.separator)) p else p + File.separator)
    } catch (_: IOException) {
        false
    }

    /**
     * Moves everything inside [src] into [dst] (created when missing). [src] itself stays, empty.
     * [cancel] is checked between files.
     */
    @JvmStatic
    fun move(src: File?, dst: File?, listener: Listener?, cancel: AtomicBoolean?): Result {
        val r = Result()
        if (src == null || !src.isDirectory) {
            r.errors.add("Source folder does not exist")
            return r
        }
        if (dst == null) {
            r.errors.add("No destination")
            return r
        }
        if (isInside(dst, src) || isInside(src, dst)) {
            r.errors.add("Source and destination overlap")
            return r
        }
        if (!dst.isDirectory && !dst.mkdirs()) {
            r.errors.add("Cannot create ${dst.absolutePath}")
            return r
        }
        val total = measure(src, Long.MAX_VALUE)
        moveChildren(src, dst, r, Progress(listener, total.files, total.bytes), cancel ?: AtomicBoolean(false))
        return r
    }

    private class Progress(val l: Listener?, val filesTotal: Long, val bytesTotal: Long) {
        var files = 0L
        var bytes = 0L

        fun fileDone(size: Long, name: String?) {
            files++
            bytes += size
            l?.onProgress(files, filesTotal, bytes, bytesTotal, name)
        }
    }

    private fun moveChildren(srcDir: File, dstDir: File, r: Result, p: Progress, cancel: AtomicBoolean) {
        val kids = srcDir.listFiles()
        if (kids == null) {
            r.errors.add("Cannot read ${srcDir.absolutePath}")
            return
        }
        for (k in kids) {
            if (cancel.get()) {
                r.cancelled = true
                return
            }
            if (k.name.endsWith(TMP_SUFFIX)) continue // leftover of an interrupted copy
            var target = File(dstDir, k.name)
            if (k.isDirectory) {
                if (!target.exists()) {
                    val st = measure(k, Long.MAX_VALUE)
                    if (k.renameTo(target)) {
                        // whole folder moved in one step (same volume)
                        r.filesMoved += st.files
                        r.bytesMoved += st.bytes
                        p.files += st.files - 1
                        p.bytes += st.bytes
                        p.fileDone(0, k.name)
                        continue
                    }
                    if (!target.mkdirs()) {
                        r.errors.add("Cannot create ${target.absolutePath}")
                        continue
                    }
                } else if (!target.isDirectory) {
                    target = uniqueName(dstDir, k.name)
                    if (!target.mkdirs()) {
                        r.errors.add("Cannot create ${target.absolutePath}")
                        continue
                    }
                    r.filesRenamed++
                }
                moveChildren(k, target, r, p, cancel)
                if (r.cancelled) return
                val left = k.list()
                if (left != null && left.isEmpty()) k.delete()
            } else if (k.isFile) {
                moveFile(k, dstDir, target, r, p)
            }
        }
    }

    private fun moveFile(f: File, dstDir: File, target0: File, r: Result, p: Progress) {
        var target = target0
        val size = f.length()
        try {
            if (target.exists()) {
                if (target.isFile && target.length() == size) {
                    // already there (an earlier, interrupted run): drop the source copy
                    if (!f.delete()) r.errors.add("Cannot delete ${f.absolutePath}")
                    r.filesSkippedIdentical++
                    p.fileDone(size, f.name)
                    return
                }
                target = uniqueName(dstDir, f.name)
                r.filesRenamed++
            }
            if (!f.renameTo(target)) {
                copyVerified(f, target)
                if (!f.delete()) r.errors.add("Copied but could not delete ${f.absolutePath}")
            }
            r.filesMoved++
            r.bytesMoved += size
        } catch (e: IOException) {
            r.errors.add("${f.name}: ${e.message}")
        }
        p.fileDone(size, f.name)
    }

    @Throws(IOException::class)
    private fun copyVerified(src: File, dst: File) {
        val tmp = File(dst.parentFile, dst.name + TMP_SUFFIX)
        val buf = ByteArray(BUF)
        try {
            src.inputStream().use { input ->
                java.io.FileOutputStream(tmp).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
        if (tmp.length() != src.length()) {
            tmp.delete()
            throw IOException("size check failed")
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete()
            throw IOException("cannot finish copy")
        }
        dst.setLastModified(src.lastModified())
    }

    /** "name (2).ext", "name (3).ext"... the first that does not exist. */
    @JvmStatic
    fun uniqueName(dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (true) {
            val f = File(dir, "$base ($i)$ext")
            if (!f.exists()) return f
            i++
        }
    }
}
