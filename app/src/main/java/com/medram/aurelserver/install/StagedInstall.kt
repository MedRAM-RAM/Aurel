package com.medram.aurelserver.install

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Moves freshly unpacked files from a staging folder into the prefix, keeping every file it replaces in a backup
 * folder, so the change can be undone. Everything is a rename on one volume: nothing is copied.
 */
object StagedInstall {
    class Journal(val prefix: File, val backup: File) {
        internal val committed = ArrayList<File>()
        internal val createdDirs = ArrayList<File>()
        internal val movedAside = ArrayList<Pair<File, File>>()
        internal val dirMoves = ArrayList<Pair<File, File>>()
    }

    private fun exists(f: File) = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun isRealDir(f: File) = Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun move(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (!from.renameTo(to)) throw IOException("Could not move ${from.path} to ${to.path}")
    }

    /** Whole folders in [replaceDirs] (paths below the prefix) are swapped; all other files are merged in. */
    @JvmStatic
    fun commit(staging: File, prefix: File, backup: File, replaceDirs: List<String>): Journal {
        val j = Journal(prefix, backup)
        try {
            for (rel in replaceDirs) {
                val target = File(prefix, rel)
                if (exists(target)) {
                    val bk = File(backup, rel)
                    move(target, bk)
                    j.dirMoves.add(target to bk)
                }
            }
            merge(staging, prefix, backup, "", j)
        } catch (t: Throwable) {
            rollback(j)
            throw t
        }
        return j
    }

    private fun merge(srcDir: File, prefix: File, backup: File, rel: String, j: Journal) {
        val kids = srcDir.listFiles() ?: return
        for (k in kids) {
            val r = if (rel.isEmpty()) k.name else "$rel/${k.name}"
            val target = File(prefix, r)
            if (isRealDir(k)) {
                if (exists(target) && !isRealDir(target)) {
                    val bk = File(backup, r)
                    move(target, bk)
                    j.movedAside.add(target to bk)
                }
                if (!exists(target)) {
                    if (!target.mkdirs()) throw IOException("Could not create ${target.path}")
                    j.createdDirs.add(target)
                }
                merge(k, prefix, backup, r, j)
            } else {
                if (exists(target)) {
                    val bk = File(backup, r)
                    if (isRealDir(target)) throw IOException("${target.path} is a folder, a file was expected")
                    move(target, bk)
                    j.movedAside.add(target to bk)
                }
                move(k, target)
                j.committed.add(target)
            }
        }
    }

    /** Puts everything back as it was before [commit]. */
    @JvmStatic
    fun rollback(j: Journal) {
        for (f in j.committed.asReversed()) runCatching { Files.deleteIfExists(f.toPath()) }
        for (d in j.createdDirs.asReversed()) runCatching { d.delete() }
        for ((target, bk) in j.movedAside.asReversed()) runCatching {
            runCatching { Files.deleteIfExists(target.toPath()) }
            move(bk, target)
        }
        for ((target, bk) in j.dirMoves.asReversed()) runCatching {
            if (exists(target)) target.deleteRecursively()
            move(bk, target)
        }
    }
}
