package com.medram.aurelserver.services

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.os.StatFs
import android.view.WindowManager
import com.medram.aurelserver.MediaStorageManager

/** Suggests a download profile from display resolution and free space on the media volume. */
object QualityRecommendation {
    enum class Size { SMALL, MEDIUM, LARGE }

    data class Choice(val resolution: Int, val size: Size)

    /** Read the physical display mode and the configured media volume, without substituting internal storage. */
    fun forDevice(context: Context): Choice {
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

    /** The first setup always starts with the smallest download size. */
    fun firstUse(width: Int, height: Int): Choice = Choice(resolution(width, height), Size.SMALL)

    /** Unknown storage is treated conservatively. Thresholds are binary GiB. */
    fun suggest(width: Int, height: Int, availableBytes: Long?): Choice {
        val gib = 1024L * 1024 * 1024
        val size = when {
            availableBytes == null || availableBytes < 20 * gib -> Size.SMALL
            availableBytes < 80 * gib -> Size.MEDIUM
            else -> Size.LARGE
        }
        return Choice(resolution(width, height), size)
    }

    private fun resolution(width: Int, height: Int): Int {
        val shortSide = minOf(width, height)
        return when {
            shortSide >= 1080 -> 1080
            shortSide >= 720 -> 720
            else -> 480
        }
    }
}
