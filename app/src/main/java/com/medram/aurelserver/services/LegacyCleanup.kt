package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import java.io.File

/** One-time removal of features that no longer exist (each runs once; the result is remembered in "jellyarr_migrations"). */
internal class LegacyCleanup(private val ctx: Context, private val mgr: MediaServiceManager) {

    private val done = ctx.getSharedPreferences("jellyarr_migrations", Context.MODE_PRIVATE)

    /** The public tunnel is gone (the addon is for the home network only): delete old cloudflared installs. */
    fun removeTunnel() {
        try {
            if (done.getBoolean("tunnel_removed", false)) return
            mgr.recordServiceActive("cloudflared", false)
            val bin = File(TermuxConstants.TERMUX_PREFIX_DIR, "bin/cloudflared")
            val cfg = File(TermuxConstants.TERMUX_HOME_DIR, ".config/cloudflared")
            if (bin.exists() || cfg.exists()) mgr.killProcessByPattern("cloudflared")
            if (bin.exists() && !bin.delete()) Log.w(TAG, "could not delete $bin")
            cfg.deleteRecursively()
            ctx.getSharedPreferences("cloudflare_tunnel", Context.MODE_PRIVATE).edit().clear().apply()
            ctx.getSharedPreferences("stremio_bridge", Context.MODE_PRIVATE).edit()
                .remove("public_url").remove("stream_links").apply()
            done.edit().putBoolean("tunnel_removed", true).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "tunnel cleanup: " + t.message)
        }
    }

    /**
     * Torrents are no longer watched directly (the Stremio addon plays the Jellyfin library and gives subtitles),
     * so TorrServer is gone. On phones that had it: stop it, delete its binary, config and cache, forget its settings.
     */
    fun removeTorrServer() {
        try {
            if (done.getBoolean("torrserver_removed", false)) return
            mgr.recordServiceActive("torrserver", false)
            val bin = File(TermuxConstants.TERMUX_PREFIX_DIR, "bin/torrserver")
            val cfg = File(TermuxConstants.TERMUX_HOME_DIR, ".config/torrserver")
            if (bin.exists() || cfg.exists()) mgr.killProcessByPattern("torrserver")
            if (bin.exists() && !bin.delete()) Log.w(TAG, "could not delete $bin")
            cfg.deleteRecursively()
            ctx.getSharedPreferences("stremio_bridge", Context.MODE_PRIVATE).edit()
                .remove("torrents").remove("max_torrents").remove("catalogs").remove("cat_addons").apply()
            done.edit().putBoolean("torrserver_removed", true).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "torrserver cleanup: " + t.message)
        }
    }

    /**
     * aria2 (an experimental alternative to Transmission) is gone. On phones that had it: stop it, delete its binary,
     * config and session, forget the engine choice, drop its client from Radarr / Sonarr and make sure Transmission
     * is the download client and is running.
     */
    fun removeAria2() {
        try {
            if (done.getBoolean("aria2_removed", false)) return
            val bin = File(TermuxConstants.TERMUX_PREFIX_DIR, "bin/aria2c")
            val cfg = File(TermuxConstants.TERMUX_HOME_DIR, ".config/aria2")
            val engine = ctx.getSharedPreferences("jellyarr_download_engine", Context.MODE_PRIVATE)
            val usedAria2 = engine.getString("engine", "transmission") == "aria2" || bin.exists() || cfg.exists()
            mgr.recordServiceActive("aria2", false)
            if (bin.exists() || cfg.exists()) mgr.killProcessByPattern("aria2c")
            if (bin.exists() && !bin.delete()) Log.w(TAG, "could not delete $bin")
            cfg.deleteRecursively()
            engine.edit().clear().apply()
            if (usedAria2) {
                mgr.recordServiceActive("transmission", true)
                mgr.startService("transmission")
            }
            done.edit().putBoolean("aria2_removed", true).apply()
            // Radarr / Sonarr: the stale Aria2 client is deleted and Transmission linked on the next sync.
            if (usedAria2) mgr.autoWireStack(null, null)
        } catch (t: Throwable) {
            Log.w(TAG, "aria2 cleanup: " + t.message)
        }
    }

    private companion object {
        const val TAG = "LegacyCleanup"
    }
}
