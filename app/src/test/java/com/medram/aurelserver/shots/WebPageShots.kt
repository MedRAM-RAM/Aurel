package com.medram.aurelserver.shots

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import com.medram.aurelserver.JellyfinWebActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * The in-app page of a service: what it says when the service or the library does not run. A class of its own, because
 * opening a real activity sets AppCompat's night mode, and that rebuilds activities other shots left open.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi", instrumentedPackages = ["com.medram.aurelserver.none"])
class WebPageShots {
    @Test fun libraryIsOff() = page("web_library_off", 500)

    @Test fun serviceFailed() = page("web_service_failed", 3000) {
        putExtra(JellyfinWebActivity.EXTRA_URL, "http://127.0.0.1:7878")
        putExtra(JellyfinWebActivity.EXTRA_SERVICE_ID, "radarr")
    }

    private fun page(name: String, waitMs: Long, extras: Intent.() -> Unit = {}) {
        val first = Shots.activity()
        val ctrl = Robolectric.buildActivity(JellyfinWebActivity::class.java, Intent(first, JellyfinWebActivity::class.java).apply(extras)).setup()
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        repeat(10) { Thread.sleep(waitMs / 10); looper.idleFor(Duration.ofMillis(600)) }
        val v = ctrl.get().window.decorView
        val m = first.resources.displayMetrics
        v.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, m.widthPixels, m.heightPixels)
        looper.idle()
        val bmp = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(Shots.out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(Shots.out, "$name.txt").writeText(ScreenText.of(v).joinToString("\n"))
        ctrl.pause().stop().destroy()
    }
}
