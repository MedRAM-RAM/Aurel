package com.medram.aurelserver.notifications

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One entry of the in-app notification list. [title] is an English key shown through I18n; [text] is free text. */
class Notice(
    val id: Long,
    val timeMs: Long,
    val kind: String,
    val title: String,
    val text: String,
    val read: Boolean,
)

/**
 * The notifications the app keeps for the user (a finished download, a service that stopped, an update...), saved
 * as one JSON file. Newest first, capped, and an identical notice repeated within [dedupeMs] is dropped so a
 * restarting service cannot fill the list.
 */
class NoticeStore(private val file: File, private val max: Int = 200, private val dedupeMs: Long = 60_000L) {

    private var cache: MutableList<Notice>? = null
    private var nextId = 1L

    @Synchronized
    private fun list(): MutableList<Notice> {
        cache?.let { return it }
        val out = ArrayList<Notice>()
        try {
            if (file.isFile) {
                val a = JSONArray(file.readText())
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    out.add(Notice(o.optLong("i"), o.optLong("t"), o.optString("k"), o.optString("n"), o.optString("x"), o.optBoolean("r")))
                }
            }
        } catch (_: Exception) {
            out.clear()
        }
        nextId = (out.maxOfOrNull { it.id } ?: 0L) + 1
        cache = out
        return out
    }

    private fun save(l: List<Notice>) {
        try {
            val a = JSONArray()
            for (n in l) {
                a.put(JSONObject().put("i", n.id).put("t", n.timeMs).put("k", n.kind).put("n", n.title).put("x", n.text).put("r", n.read))
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(a.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(a.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    /** Adds a notice; returns it, or null when the same one was added a moment ago. */
    @Synchronized
    fun add(kind: String, title: String, text: String, now: Long): Notice? {
        val l = list()
        if (l.any { it.kind == kind && it.title == title && it.text == text && now - it.timeMs in 0 until dedupeMs }) return null
        val n = Notice(nextId++, now, kind, title, text, false)
        l.add(0, n)
        while (l.size > max) l.removeAt(l.size - 1)
        save(l)
        return n
    }

    /** Newest first. */
    @Synchronized
    fun all(): List<Notice> = list().toList()

    @Synchronized
    fun unread(): Int = list().count { !it.read }

    @Synchronized
    fun markAllRead() {
        val l = list()
        if (l.none { !it.read }) return
        for (i in l.indices) {
            val n = l[i]
            if (!n.read) l[i] = Notice(n.id, n.timeMs, n.kind, n.title, n.text, true)
        }
        save(l)
    }

    @Synchronized
    fun markRead(id: Long) {
        val l = list()
        val i = l.indexOfFirst { it.id == id && !it.read }
        if (i < 0) return
        val n = l[i]
        l[i] = Notice(n.id, n.timeMs, n.kind, n.title, n.text, true)
        save(l)
    }

    @Synchronized
    fun remove(id: Long) {
        val l = list()
        if (l.removeAll { it.id == id }) save(l)
    }

    @Synchronized
    fun clear() {
        val l = list()
        l.clear()
        save(l)
    }
}
