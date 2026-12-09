package com.jellyarr.app.services

import android.content.Context

/** Which torrent engine Radarr / Sonarr use: Transmission (default) or aria2 (experimental). */
object DownloadEngine {
    const val TRANSMISSION = "transmission"
    const val ARIA2 = "aria2"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("jellyarr_download_engine", Context.MODE_PRIVATE)

    @JvmStatic
    fun get(ctx: Context): String = if (prefs(ctx).getString("engine", TRANSMISSION) == ARIA2) ARIA2 else TRANSMISSION

    @JvmStatic
    fun set(ctx: Context, engine: String) {
        prefs(ctx).edit().putString("engine", if (engine == ARIA2) ARIA2 else TRANSMISSION).apply()
    }

    @JvmStatic
    fun other(engine: String): String = if (engine == ARIA2) TRANSMISSION else ARIA2
}
