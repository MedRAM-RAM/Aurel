package com.medram.aurelserver

import android.util.Log
import com.medram.aurelserver.services.AddonManager
import com.medram.aurelserver.services.AddonUpdater
import com.termux.app.TermuxApplication

/**
 * Native Android Application class for Aurel Server Media Server.
 *
 * Coordinates standalone application lifecycle, background runtime preparation,
 * external media storage initialization (/storage/emulated/0/AurelServerMedia),
 * and non-root execution environment safety.
 */
class AurelApplication : TermuxApplication(), coil.ImageLoaderFactory {

    /** One tuned image loader for Compose screens: RGB_565, big memory + disk cache, no fade. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(0.25).build() }
        .diskCache { coil.disk.DiskCache.Builder().directory(java.io.File(cacheDir, "coil")).maxSizeBytes(150L * 1024 * 1024).build() }
        .bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()


    override fun onCreate() {
        sInstance = this
        super.onCreate()

        val context = applicationContext
        Log.i(TAG, "Initializing Aurel Server standalone media server application")

        // First of all, before any preference or service reads a path: the old JellyarrMedia folder becomes AurelServerMedia.
        MediaRootMigration.runIfNeeded(context)

        // Notifications and toasts made without an activity (widgets, services) speak the chosen language too.
        try { I18n.init(context) } catch (ignored: Throwable) {}
        try { UpdateNotifier.schedule(context) } catch (ignored: Throwable) {}
        try { AppStats.start(context) } catch (ignored: Throwable) {}
        // Addons (Jellyfin plugin, ...) from the aurel-addons releases, at most every 12 hours.
        try { AddonUpdater.checkInBackground(context, false, null) } catch (ignored: Throwable) {}
        // After a restore every service is checked again with the restored account (statuses in the backup are stale).
        try { UnifiedAccount.afterRestoreIfNeeded(context) } catch (ignored: Throwable) {}
        try {
            // Folders only: the library scan and migrations run on AurelActivity's "AurelStorageInit" thread,
            // never here on the main thread (a large library froze every process start).
            MediaStorageManager.getInstance(context).ensureFolders()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize unified AurelServerMedia storage directories", e)
        }
        // Code addons (the Stremio & Nuvio addon): loaded and started in the background.
        Thread({
            try { AddonManager.get(context).startAll() } catch (ignored: Throwable) {}
        }, "addons-start").start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.medram.aurelserver.ui.PosterCache.trim(level)
    }

    companion object {
        private const val TAG = "AurelApplication"

        private var sInstance: AurelApplication? = null

        @JvmStatic
        fun getInstance(): AurelApplication? = sInstance
    }
}
