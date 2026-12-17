package com.medram.aurelserver.install

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
class InstallTrackerTest {
    @After fun reset() = InstallTracker.end()

    @Test fun idleByDefault() {
        assertFalse(InstallTracker.active)
        assertNull(InstallTracker.current)
    }

    @Test fun followsTheTaskAndEndsWithIt() {
        InstallTracker.begin("INSTALLING RADARR", null)
        assertTrue(InstallTracker.active)
        InstallTracker.update(message = "Downloading", percent = 42)
        val s = InstallTracker.current!!
        assertEquals("INSTALLING RADARR", s.title)
        assertEquals(42, s.percent)
        InstallTracker.end()
        assertFalse(InstallTracker.active)
    }

    @Test fun cancelRunsTheTaskCancel() {
        var cancelled = false
        InstallTracker.begin("x", Runnable { cancelled = true })
        InstallTracker.cancel()
        assertTrue(cancelled)
    }

    @Test fun listenersHearChangesOnTheMainThread() {
        var n = 0
        val l = Runnable { n++ }
        InstallTracker.addListener(l)
        InstallTracker.begin("x", null)
        InstallTracker.update(percent = 5)
        InstallTracker.update(percent = 5) // same values: no redraw
        InstallTracker.end()
        shadowOf(Looper.getMainLooper()).idle()
        InstallTracker.removeListener(l)
        assertEquals(3, n)
    }
}
