package com.jellyarr.app.services

import android.content.Context
import org.json.JSONObject

/** Which torrent engine Radarr / Sonarr use: Transmission (default) or aria2 (experimental), and the limits both share. */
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

    @JvmStatic
    fun displayName(engine: String): String = if (engine == ARIA2) "aria2" else "Transmission"

    @JvmStatic
    fun port(engine: String): Int = if (engine == ARIA2) Aria2Rpc.PORT else 9091

    /**
     * Settings both engines have, carried over when switching: speed limits in KB/s (0 = no limit), how many
     * downloads run at once and peers per download.
     */
    data class Limits(val downKBps: Int = 0, val upKBps: Int = 0, val maxActive: Int = 5, val peers: Int = 120) {

        /** Transmission `session-set` arguments. */
        fun toTransmission(): JSONObject = JSONObject()
            .put("speed-limit-down-enabled", downKBps > 0).put("speed-limit-down", downKBps.coerceAtLeast(1))
            .put("speed-limit-up-enabled", upKBps > 0).put("speed-limit-up", upKBps.coerceAtLeast(1))
            .put("download-queue-enabled", true).put("download-queue-size", maxActive.coerceIn(1, 50))
            .put("peer-limit-per-torrent", peers.coerceIn(10, 1000))

        /** aria2 global options (all values are strings). */
        fun toAria2(): JSONObject = JSONObject()
            .put("max-overall-download-limit", if (downKBps > 0) "${downKBps}K" else "0")
            .put("max-overall-upload-limit", if (upKBps > 0) "${upKBps}K" else "0")
            .put("max-concurrent-downloads", maxActive.coerceIn(1, 50).toString())
            .put("bt-max-peers", peers.coerceIn(10, 1000).toString())

        companion object {
            /** From Transmission's `session-get` answer. */
            @JvmStatic
            fun fromTransmission(s: JSONObject, fallback: Limits = Limits()) = Limits(
                downKBps = if (s.optBoolean("speed-limit-down-enabled")) s.optInt("speed-limit-down") else 0,
                upKBps = if (s.optBoolean("speed-limit-up-enabled")) s.optInt("speed-limit-up") else 0,
                maxActive = if (s.optBoolean("download-queue-enabled", true)) s.optInt("download-queue-size", fallback.maxActive) else 50,
                peers = s.optInt("peer-limit-per-torrent", fallback.peers),
            )

            /** From aria2's `getGlobalOption` answer (bytes per second, or "0"). */
            @JvmStatic
            fun fromAria2(o: JSONObject, fallback: Limits = Limits()) = Limits(
                downKBps = ((o.optString("max-overall-download-limit", "0").toLongOrNull() ?: 0L) / 1024).toInt(),
                upKBps = ((o.optString("max-overall-upload-limit", "0").toLongOrNull() ?: 0L) / 1024).toInt(),
                maxActive = o.optString("max-concurrent-downloads").toIntOrNull() ?: fallback.maxActive,
                peers = o.optString("bt-max-peers").toIntOrNull()?.takeIf { it > 0 } ?: fallback.peers,
            )
        }
    }

    @JvmStatic
    fun limits(ctx: Context): Limits {
        val p = prefs(ctx)
        return Limits(p.getInt("down", 0), p.getInt("up", 0), p.getInt("active", 5), p.getInt("peers", 120))
    }

    @JvmStatic
    fun saveLimits(ctx: Context, l: Limits) {
        prefs(ctx).edit().putInt("down", l.downKBps).putInt("up", l.upKBps).putInt("active", l.maxActive).putInt("peers", l.peers).apply()
    }
}
