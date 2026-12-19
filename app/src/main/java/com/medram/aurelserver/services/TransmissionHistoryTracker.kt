package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Polls the download client (Transmission or qBittorrent) and turns state changes into [TransmissionHistory] entries.
 * The last known state is persisted, so events that happen while the app is closed are still
 * detected (and attributed) on the next run.
 */
object TransmissionHistoryTracker {

    private const val TAG = "TransmissionHistoryTracker"
    private const val SNAPSHOT_FILE = "transmission_snapshot.json"

    private class Snap {
        var id = 0
        var name = ""
        var pct = 0.0
        var status = 0
        var err = ""
        var complete = false
        var size = 0L
    }

    /** Removal reasons noted just before a removal is sent to Transmission (key: id). */
    private val removalNotes = HashMap<Int, String>()

    /** Called right before a torrent is removed, so the log can say who removed it and whether files went too. */
    @Synchronized
    @JvmStatic
    fun noteRemoval(torrentId: Int, deleteData: Boolean, source: String?) {
        if (removalNotes.containsKey(torrentId)) return
        removalNotes[torrentId] = (source ?: "manual") + (if (deleteData) ", files deleted" else ", files kept")
    }

    private fun key(id: Int, name: String) = "$id|$name"

    @Synchronized
    @JvmStatic
    fun run(ctx: Context) {
        val app = ctx.applicationContext
        val msm = MediaStorageManager.getInstance(app) ?: return

        val torrents = msm.queryTransmissionTorrents()
        if (!msm.lastTransmissionQueryOk) return // Transmission unreachable: never guess removals.

        val loaded = loadSnapshot(app)
        val firstRun = loaded == null
        val old: Map<String, Snap> = loaded ?: HashMap()

        val now = HashMap<String, Snap>()
        for (t in torrents) {
            val s = Snap()
            s.id = t.id
            s.name = t.name ?: ("Torrent #" + t.id)
            s.pct = t.percentDone
            s.status = t.status
            s.err = t.errorString?.trim() ?: ""
            s.complete = t.percentDone >= 1.0 && t.leftUntilDone == 0L
            s.size = maxOf(0L, t.sizeWhenDone)
            val k = key(s.id, s.name)
            now[k] = s

            val prev = old[k]
            if (prev == null) {
                if (!firstRun) {
                    TransmissionHistory.append(app, TransmissionHistory.ADDED, s.name, "Size " + com.medram.aurelserver.util.Fmt.bytes(s.size))
                    if (s.complete) {
                        TransmissionHistory.append(app, TransmissionHistory.COMPLETED, s.name, "Already complete when added")
                    }
                }
                continue
            }
            if (!prev.complete && s.complete) {
                TransmissionHistory.append(app, TransmissionHistory.COMPLETED, s.name, com.medram.aurelserver.util.Fmt.bytes(s.size))
            }
            if (prev.err.isEmpty() && s.err.isNotEmpty()) {
                TransmissionHistory.append(app, TransmissionHistory.FAILED, s.name, s.err)
            } else if (prev.err.isNotEmpty() && s.err.isEmpty()) {
                TransmissionHistory.append(app, TransmissionHistory.RECOVERED, s.name, "Error cleared")
            }
            if (prev.status != 0 && s.status == 0 && !s.complete) {
                TransmissionHistory.append(app, TransmissionHistory.PAUSED, s.name, String.format(Locale.US, "at %.1f%%", s.pct * 100))
            } else if (prev.status == 0 && s.status != 0 && !s.complete) {
                TransmissionHistory.append(app, TransmissionHistory.RESUMED, s.name, String.format(Locale.US, "from %.1f%%", s.pct * 100))
            }
        }

        val client = QBit.name(app)
        for ((k, gone) in old) {
            if (now.containsKey(k)) continue
            val note = removalNotes.remove(gone.id)
            // Radarr / Sonarr import a finished download and remove it themselves. The poll can miss the last few percent
            // (the torrent finishes, is imported and removed between two polls), so a removal nobody in the app asked for,
            // seen at 90 % or more, is that import and not a cancel.
            val byArr = note == null && !gone.complete && gone.pct >= 0.9
            val done = gone.complete || byArr
            val event = if (done) TransmissionHistory.REMOVED else TransmissionHistory.CANCELLED
            val detail = when {
                gone.complete -> "Finished download removed"
                byArr -> String.format(Locale.US, "Finished and removed by Radarr / Sonarr (last seen at %.1f%%)", gone.pct * 100)
                else -> String.format(Locale.US, "Removed at %.1f%%", gone.pct * 100)
            } + (if (note != null) " ($note)" else if (!byArr) " (removed from $client)" else "")
            TransmissionHistory.append(app, event, gone.name, detail)
        }
        removalNotes.clear()

        saveSnapshot(app, now)
    }

    private fun snapFile(app: Context) = File(app.filesDir, if (QBit.enabled(app)) "qbit_snapshot.json" else SNAPSHOT_FILE)

    private fun loadSnapshot(app: Context): Map<String, Snap>? {
        val f = snapFile(app)
        if (!f.exists()) return null
        return try {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            val m = HashMap<String, Snap>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val s = Snap()
                s.id = o.optInt("id")
                s.name = o.optString("n")
                s.pct = o.optDouble("p")
                s.status = o.optInt("s")
                s.err = o.optString("e")
                s.complete = o.optBoolean("c")
                s.size = o.optLong("z")
                m[key(s.id, s.name)] = s
            }
            m
        } catch (t: Throwable) {
            Log.w(TAG, "snapshot load failed: " + t.message)
            null
        }
    }

    private fun saveSnapshot(app: Context, m: Map<String, Snap>) {
        try {
            val arr = JSONArray()
            for (s in m.values) {
                val o = JSONObject()
                o.put("id", s.id)
                o.put("n", s.name)
                o.put("p", s.pct)
                o.put("s", s.status)
                o.put("e", s.err)
                o.put("c", s.complete)
                o.put("z", s.size)
                arr.put(o)
            }
            snapFile(app).writeText(arr.toString(), Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "snapshot save failed: " + t.message)
        }
    }
}
