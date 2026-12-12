package com.medram.aurelserver.shots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ui.design.JxTheme
import org.junit.Assume
import org.robolectric.Robolectric
import org.robolectric.Shadows
import android.os.Looper
import java.io.File
import java.io.FileOutputStream

/**
 * Renders a screen to a PNG so a change can be looked at without a phone. Runs only when the JELLYARR_SHOTS
 * environment variable names an output folder (it is skipped in the normal test run).
 */
object Shots {
    val out: File? = System.getenv("JELLYARR_SHOTS")?.let { File(it).apply { mkdirs() } }

    fun activity(arabic: Boolean = true): AppCompatActivity {
        Assume.assumeTrue("set JELLYARR_SHOTS to render screens", out != null)
        val ctrl = Robolectric.buildActivity(AppCompatActivity::class.java)
        val act = ctrl.get()
        act.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        ctrl.setup()
        AppTheme.init(act)
        if (arabic) {
            act.getSharedPreferences("fishbowl_settings", 0).edit().putString("app_language", "ar").commit()
        }
        I18n.init(act)
        return act
    }

    fun compose(act: AppCompatActivity, name: String, content: @Composable () -> Unit) {
        val v = ComposeView(act).apply { setContent { JxTheme { content() } } }
        view(act, name, v)
    }

    fun view(act: AppCompatActivity, name: String, v: View, height: Int = 1800) {
        val root = FrameLayout(act)
        root.setBackgroundColor(AppTheme.bg())
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        act.setContentView(root)
        repeat(5) { Shadows.shadowOf(Looper.getMainLooper()).idle(); Robolectric.flushForegroundThreadScheduler() }
        val w = act.resources.displayMetrics.widthPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, height)
        repeat(3) { Shadows.shadowOf(Looper.getMainLooper()).idle() }
        val bmp = Bitmap.createBitmap(w, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
