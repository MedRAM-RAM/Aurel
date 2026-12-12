package com.medram.aurelserver

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewGroup
import android.widget.ImageView

/**
 * Applies a theme change by rebuilding the activity, so every view, canvas and off-screen screen takes the new
 * colours. The old screen is captured first and faded out over the new one, so the switch reads as a cross-fade
 * rather than a jump.
 */
object ThemeSwitch {
    private var snapshot: Bitmap? = null

    @JvmStatic
    fun restart(act: Activity) {
        AppTheme.applyNightMode()
        val decor = act.window?.decorView
        if (Build.VERSION.SDK_INT < 26 || decor == null || decor.width <= 0 || decor.height <= 0) {
            act.recreate()
            return
        }
        val bmp = try {
            Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            null
        }
        if (bmp == null) {
            act.recreate()
            return
        }
        try {
            PixelCopy.request(act.window, bmp, { result ->
                snapshot = if (result == PixelCopy.SUCCESS) bmp else null
                if (!act.isFinishing) act.recreate()
            }, Handler(Looper.getMainLooper()))
        } catch (_: Throwable) {
            act.recreate()
        }
    }

    /** Call after setContentView: fades the captured old screen away over the rebuilt one. */
    @JvmStatic
    fun reveal(act: Activity) {
        val bmp = snapshot ?: return
        snapshot = null
        val decor = act.window?.decorView as? ViewGroup ?: return
        val iv = ImageView(act)
        iv.setImageBitmap(bmp)
        iv.scaleType = ImageView.ScaleType.FIT_XY
        iv.isClickable = true
        iv.elevation = 1000f
        decor.addView(iv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        iv.animate().alpha(0f).setStartDelay(80).setDuration(340).withEndAction {
            decor.removeView(iv)
        }.start()
    }
}
