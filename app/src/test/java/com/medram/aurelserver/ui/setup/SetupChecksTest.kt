package com.medram.aurelserver.ui.setup

import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.ui.home.FirstSteps
import com.medram.aurelserver.ui.setup.SetupChecks.Problem
import com.medram.aurelserver.ui.setup.SetupTasks.Stage
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What a failure of the first setup means, when it is tried again, and what is remembered of it. */
@RunWith(RobolectricTestRunner::class)
class SetupChecksTest {
    private val ctx = RuntimeEnvironment.getApplication()

    @Test fun errorsOfTheInstallersAreRecognised() {
        val cases = mapOf(
            "Unable to resolve host \"github.com\": No address associated with hostname (UnknownHostException)" to Problem.INTERNET,
            "timeout (SocketTimeoutException)" to Problem.INTERNET,
            "Could not download the Jellyfin runtime: HTTP 503. Check the internet connection and try again." to Problem.SERVER,
            "HTTP Error 429: Too Many Requests" to Problem.SERVER,
            "Insufficient internal storage: 400 MB free, but at least 1000 MB is required to unpack Jellyfin runtime." to Problem.STORAGE,
            "write failed: ENOSPC (No space left on device)" to Problem.STORAGE,
            "The download does not match its published checksum. Nothing was installed." to Problem.DAMAGED,
            "PORT 8096 UNAVAILABLE — another process is using it" to Problem.PORT,
            SetupChecks.CPU_ERROR to Problem.CPU,
            "STARTUP TIMEOUT (Process hung in STARTING for 180s)" to Problem.OTHER,
            "Service binary not found after extraction: Radarr" to Problem.OTHER,
        )
        for ((error, problem) in cases) assertEquals(error, problem, SetupChecks.classify(error))
        assertEquals("an unknown error says what to do next",
            "It did not finish. Try again. If it happens again, tell us in Settings > Check & help.", SetupChecks.explain("Not installed"))
    }

    private var pauses = 0
    private fun retry(online: () -> Boolean, waitOnline: () -> Unit = {}, attempt: () -> String?) =
        SetupChecks.retry(3, 5, online, waitOnline, { pauses++ }, attempt)

    @Test fun aFailedStepIsTriedThreeTimes() {
        var tries = 0
        assertEquals("timeout", retry({ true }) { tries++; "timeout" })
        assertEquals(3, tries)
        assertEquals(2, pauses)
        tries = 0
        assertNull(retry({ true }) { if (++tries < 3) "timeout" else null })
    }

    @Test fun timeSpentOfflineIsNotATry() {
        var tries = 0
        var online = false
        var waits = 0
        val error = retry({ online }, { if (++waits == 4) online = true }) { if (++tries < 7) "Unable to resolve host" else null }
        assertNull("four tries offline, then the third one online works", error)
        assertEquals(4, waits)
    }

    @Test fun anOfflinePhoneIsNotTriedForever() {
        var tries = 0
        assertEquals("Unable to resolve host", retry({ false }) { tries++; "Unable to resolve host" })
        assertEquals(6, tries)
    }

    @Test fun noSpaceIsNotTriedAgain() {
        var tries = 0
        retry({ true }) { tries++; "No space left on device" }
        assertEquals(1, tries)
    }

    @Test fun aRepeatIncludesWhatBuildsOnTheFailedStep() {
        assertEquals(setOf(Stage.SITES), SetupChecks.stagesToRepeat(setOf(Stage.SITES)))
        assertEquals(setOf(Stage.ACCOUNT, Stage.LINK), SetupChecks.stagesToRepeat(setOf(Stage.ACCOUNT)))
        assertEquals(Stage.values().toSet() - Stage.JELLYFIN, SetupChecks.stagesToRepeat(setOf(Stage.SERVICES)))
    }

    @Test fun failedStepsAreRememberedUntilTheyWork() {
        SetupState.setPending(ctx, setOf("SERVICES", "SITES"))
        SetupState.addPendingTry(ctx)
        SetupState.setPending(ctx, setOf("SITES"))
        assertEquals(setOf("SITES"), SetupState.pending(ctx))
        assertEquals("a repeat that failed still counts", 1, SetupState.pendingTries(ctx))
        SetupState.setPending(ctx, emptySet())
        assertTrue(SetupState.pending(ctx).isEmpty())
        assertEquals(0, SetupState.pendingTries(ctx))
    }

    /** 5.1.68 to 5.1.73: a flag set by Radarr's turn kept Sonarr on its own default quality. */
    @Test fun eachServiceIsJudgedByItsOwnProfiles() {
        val fresh = JSONArray("""[{"name":"Any"},{"name":"HD-1080p"},{"name":"HD - 720p/1080p"}]""")
        val chosen = JSONArray("""[{"name":"Any"},{"name":"Aurel Server Download quality"}]""")
        assertTrue(DownloadQuality.isUntouched(fresh, JSONArray()))
        assertFalse(DownloadQuality.isUntouched(chosen, JSONArray()))
        assertFalse(DownloadQuality.isUntouched(fresh, JSONArray("[{}]")))
    }

    @Test fun autostartIsAskedOnlyWhereItMatters() {
        assertTrue(AppPermissionManager.needsAutostart("Xiaomi", "POCO"))
        assertTrue(AppPermissionManager.needsAutostart("samsung", "samsung"))
        assertFalse(AppPermissionManager.needsAutostart("Google", "google"))
    }

    @Test fun theFirstStepsNameTheAddressAndTheLogin() {
        val steps = FirstSteps.otherDevicesSteps("http://192.168.1.20:8096", "aurel")
        assertTrue("http://192.168.1.20:8096" in steps)
        assertTrue("aurel" in steps)
        assertFalse("http" in FirstSteps.otherDevicesSteps(null, "aurel"))
        assertFalse(FirstSteps.isWanted(ctx))
        FirstSteps.setWanted(ctx, true)
        assertTrue(FirstSteps.isWanted(ctx))
    }
}
