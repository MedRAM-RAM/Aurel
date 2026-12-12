package com.medram.aurelserver.settings

import android.app.Activity
import android.content.Context
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.Widgets
import com.termux.shared.termux.TermuxConstants
import java.io.File

/** "Clear cache": only Jellyfin's disposable cache folders and the app cache; never data, users or configs. */
object CacheCleaner {
    private const val TAG = "CacheCleaner"

    /** The only folders under ~/.cache/jellyfin that may be emptied. */
    private val ALLOWED = arrayOf(
        "transcodes", "audiodb-album", "audiodb-artist", "extracted-audio-images",
        "fanart-movies", "images", "imagesbyname", "omdb",
    )

    /** Asks first, then clears in the background and runs [onDone] on the UI thread. */
    @JvmStatic
    fun confirm(act: Activity, onDone: Runnable) {
        val tv = TextView(act).apply {
            text = "This removes temporary cache and FFmpeg transcode files only.\n\nYour Jellyfin server, libraries, accounts, media, and configurations will not be deleted."
            textSize = 11.5f
            setTextColor(AppTheme.textSecondary())
            setLineSpacing(UiKit.dp(act, 2f).toFloat(), 1.15f)
        }
        Widgets.dialog(act, "Clear Temporary Cache?", "Safely reclaim storage space", tv, "CLEAR CACHE", AppTheme.danger(), {
            Thread {
                val ok = clear(act)
                act.runOnUiThread {
                    onDone.run()
                    Toast.makeText(act, I18n.tr(if (ok) "Cache cleared successfully." else "Cache partially cleared. Some temporary files could not be removed."),
                        if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                }
            }.start()
        }, "CANCEL", null)
    }

    /** Clears the allowed folders; false when something could not be removed. */
    @JvmStatic
    fun clear(c: Context): Boolean {
        var ok = true
        try {
            val cache = File(TermuxConstants.TERMUX_HOME_DIR, ".cache/jellyfin")
            val root = cache.canonicalPath
            if (cache.isDirectory) {
                for (sub in ALLOWED) {
                    val target = File(cache, sub)
                    if (!target.exists()) continue
                    val path = target.canonicalPath
                    // stay inside the cache folder (a link must not lead elsewhere)
                    if (path.startsWith(root) && path != root && !delete(target)) ok = false
                }
            }
            c.cacheDir?.listFiles()?.forEach { if (!delete(it)) ok = false }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing safe cache clear: " + e.message, e)
            ok = false
        }
        return ok
    }

    private fun delete(f: File): Boolean {
        if (!f.exists()) return true
        var ok = true
        if (f.isDirectory) f.listFiles()?.forEach { if (!delete(it)) ok = false }
        return f.delete() && ok
    }
}
