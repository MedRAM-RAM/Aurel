package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.notifications.NotificationCenter
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Persistent, append-only log of everything that happens to Transmission downloads
 * (added, completed, failed, paused, cancelled, removed...). Stored as JSON lines in the app's
 * private files directory and trimmed automatically.
 */
object TransmissionHistory {

    private const val TAG = "TransmissionHistory"
    private const val FILE_NAME = "transmission_history.jsonl"
    private const val MAX_LINES = 1500
    private const val TRIM_TO = 1000

    const val ADDED = "ADDED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val RECOVERED = "RECOVERED"
    const val PAUSED = "PAUSED"
    const val RESUMED = "RESUMED"
    const val CANCELLED = "CANCELLED"
    const val REMOVED = "REMOVED"
    const val AUTO_RECHECK = "AUTO-RECHECK"
    const val AUTO_CLEANUP = "AUTO-CLEANUP"

    class Entry internal constructor(
        @JvmField val timeMs: Long,
        @JvmField val event: String,
        @JvmField val name: String,
        @JvmField val detail: String
    )

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, if (QBit.enabled(ctx)) "qbit_history.jsonl" else FILE_NAME)

    @Synchronized
    @JvmStatic
    fun append(ctx: Context, event: String?, name: String?, detail: String?) {
        try {
            val o = JSONObject()
            o.put("t", System.currentTimeMillis())
            o.put("e", event)
            o.put("n", name ?: "")
            o.put("d", detail ?: "")
            val f = file(ctx)
            FileOutputStream(f, true).use { it.write((o.toString() + "\n").toByteArray(Charsets.UTF_8)) }
            if (f.length() > 400_000L) trim(f)
            when (event) {
                ADDED -> NotificationCenter.post(ctx, NotificationCenter.DOWNLOAD, "Download added", name ?: "")
                COMPLETED -> NotificationCenter.post(ctx, NotificationCenter.DOWNLOAD, "Download finished", name ?: "")
                FAILED -> NotificationCenter.post(ctx, NotificationCenter.DOWNLOAD, "Download failed", name ?: "")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "append failed: " + t.message)
        }
    }

    private fun trim(f: File) {
        try {
            val lines = readLines(f)
            if (lines.size <= MAX_LINES && f.length() < 800_000L) return
            val keep = lines.subList(maxOf(0, lines.size - TRIM_TO), lines.size)
            FileOutputStream(f, false).use { fos ->
                for (l in keep) fos.write((l + "\n").toByteArray(Charsets.UTF_8))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "trim failed: " + t.message)
        }
    }

    private fun readLines(f: File): MutableList<String> {
        if (!f.exists()) return ArrayList()
        return f.readLines(Charsets.UTF_8).filterTo(ArrayList()) { it.trim().isNotEmpty() }
    }

    /** Returns up to [limit] entries, newest first. */
    @Synchronized
    @JvmStatic
    fun read(ctx: Context, limit: Int): List<Entry> {
        val out = ArrayList<Entry>()
        try {
            val lines = readLines(file(ctx))
            lines.reverse()
            for (l in lines) {
                if (out.size >= limit) break
                try {
                    val o = JSONObject(l)
                    out.add(Entry(o.optLong("t"), o.optString("e"), o.optString("n"), o.optString("d")))
                } catch (ignored: Throwable) {}
            }
        } catch (t: Throwable) {
            Log.w(TAG, "read failed: " + t.message)
        }
        return out
    }

    @Synchronized
    @JvmStatic
    fun clear(ctx: Context) {
        try {
            val f = file(ctx)
            if (f.exists()) f.delete()
        } catch (ignored: Throwable) {}
    }
}
