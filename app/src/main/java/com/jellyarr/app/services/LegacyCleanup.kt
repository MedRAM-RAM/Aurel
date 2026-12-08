package com.jellyarr.app.services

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

    private companion object {
        const val TAG = "LegacyCleanup"
    }
}
