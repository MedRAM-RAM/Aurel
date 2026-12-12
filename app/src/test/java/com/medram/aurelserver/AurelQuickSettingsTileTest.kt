package com.medram.aurelserver

import com.medram.aurelserver.AurelQuickSettingsTileService.DesiredAction
import com.medram.aurelserver.AurelQuickSettingsTileService.TilePresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quick Settings tile: state mapping, tap resolution, click debounce and
 * state tracking through a server lifecycle with a crash.
 */
class AurelQuickSettingsTileTest {

    private fun presentation(state: JellyfinController.State?): TilePresentation {
        val p = AurelQuickSettingsTileService.computePresentation(state)
        assertNotNull(p)
        return p!!
    }

    private fun action(state: JellyfinController.State) = AurelQuickSettingsTileService.resolveNextAction(state)

    private fun assertTile(state: JellyfinController.State?, tileState: Int, subtitle: String) {
        val p = presentation(state)
        assertEquals("state of $state", tileState, p.state)
        assertEquals("subtitle of $state", subtitle, p.subtitle)
    }

    @Test
    fun presentationRunning() {
        val p = presentation(JellyfinController.State.RUNNING)
        assertEquals(AurelQuickSettingsTileService.STATE_ACTIVE, p.state)
        assertEquals("Jellyfin", p.label)
        assertEquals("Running", p.subtitle)
        assertTrue(p.contentDescription.contains("running"))
    }

    @Test
    fun presentationStopped() {
        val p = presentation(JellyfinController.State.STOPPED)
        assertEquals(AurelQuickSettingsTileService.STATE_INACTIVE, p.state)
        assertEquals("Jellyfin", p.label)
        assertEquals("Stopped", p.subtitle)
        assertTrue(p.contentDescription.contains("stopped"))
    }

    @Test
    fun presentationStartingAndInitializing() {
        val unavailable = AurelQuickSettingsTileService.STATE_UNAVAILABLE
        assertTile(JellyfinController.State.STARTING, unavailable, "Starting...")
        assertTile(JellyfinController.State.INITIALIZING, unavailable, "Starting...")
    }

    @Test
    fun presentationStopping() {
        assertTile(JellyfinController.State.STOPPING, AurelQuickSettingsTileService.STATE_UNAVAILABLE, "Stopping...")
        assertTrue(presentation(JellyfinController.State.STOPPING).contentDescription.contains("stopping"))
    }

    @Test
    fun presentationFailedCrashedAndCrashLoop() {
        listOf(
            JellyfinController.State.FAILED,
            JellyfinController.State.CRASHED,
            JellyfinController.State.CRASH_LOOP,
        ).forEach { assertTile(it, AurelQuickSettingsTileService.STATE_INACTIVE, "Error") }
    }

    @Test
    fun presentationUninitializedAndNull() {
        assertTile(JellyfinController.State.UNINITIALIZED, AurelQuickSettingsTileService.STATE_INACTIVE, "Stopped")
        assertTile(null, AurelQuickSettingsTileService.STATE_INACTIVE, "Stopped")
    }

    @Test
    fun tapActionPerState() {
        assertEquals(DesiredAction.START, action(JellyfinController.State.STOPPED))
        assertEquals(DesiredAction.STOP, action(JellyfinController.State.RUNNING))
        assertEquals("no duplicate while starting", DesiredAction.NONE, action(JellyfinController.State.STARTING))
        assertEquals("no duplicate while stopping", DesiredAction.NONE, action(JellyfinController.State.STOPPING))
        listOf(JellyfinController.State.FAILED, JellyfinController.State.CRASHED, JellyfinController.State.CRASH_LOOP)
            .forEach { assertEquals("$it restarts", DesiredAction.START, action(it)) }
    }

    @Test
    fun clickDebouncePreventsRapidDuplicateTaps() {
        val t0 = 100000L
        assertTrue(AurelQuickSettingsTileService.isClickAllowed(t0, 0L))
        assertFalse(AurelQuickSettingsTileService.isClickAllowed(t0 + 150L, t0))
        assertFalse("999 ms is under the 1000 ms threshold", AurelQuickSettingsTileService.isClickAllowed(t0 + 999L, t0))
        assertTrue(AurelQuickSettingsTileService.isClickAllowed(t0 + 1001L, t0))
    }

    @Test
    fun tileTracksLifecycleAndCrashRecovery() {
        var tile: TilePresentation? = null
        val listener = object : JellyfinController.Listener {
            override fun onServerChanged(state: JellyfinController.State) {
                tile = AurelQuickSettingsTileService.computePresentation(state)
            }

            override fun onBootstrapProgress(message: String?, percent: Int) = Unit
        }

        val active = AurelQuickSettingsTileService.STATE_ACTIVE
        val inactive = AurelQuickSettingsTileService.STATE_INACTIVE
        val unavailable = AurelQuickSettingsTileService.STATE_UNAVAILABLE
        listOf(
            JellyfinController.State.STOPPED to inactive,
            JellyfinController.State.STARTING to unavailable,
            JellyfinController.State.RUNNING to active,
            JellyfinController.State.CRASHED to inactive,
            JellyfinController.State.STARTING to unavailable,
            JellyfinController.State.RUNNING to active,
            JellyfinController.State.STOPPING to unavailable,
            JellyfinController.State.STOPPED to inactive,
        ).forEach { (server, expected) ->
            listener.onServerChanged(server)
            assertEquals("tile after $server", expected, tile!!.state)
        }
        listener.onServerChanged(JellyfinController.State.CRASHED)
        assertEquals("Error", tile!!.subtitle)
    }
}
