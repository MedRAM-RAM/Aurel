package com.jellyarr.app.services

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Everything the organizer moved or copied, kept in a small JSON file so any of it can be undone later.
 * A replaced file is kept in the trash ([OrganizeExecutor.TRASH_DIR]) and put back by undo. Plain Kotlin (no Android).
 */
class OrganizeJournal(private val file: File) {

    class Entry internal constructor(o: JSONObject) {
        @JvmField val id: Long = o.optLong("id")
        @JvmField val time: Long = o.optLong("time")
        @JvmField val batch: Long = o.optLong("batch")
        @JvmField val move: Boolean = o.optBoolean("move")
        @JvmField val src: String = o.optString("src")
        @JvmField val dst: String = o.optString("dst")
        @JvmField val size: Long = o.optLong("size")
        @JvmField val replaced: Boolean = o.optBoolean("replaced")
        @JvmField val undone: Boolean = o.optBoolean("undone")
        /** Where the file that was replaced waits (empty when none). */
        @JvmField val trashed: String = o.optString("trashed", "")
        internal val createdDirs: List<String> = o.optJSONArray("dirs").let { a ->
            (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
        }

        fun name(): String = File(dst).name
    }

    @Synchronized
    private fun read(): JSONArray = try {
        if (!file.exists()) JSONArray() else JSONArray(file.readText(Charsets.UTF_8))
    } catch (_: Throwable) {
        JSONArray()
    }

    @Synchronized
    private fun write(a: JSONArray) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            FileOutputStream(tmp).use { it.write(a.toString().toByteArray(Charsets.UTF_8)) }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (_: Throwable) {
            // the journal only serves undo
        }
    }

    /** Newest first. */
    @Synchronized
    fun list(): List<Entry> {
        val a = read()
        return (a.length() - 1 downTo 0).mapNotNull { a.optJSONObject(it)?.let(::Entry) }
    }

    @Synchronized
    internal fun add(
        batch: Long,
        move: Boolean,
        src: File,
        dst: File,
        size: Long,
        replaced: Boolean,
        createdDirs: List<File>,
        trashed: File?,
    ) {
        try {
            val a = read()
            val o = JSONObject()
                .put("id", System.nanoTime())
                .put("time", System.currentTimeMillis())
                .put("batch", batch)
                .put("move", move)
                .put("src", src.absolutePath)
                .put("dst", dst.absolutePath)
                .put("size", size)
                .put("replaced", replaced)
                .put("dirs", JSONArray(createdDirs.map { it.absolutePath }))
            if (trashed != null) o.put("trashed", trashed.absolutePath)
            a.put(o)
            while (a.length() > MAX_ENTRIES) a.remove(0)
            write(a)
        } catch (_: Throwable) {
            // see write()
        }
    }

    @Synchronized
    private fun markUndone(id: Long) {
        val a = read()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optLong("id") == id) o.put("undone", true)
        }
        write(a)
    }

    /** Puts one operation back. Returns null on success, otherwise why not. */
    fun undo(e: Entry): String? {
        if (e.undone) return "Already undone."
        val src = File(e.src)
        val dst = File(e.dst)
        return try {
            if (e.move) {
                if (!dst.isFile) return "The moved file is no longer there."
                if (src.exists()) return "The original place is taken by another file."
                val dir = src.parentFile
                if (dir != null && !dir.isDirectory && !dir.mkdirs()) return "Cannot recreate the original folder."
                if (!dst.renameTo(src)) {
                    OrganizeExecutor.copyVerified(dst, src)
                    if (!dst.delete()) return "Copied back, but the moved file could not be removed."
                }
            } else {
                if (!dst.isFile) return "The copy is no longer there."
                if (dst.length() != e.size) return "The copy was changed since: not deleted."
                if (!dst.delete()) return "Cannot delete the copy."
            }
            // the file this operation replaced comes back from the trash
            if (e.trashed.isNotEmpty()) {
                val t = File(e.trashed)
                if (t.isFile && !dst.exists()) t.renameTo(dst)
            }
            // folders this operation created, deepest first, only when empty
            for (d in e.createdDirs.sortedByDescending { it.length }) {
                val f = File(d)
                if (f.isDirectory && f.list()?.isEmpty() == true) f.delete()
            }
            markUndone(e.id)
            null
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    private companion object {
        const val MAX_ENTRIES = 400
    }
}
