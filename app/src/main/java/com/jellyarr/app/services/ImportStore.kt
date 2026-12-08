package com.jellyarr.app.services

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the automatic import remembers between passes, in one SharedPreferences file: the files waiting for the user,
 * the files they ignored, the files imported (for the downloads cleanup) and the titles the app added itself.
 * Every read-modify-write is under one small lock, so a user action never waits for a whole pass.
 */
internal object ImportStore {

    private const val PREFS = "jellyarr_auto_import"
    const val K_ENABLED = "enabled"
    private const val K_PENDING = "pending"
    private const val K_IGNORED = "ignored"
    private const val K_ADDED = "added_by_us"
    const val K_LAST_RUN = "last_run"
    const val K_LAST_SUMMARY = "last_summary"
    private const val K_IMPORTED = "imported"

    private val lock = Any()

    fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readArray(c: Context, k: String): JSONArray =
        try { JSONArray(prefs(c).getString(k, "[]")) } catch (_: Throwable) { JSONArray() }

    private fun readObject(c: Context, k: String): JSONObject =
        try { JSONObject(prefs(c).getString(k, "{}")) } catch (_: Throwable) { JSONObject() }

    // ---------------------------------------------------------------- pending

    fun pendingList(c: Context): List<JSONObject> {
        val a = readArray(c, K_PENDING)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    fun pendingMap(c: Context): LinkedHashMap<String, JSONObject> =
        synchronized(lock) { LinkedHashMap<String, JSONObject>().apply { pendingList(c).forEach { put(it.optString("path"), it) } } }

    fun pending(c: Context, path: String): JSONObject? = pendingMap(c)[path]

    /** Changes the waiting list under the lock; returns true when it changed. */
    fun editPending(c: Context, edit: (MutableMap<String, JSONObject>) -> Unit): Boolean = synchronized(lock) {
        val m = pendingMap(c)
        edit(m)
        val after = JSONArray().apply { m.values.forEach { put(it) } }.toString()
        val before = prefs(c).getString(K_PENDING, "[]")
        if (before == after) return false
        prefs(c).edit().putString(K_PENDING, after).apply()
        true
    }

    // ---------------------------------------------------------------- ignored

    fun isIgnored(c: Context, path: String, size: Long): Boolean {
        val ig = readObject(c, K_IGNORED)
        return ig.has(path) && ig.optLong(path) == size
    }

    fun ignore(c: Context, path: String, size: Long) = synchronized(lock) {
        val ig = readObject(c, K_IGNORED)
        ig.put(path, size)
        // forget files that are gone
        val gone = ig.keys().asSequence().filter { !File(it).exists() }.toList()
        gone.forEach { ig.remove(it) }
        prefs(c).edit().putString(K_IGNORED, ig.toString()).apply()
    }

    // ---------------------------------------------------------------- imported

    fun ownImported(c: Context): Map<String, Long> {
        val o = readObject(c, K_IMPORTED)
        return o.keys().asSequence().associateWith { o.optLong(it) }
    }

    fun recordImported(c: Context, path: String) = synchronized(lock) {
        try {
            val o = readObject(c, K_IMPORTED)
            if (!o.has(path)) o.put(path, System.currentTimeMillis())
            val gone = o.keys().asSequence().filter { !File(it).exists() }.toList()
            gone.forEach { o.remove(it) }
            prefs(c).edit().putString(K_IMPORTED, o.toString()).apply()
        } catch (_: Throwable) {
            // only used to clean up later
        }
    }

    // ---------------------------------------------------------------- added by us

    fun isAddedByUs(c: Context, svc: String, id: Int): Boolean {
        val a = readObject(c, K_ADDED).optJSONArray(svc) ?: return false
        return (0 until a.length()).any { a.optInt(it) == id }
    }

    fun markAddedByUs(c: Context, svc: String, id: Int) = synchronized(lock) {
        try {
            val o = readObject(c, K_ADDED)
            val a = o.optJSONArray(svc) ?: JSONArray()
            a.put(id)
            while (a.length() > 200) a.remove(0)
            o.put(svc, a)
            prefs(c).edit().putString(K_ADDED, o.toString()).apply()
        } catch (_: Throwable) {
            // only a hint
        }
    }
}
