package com.jellyarr.app.services

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.function.BooleanSupplier

/**
 * Carries out an [OrganizePlanner] plan: moves or copies each file (and its subtitles) to its place, checks the size
 * of what it wrote, records every operation in the [OrganizeJournal] (so it can be undone) and reports file by file.
 *
 * A file that is replaced is not deleted: it goes to "<library>/.jellyarr-trash/<run>/" for 7 days, and undo puts it
 * back. After a move, folders left empty in the download folder are removed. Plain Kotlin (no Android).
 */
object OrganizeExecutor {

    /** What to do when the destination already exists. */
    enum class Conflict { SKIP, REPLACE, KEEP_BOTH }

    class Result internal constructor(
        @JvmField val plan: OrganizePlanner.Plan,
        @JvmField val finalDestination: File,
        /** "done", "skipped" or "failed". */
        @JvmField val status: String,
        @JvmField val message: String,
    ) {
        fun ok(): Boolean = status == "done"
    }

    fun interface Listener {
        /** Called before each file; [index] counts from 0. */
        fun onFile(index: Int, total: Int, src: File)
    }

    const val TRASH_DIR = ".jellyarr-trash"
    private const val TRASH_DAYS = 7L

    /** Runs the plan. A cancelled run stops before the next file; what was done stays done (and in the journal). */
    @JvmStatic
    fun run(
        plans: List<OrganizePlanner.Plan>,
        move: Boolean,
        conflict: Conflict,
        journal: OrganizeJournal?,
        listener: Listener?,
        cancelled: BooleanSupplier?,
    ): List<Result> {
        val batch = System.currentTimeMillis()
        plans.mapNotNull { it.libraryRoot }.distinct().forEach { purgeTrash(it, batch) }
        val out = ArrayList<Result>()
        for ((i, p) in plans.withIndex()) {
            if (cancelled != null && cancelled.asBoolean) break
            listener?.onFile(i, plans.size, p.source)
            out.add(one(p, move, conflict, journal, batch))
        }
        return out
    }

    private fun one(p: OrganizePlanner.Plan, move: Boolean, conflict: Conflict, journal: OrganizeJournal?, batch: Long): Result {
        val src = p.source
        var dst = p.destination
        try {
            if (!src.isFile) return Result(p, dst, "failed", "The file is no longer there.")
            if (src.absoluteFile == dst.absoluteFile) return Result(p, dst, "skipped", "Already in place.")
            var trashed: File? = null
            if (dst.exists()) {
                if (conflict == Conflict.SKIP || (p.sameFile && !move)) {
                    return Result(p, dst, "skipped", if (p.sameFile) "The same file is already there." else "A file with that name is already there.")
                }
                if (conflict == Conflict.KEEP_BOTH) {
                    dst = uniqueName(dst)
                } else {
                    trashed = toTrash(dst, p.libraryRoot, batch) ?: return Result(p, dst, "failed", "Cannot replace the existing file.")
                }
            }
            val created = makeParents(dst) ?: run {
                trashed?.let { restore(it, dst) }
                return Result(p, dst, "failed", "Cannot create ${dst.parentFile?.name}.")
            }
            val size = src.length()
            try {
                transfer(src, dst, move)
            } catch (e: IOException) {
                trashed?.let { restore(it, dst) }
                throw e
            }
            journal?.add(batch, move, src, dst, size, trashed != null, created, trashed)

            var subs = 0
            for (s in p.sidecars) {
                if (!s.source.isFile) continue
                val sDst = if (s.destination.exists()) uniqueName(s.destination) else s.destination
                try {
                    val sSize = s.source.length()
                    transfer(s.source, sDst, move)
                    journal?.add(batch, move, s.source, sDst, sSize, false, emptyList(), null)
                    subs++
                } catch (_: IOException) {
                    // a subtitle that cannot be moved does not fail the video
                }
            }
            if (move) removeEmptyParents(src.parentFile, p.sourceRoot)
            val msg = buildString {
                if (trashed != null) append("Replaced the existing file.")
                if (subs > 0) {
                    if (isNotEmpty()) append(' ')
                    append(if (subs == 1) "1 subtitle too." else "$subs subtitles too.")
                }
            }
            return Result(p, dst, "done", msg)
        } catch (t: Throwable) {
            return Result(p, dst, "failed", t.message ?: t.javaClass.simpleName)
        }
    }

