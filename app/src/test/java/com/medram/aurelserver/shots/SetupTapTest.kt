package com.medram.aurelserver.shots

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.ui.setup.SetupOverlay
import com.medram.aurelserver.ui.setup.SetupStep
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Taps the setup screen like a finger would and checks that a button reacts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class SetupTapTest {
    var ticker: (() -> Unit)? = null

    private fun tap(root: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        root.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        ticker?.invoke() // the 500 ms server poll repaints the screen while the finger is down
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        root.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun buttonsReactToTaps() {
        val a: AppCompatActivity = Shots.activity(true)
        val o = SetupOverlay(a, object : SetupOverlay.Host {
            override fun controller(): JellyfinController? = null
            override fun statusBarInsetTop() = 0
            override fun statusBarInsetBottom() = 0
            override fun setChromeForSetup(active: Boolean) {}
            override fun renderActiveTab() {}
            override fun triggerServerAction(action: String) {}
            override fun showReinstallConfirmation() {}
            override fun restoreBackup(file: File) {}
            override fun pickBackupFile() {}
            override fun openSettings(section: String) {}
            override fun onSetupFinished() {}
        })
        o.permissions = { AppPermissionManager.PermissionStatus(false, true, false, false) }
        o.staticSpinners = true
        val v = o.build()
        o.preview(SetupStep.PERMISSIONS)
        Shots.view(a, "tap_before", v, 4000)
        val root = v.parent as ViewGroup
        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.width, 4000)
        ticker = { o.render() }
        var reacted = false
        var y = 100f
        while (y < 3950f && !reacted) {
            tap(root, 125f, y) // the ALLOW buttons sit at the start edge (left in Arabic)
            reacted = Shadows.shadowOf(a).peekNextStartedActivity() != null ||
                org.robolectric.shadows.ShadowDialog.getLatestDialog() != null
            y += 30f
        }
        assertTrue("no tap reached a button", reacted)
    }

    /** With the login saved and every permission allowed, START hands the setup to the automatic part. */
    @Test fun startHandsOverToTheAutomaticSetup() {
        val a: AppCompatActivity = Shots.activity(true)
        val ctx = a.applicationContext
        com.medram.aurelserver.UnifiedAccount.save(ctx, "aurel", "secret123")
        val o = SetupOverlay(a, object : SetupOverlay.Host {
            override fun controller(): JellyfinController? = null
            override fun statusBarInsetTop() = 0
            override fun statusBarInsetBottom() = 0
            override fun setChromeForSetup(active: Boolean) {}
            override fun renderActiveTab() {}
            override fun triggerServerAction(action: String) {}
            override fun showReinstallConfirmation() {}
            override fun restoreBackup(file: File) {}
            override fun pickBackupFile() {}
            override fun openSettings(section: String) {}
            override fun onSetupFinished() {}
        })
        o.permissions = { AppPermissionManager.PermissionStatus(true, true, true, true) }
        o.staticSpinners = true
        var started = false
        o.starter = { started = true }
        val v = o.build()
        o.preview(SetupStep.PERMISSIONS)
        Shots.view(a, "tap2_before", v, 4000)
        val root = v.parent as ViewGroup
        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.width, 4000)
        var y = 100f
        while (y < 3950f && !started) {
            tap(root, 540f, y)
            y += 30f
        }
        org.junit.Assert.assertTrue("START did not start the setup", started)
        org.junit.Assert.assertEquals(SetupStep.AUTO, com.medram.aurelserver.ui.setup.SetupState.step(ctx))
        org.junit.Assert.assertFalse(o.isShowing)
    }
}
