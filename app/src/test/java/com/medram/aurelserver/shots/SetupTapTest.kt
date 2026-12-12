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
        Shots.view(a, "tap_before", v, 1900)
        val root = v.parent as ViewGroup
        ticker = { o.render() }
        var reacted = false
        var y = 100f
        while (y < 1800f && !reacted) {
            tap(root, 540f, y)
            reacted = Shadows.shadowOf(a).peekNextStartedActivity() != null ||
                org.robolectric.shadows.ShadowDialog.getLatestDialog() != null
            y += 30f
        }
        assertTrue("no tap reached a button", reacted)
    }

    /** After the user allows everything and comes back, the screen must show Continue and move on when tapped. */
    @Test fun screenFollowsChangedPermissions() {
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
        o.permissions = { AppPermissionManager.PermissionStatus(false, false, false, false) }
        o.staticSpinners = true
        val v = o.build()
        o.preview(SetupStep.PERMISSIONS)
        Shots.view(a, "tap2_before", v, 1900)
        o.permissions = { AppPermissionManager.PermissionStatus(true, true, true, true) }
        o.refreshPermissions()
        repeat(5) { Shadows.shadowOf(Looper.getMainLooper()).idle() }
        val root = v.parent as ViewGroup
        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1900, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.width, 1900)
        val ctx = a.applicationContext
        var y = 100f
        while (y < 1800f && com.medram.aurelserver.ui.setup.SetupState.step(ctx) != SetupStep.RUNTIME) {
            tap(v.parent as ViewGroup, 540f, y)
            y += 30f
        }
        org.junit.Assert.assertEquals(SetupStep.RUNTIME, com.medram.aurelserver.ui.setup.SetupState.step(ctx))
    }
}
