package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.MediaStorageManager

/**
 * When a torrent reports any error, re-verifies its local data and starts it again.
 * Uses an exponential cool-down per torrent (5, 10, 20, 40, 80 minutes) and gives up after
 * [MAX_ATTEMPTS] tries until the error clears, so a permanently failing tracker cannot
 * keep the CPU busy re-hashing the same data.
 */
object TransmissionAutoRecheck {

    private const val TAG = "TransmissionAutoRecheck"
    private const val BASE_COOLDOWN_MS = 5L * 60L * 1000L
    private const val MAX_ATTEMPTS = 5

    private class Attempt {
        var count = 0
        var lastMs = 0L
    }

    private val attempts = HashMap<Int, Attempt>()

    @Synchronized
    @JvmStatic
    fun run(ctx: Context): Int {
        val app = ctx.applicationContext
        val msm = MediaStorageManager.getInstance(app) ?: return 0

        val torrents = msm.queryTransmissionTorrents()
        val now = System.currentTimeMillis()
        var fired = 0
        val stillFailing = HashSet<Int>()

        for (t in torrents) {
            if (t.lifecycleState != MediaStorageManager.DownloadLifecycleState.ERROR) continue
            stillFailing.add(t.id)
            // Already being verified or waiting to be verified.
            if (t.status == 1 || t.status == 2) continue

            val a = attempts.getOrPut(t.id) { Attempt() }
            if (a.count >= MAX_ATTEMPTS) continue
            val cooldown = BASE_COOLDOWN_MS shl a.count
            if (a.count > 0 && now - a.lastMs < cooldown) continue

            a.count++
            a.lastMs = now
            val verified = msm.recheckTransmissionTorrent(t.id)
            val started = verified && msm.resumeTransmissionTorrent(t.id)
            fired++
            val msg = "[Auto-recheck] \"${t.name}\" error: ${t.errorString}" +
                " -> recheck ${if (verified) "queued" else "FAILED"}" +
                (if (started) ", resumed" else "") +
                " (attempt ${a.count}/$MAX_ATTEMPTS)"
            Log.i(TAG, msg)
            log(msg)
            TransmissionHistory.append(
                app, TransmissionHistory.AUTO_RECHECK, t.name,
                "Error: ${t.errorString} -> recheck ${if (verified) "queued" else "failed"}" +
                    (if (started) ", resumed" else "") +
                    " (attempt ${a.count}/$MAX_ATTEMPTS)"
            )
        }

        // Forget torrents whose error cleared (or that were removed).
        attempts.keys.retainAll(stillFailing)
        return fired
    }

    private fun log(msg: String) {
        try {
            val mgr = MediaServiceManager.getInstance()
            mgr?.getService("transmission")?.appendLog(msg)
        } catch (ignored: Throwable) {}
    }
}
