package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StackLifecycleTest {
    @Test fun companionOnlyDoesNotWakeJellyfinEvenWithLegacyFlag() {
        assertEquals(setOf("sonarr"), recoveryTargets(setOf("sonarr"), true, setOf("sonarr", "radarr")))
    }

    @Test fun disabledRemovedAndUnknownServicesStayOff() {
        assertEquals(emptySet<String>(), recoveryTargets(setOf("radarr"), true, emptySet()))
        assertEquals(setOf("jellyfin"), recoveryTargets(setOf("jellyfin", "removed"), false, setOf("sonarr")))
    }

    @Test fun legacyFlagIsOnlyUsedWithoutASelection() {
        assertEquals(setOf("jellyfin"), recoveryTargets(emptySet(), true, emptySet()))
        assertEquals(emptySet<String>(), recoveryTargets(emptySet(), false, setOf("sonarr")))
    }

    @Test fun restartWaitsForBothAndRunsOnce() {
        val gate = StackRestart()
        val token = gate.begin()
        assertFalse(gate.takeIfReady(true))
        gate.coreStopped(token)
        assertFalse(gate.takeIfReady(false))
        assertTrue(gate.takeIfReady(true))
        assertFalse(gate.takeIfReady(true))
    }

    @Test fun stopOrTimeoutDiscardsLateCompletion() {
        val gate = StackRestart()
        val token = gate.begin()
        gate.cancel()
        gate.coreStopped(token)
        assertFalse(gate.pending)
        assertFalse(gate.takeIfReady(true))
    }

    @Test fun repeatedRestartIgnoresAnEarlierCompletion() {
        val gate = StackRestart()
        val older = gate.begin()
        val latest = gate.begin()
        gate.coreStopped(older)
        assertFalse(gate.takeIfReady(true))
        gate.coreStopped(latest)
        assertTrue(gate.takeIfReady(true))
    }
}
