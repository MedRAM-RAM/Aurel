package com.medram.aurelserver.ui.setup

import android.content.Context
import com.medram.aurelserver.UnifiedAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupStateTest {
    private lateinit var c: Context

    @Before fun setUp() {
        c = RuntimeEnvironment.getApplication()
        c.noBackupFilesDir.listFiles()?.forEach { it.delete() }
    }

    @Test fun freshInstallNeedsTheSetup() {
        assertFalse(SetupState.isDone(c))
        SetupState.markStarted(c)
        assertFalse(SetupState.isDone(c))
        assertEquals(SetupStep.PERMISSIONS, SetupState.step(c))
    }

    @Test fun finishingMarksTheOldFirstRunDoneToo() {
        SetupState.markStarted(c)
        SetupState.markDone(c)
        assertTrue(SetupState.isDone(c))
        assertTrue(UnifiedAccount.isFirstRunDone(c))
        assertFalse(c.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).getBoolean("services_choice_pending", true))
    }

    @Test fun restoreDuringTheSetupComesBackToTheWelcome() {
        SetupState.markStarted(c)
        SetupState.setStep(c, SetupStep.BACKUP)
        SetupState.onRestored(c)
        assertFalse(SetupState.isDone(c))
        assertTrue(SetupState.wasRestored(c))
        assertEquals(SetupStep.PERMISSIONS, SetupState.step(c))
    }

    @Test fun restoreOnASetUpPhoneKeepsItSetUp() {
        SetupState.markStarted(c)
        SetupState.markDone(c)
        SetupState.onRestored(c)
        assertTrue(SetupState.isDone(c))
        assertFalse(SetupState.wasRestored(c))
    }

    @Test fun stateLivesOutsideThePreferences() {
        SetupState.setStep(c, SetupStep.SYNC)
        // A restore replaces SharedPreferences files; the step must not move.
        c.getSharedPreferences("aurel_setup", Context.MODE_PRIVATE).edit().putString("step", "DONE").commit()
        assertEquals(SetupStep.SYNC, SetupState.step(c))
        assertTrue(File(c.noBackupFilesDir, "setup_state.properties").exists())
    }

    @Test fun stepAndSkipsAreRemembered() {
        SetupState.setStep(c, SetupStep.ACCOUNT)
        assertEquals(SetupStep.ACCOUNT, SetupState.step(c))
        assertFalse(SetupState.isSkipped(c, SetupStep.SERVICES))
        SetupState.setSkipped(c, SetupStep.SERVICES, true)
        assertTrue(SetupState.isSkipped(c, SetupStep.SERVICES))
        SetupState.setSkipped(c, SetupStep.SERVICES, false)
        assertFalse(SetupState.isSkipped(c, SetupStep.SERVICES))
    }

    @Test fun unknownStoredStepFallsBackToTheStart() {
        File(c.noBackupFilesDir, "setup_state.properties").writeText("step=GONE\n")
        assertEquals(SetupStep.PERMISSIONS, SetupState.step(c))
        SetupState.setStep(c, SetupStep.BACKUP)
        SetupState.reset(c)
        assertEquals(SetupStep.PERMISSIONS, SetupState.step(c))
    }
}
