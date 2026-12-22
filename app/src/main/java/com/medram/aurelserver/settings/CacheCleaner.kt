package com.medram.aurelserver.settings

import android.app.Activity
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ThemedAlert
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
        val d = ThemedAlert(act).setTitle(I18n.tr("Clear temporary files?"))
            .setMessage(I18n.tr("Converted video and saved pictures are removed. Your movies, series, accounts and settings stay."))
            .setPositiveButton(I18n.tr("Clear")) { _, _ ->
                Thread {
                    val before = size(act)
                    val ok = clear(act)
                    val freed = maxOf(0L, before - size(act))
                    act.runOnUiThread {
                        onDone.run()
                        val text = F.tf("{0} freed.", F.size(freed)) + if (ok) "" else " " + I18n.tr("Some files are in use; try again when nothing is playing.")
                        Toast.makeText(act, text, if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
        Widgets.safeShow(act, d.create())
    }

    /** What [clear] would free. */
    fun size(c: Context): Long {
        val cache = File(TermuxConstants.TERMUX_HOME_DIR, ".cache/jellyfin")
        return ALLOWED.sumOf { Widgets.dirSize(File(cache, it)) } + Widgets.dirSize(c.cacheDir)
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