    /** Moves (a rename when on the same storage, else a checked copy) or copies [src] to [dst]. */
    private fun transfer(src: File, dst: File, move: Boolean) {
        if (move) {
            makeParents(dst)
            if (!src.renameTo(dst)) {
                copyVerified(src, dst)
                if (!src.delete()) throw IOException("Copied, but the original could not be removed.")
            }
        } else {
            makeParents(dst)
            copyVerified(src, dst)
        }
    }

    /** Creates the missing folders above [f]; returns the ones it made (deepest first), null when it cannot. */
    private fun makeParents(f: File): List<File>? {
        val dir = f.parentFile ?: return emptyList()
        val missing = ArrayList<File>()
        var d: File? = dir
        while (d != null && !d.exists()) {
            missing.add(d)
            d = d.parentFile
        }
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return missing
    }

    /** After a move: the release folder and its parents, when now empty, up to (not including) the download root. */
    @JvmStatic
    fun removeEmptyParents(start: File?, stopAt: File?) {
        if (stopAt == null) return
        val stop = stopAt.absoluteFile
        var d = start?.absoluteFile
        while (d != null && d != stop && d.absolutePath.startsWith(stop.absolutePath + "/")) {
            val left = d.list() ?: return
            if (left.isNotEmpty() || !d.delete()) return
            d = d.parentFile
        }
    }

    /** Moves an existing file into this run's trash folder; null when it cannot. */
    private fun toTrash(f: File, libraryRoot: File?, batch: Long): File? {
        val root = libraryRoot ?: f.parentFile ?: return null
        val rel = f.absolutePath.removePrefix(root.absolutePath + "/").let { if (it == f.absolutePath) f.name else it }
        val t = File(File(File(root, TRASH_DIR), batch.toString()), rel)
        t.parentFile?.mkdirs()
        if (t.exists()) t.delete()
        return if (f.renameTo(t)) t else null
    }

    private fun restore(trashed: File, to: File) {
        if (!to.exists()) trashed.renameTo(to)
    }

    /** Removes runs older than 7 days from the trash of one library folder. */
    @JvmStatic
    fun purgeTrash(libraryRoot: File, now: Long) {
        val runs = File(libraryRoot, TRASH_DIR).listFiles() ?: return
        val limit = now - TRASH_DAYS * 24 * 3600_000L
        for (r in runs) {
            val t = r.name.toLongOrNull() ?: continue
            if (t < limit) r.deleteRecursively()
        }
    }

    /** "Name.mkv" -> "Name (2).mkv", "Name (3).mkv"... */
    @JvmStatic
    fun uniqueName(f: File): File {
        val n = f.name
        val dot = n.lastIndexOf('.')
        val base = if (dot > 0) n.substring(0, dot) else n
        val ext = if (dot > 0) n.substring(dot) else ""
        for (i in 2 until 1000) {
            val c = File(f.parentFile, "$base ($i)$ext")
            if (!c.exists()) return c
        }
        return File(f.parentFile, "$base (${System.currentTimeMillis()})$ext")
    }

    /** Copies through a temporary name and renames, so a half-written file never has the final name. */
    @JvmStatic
    @Throws(IOException::class)
    fun copyVerified(src: File, dst: File) {
        val tmp = File(dst.parentFile, "." + dst.name + ".partial")
        try {
            FileInputStream(src).use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, 1 shl 20)
                    output.flush()
                    output.fd.sync()
                }
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
        if (tmp.length() != src.length()) {
            tmp.delete()
            throw IOException("The copy is incomplete (storage full?).")
        }
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) {
            tmp.delete()
            throw IOException("Cannot rename the copy.")
        }
    }
}
