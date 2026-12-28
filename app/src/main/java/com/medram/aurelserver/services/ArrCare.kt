package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What the app looks after in Radarr and Sonarr while they run, every five minutes: 720p stays the last choice, and
 * finished downloads whose title they are not sure of are imported. On a thread of its own: reading the files of a whole
 * season can take a minute, and the other automations must not wait for it.
 */
internal object ArrCare {
    fun start(ctx: Context, running: (String) -> Boolean) {
        val pool = Executors.newSingleThreadScheduledExecutor { Thread(it, "Aurel Server-ArrCare").apply { isDaemon = true } }
        val tasks = listOf<(Context, String) -> Unit>(StrictQuality::pass, DownloadQuality::keep720Last, BlockedImports.Companion::pass)
        for (service in listOf(ArrManualImport.RADARR, ArrManualImport.SONARR)) for (task in tasks) pool.scheduleWithFixedDelay({
            try {
                if (running(service)) task(ctx, service)
            } catch (t: Throwable) {
                Log.w("ArrCare", "$service: ${t.message}")
            }
        }, 2, 5, TimeUnit.MINUTES)
    }
}
