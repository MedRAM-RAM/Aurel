package com.medram.aurelserver.services

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.os.StatFs
import android.view.WindowManager
import com.medram.aurelserver.MediaStorageManager

/** Suggests a resolution and a size level from the display and the free space on the media volume. */
object QualityRecommendation {

    /** Read the physical display mode and the configured media volume, without substituting internal storage. */
    fun forDevice(context: Context): DownloadQuality.Choice {
        @Suppress("DEPRECATION")
        val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val pixels = if (Build.VERSION.SDK_INT >= 23) {
            Point(display.mode.physicalWidth, display.mode.physicalHeight)
        } else {
            @Suppress("DEPRECATION")
            Point().also { display.getRealSize(it) }
        }
        val root = MediaStorageManager.getInstance(context).mediaRoot
        val available = try {
            if (root.exists()) StatFs(root.absolutePath).availableBytes else null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
        return suggest(pixels.x, pixels.y, available)
    }

    /** Unknown storage is treated conservatively. Thresholds are binary GiB. */
    fun suggest(width: Int, height: Int, availableBytes: Long?): DownloadQuality.Choice {
        val gib = 1024L * 1024 * 1024
        val level = when {
            availableBytes == null || availableBytes < 20 * gib -> 0
            availableBytes < 80 * gib -> 1
            else -> 2
        }
        return DownloadQuality.Choice(DownloadQuality.resolutionName(minOf(width, height)), level)
    }
}
