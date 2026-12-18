package com.medram.aurelserver.services

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A stalled torrent or a metadata fetch can have zero speed while still downloading. */
internal object DownloadSwitchGuard {
    /** HAS_DOWNLOADS: the current client still holds torrents (running, or finished and not imported yet). */
    enum class Result { READY, ACTIVE, UNAVAILABLE, WIFI_ONLY, HAS_DOWNLOADS }

    fun inspect(ctx: Context): Result = try {
        if (QBit.enabled(ctx)) {
            evaluate(JSONArray(QBit(ctx).get("torrents/info")), true)
        } else {
            val args = JSONObject().put("fields", JSONArray(listOf("status", "rateDownload")))
            evaluate(TransmissionApi.get(ctx).rpc("torrent-get", args, 5000).optJSONArray("torrents"), false)
        }
    } catch (_: Exception) {
        Result.UNAVAILABLE
    }

    fun evaluate(rows: JSONArray?, qbit: Boolean): Result {
        if (rows == null) return Result.UNAVAILABLE
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: return Result.UNAVAILABLE
            if (row.optLong(if (qbit) "dlspeed" else "rateDownload") > 0) return Result.ACTIVE
            if (qbit) {
                when (row.optString("state")) {
                    "stoppedDL", "pausedDL", "stoppedUP", "pausedUP", "uploading", "queuedUP",
                    "stalledUP", "forcedUP", "checkingUP" -> Unit
                    "downloading", "forcedDL", "stalledDL", "queuedDL", "metaDL", "forcedMetaDL",
                    "checkingDL", "checkingResumeData", "allocating", "moving" -> return Result.ACTIVE
                    else -> return Result.UNAVAILABLE
                }
            } else {
                when (row.optInt("status", -1)) {
                    0, 5, 6 -> Unit
                    1, 2, 3, 4 -> return Result.ACTIVE
                    else -> return Result.UNAVAILABLE
                }
            }
        }
        return Result.READY
    }
}
