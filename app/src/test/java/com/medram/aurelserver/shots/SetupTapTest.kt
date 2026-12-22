package com.medram.aurelserver.shots

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.permissions.AppPermissionManager.PermissionStatus
import com.medram.aurelserver.ui.setup.SetupOverlay
import com.medram.aurelserver.ui.setup.SetupState
import com.medram.aurelserver.ui.setup.SetupStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

/** Goes through the first setup by pressing its buttons, as a new user does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SetupTapTest {
    private lateinit var act: AppCompatActivity
    private lateinit var o: SetupOverlay
    private lateinit var root: View
    private var allowed = PermissionStatus(false, false, false, false)
    private var started = false

    @Before fun open() {
        val ctrl = Robolectric.buildActivity(AppCompatActivity::class.java)
        act = ctrl.get()
        act.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        ctrl.setup()
        android.provider.Settings.Global.putFloat(act.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("sdcard")
        act.getSharedPreferences("fishbowl_settings", 0).edit().putString("app_language", "en").commit()
        I18n.init(act)
        AppTheme.init(act)
        act.applicationContext.noBackupFilesDir.listFiles()?.forEach { it.delete() }
        build()
    }

    private fun build() {
        o = SetupOverlay(act, object : SetupOverlay.Host {
            override fun controller(): JellyfinController? = null
            override fun statusBarInsetTop() = 0
            override fun statusBarInsetBottom() = 0
            override fun setChromeForSetup(active: Boolean) {}
            override fun renderActiveTab() {}
            override fun triggerServerAction(action: String) {}
            override fun showReinstallConfirmation() {}
            override fun restoreBackup(file: File) {}
            override fun pickBackupFile() {}
            override fun onSetupFinished() {}
            override fun openFirstSteps() {}
        })
        o.permissions = { allowed }
        o.staticSpinners = true
        o.cpuSupported = { true }
        o.freeBytes = { 64L shl 30 }
        o.online = { true }
        o.starter = { started = true }
        root = FrameLayout(act).apply { addView(o.build()) }
        act.setContentView(root)
        idle()
    }

    /**
     * Long enough for the next frame, in which a change is drawn. Also after each test: Compose keeps one frame clock
     * for the whole process, and a frame that never came would hold up the next test.
     */
    @After fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
    private fun press(text: String) = ScreenText.press(root, text).also { idle() }
    private fun says(text: String) = ScreenText.has(root, text)
    private fun opened() = Shadows.shadowOf(act).nextStartedActivity

    @Test fun threeStepsLeadToTheAutomaticSetup() {
        assertTrue(says("Turn your phone into a movie server"))
        press("Next")
        assertTrue(says("Step 2 of 3"))

        press("Next")
        assertTrue("an empty name is refused under its field", says("The name needs at least 3 letters"))
        o.login.user = "aurel"
        o.login.pass = "123"
        press("Next")
        assertTrue(says("The password needs at least 6 letters or digits"))
        o.login.pass = "secret123"
        press("Next")
        assertTrue(says("Step 3 of 3"))
        assertEquals("aurel", UnifiedAccount.getUsername(act))

        allowed = PermissionStatus(true, true, true, true)
        press("Start setup")
        assertTrue(started)
        assertEquals(SetupStep.AUTO, SetupState.step(act))
        assertFalse(o.isShowing)
    }

    @Test fun backGoesOneStepBackAndKeepsWhatWasTyped() {
        press("Next")
        o.login.user = "aurel"
        o.login.pass = "secret123"
        press("Next")
        assertTrue(o.closeIfAllowed())
        idle()
        assertTrue(says("Step 2 of 3"))
        assertTrue(says("aurel"))
        press("Back")
        assertTrue(says("Turn your phone into a movie server"))
    }

    @Test fun startAsksForWhatIsMissingAndRespectsANo() {
        press("Next")
        o.login.user = "aurel"
        o.login.pass = "secret123"
        press("Next")
        while (opened() != null) Unit

        press("Start setup")
        assertNotNull("the files are asked for first", opened())
        o.refreshPermissions()          // back without them
        idle()
        assertFalse(started)
        assertTrue(says("Files have to be allowed"))

        press("Start setup")
        assertNotNull(opened())
        allowed = PermissionStatus(true, false, false, false)
        o.refreshPermissions()
        assertNotNull("then the background", opened())
        o.refreshPermissions()          // refused, and the notifications too
        o.refreshPermissions()
        assertTrue("a no to the rest does not stop the setup", started)
    }

    @Test fun aRestoredLoginIsNotAskedForAgain() {
        UnifiedAccount.save(act, "aurel", "secret123")
        SetupState.onRestored(act)
        build()
        assertTrue(says("Your backup is restored"))
        press("Next")
        assertTrue(says("Step 2 of 2"))
        assertTrue(says("Work in the background"))
    }

    @Test fun aLoginThatIsMissingCannotBeSkipped() {
        SetupState.setStep(act, SetupStep.PERMISSIONS)   // a setup stopped by an update of the app
        build()
        assertTrue(says("Turn your phone into a movie server"))
        assertNull(opened())
    }
}
