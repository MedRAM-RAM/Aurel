package com.medram.aurelserver.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupPickTest {
    private val none = emptySet<String>()

    @Test fun radarrPicksProwlarr() {
        val r = SetupTasks.pick(setOf("transmission"), "radarr", true, none)
        assertEquals(setOf("transmission", "radarr", "prowlarr"), r.selected)
        assertEquals(SetupTasks.REASON_NEEDS_PROWLARR, r.reason)
    }

    @Test fun sonarrPicksProwlarr() {
        assertEquals(setOf("sonarr", "prowlarr"), SetupTasks.pick(none, "sonarr", true, none).selected)
    }

    @Test fun prowlarrPicksBoth() {
        val r = SetupTasks.pick(none, "prowlarr", true, none)
        assertEquals(setOf("prowlarr", "radarr", "sonarr"), r.selected)
        assertEquals(SetupTasks.REASON_PROWLARR_NEEDS, r.reason)
    }

    @Test fun unpickingOneKeepsProwlarrUntilBothAreGone() {
        val one = SetupTasks.pick(setOf("prowlarr", "radarr", "sonarr"), "sonarr", false, none)
        assertEquals(setOf("prowlarr", "radarr"), one.selected)
        assertNull(one.reason)
        val both = SetupTasks.pick(one.selected, "radarr", false, none)
        assertEquals(none, both.selected)
        assertEquals(SetupTasks.REASON_DROP_PROWLARR, both.reason)
    }

    @Test fun unpickingProwlarrDropsBoth() {
        assertEquals(none, SetupTasks.pick(setOf("prowlarr", "radarr", "sonarr"), "prowlarr", false, none).selected)
    }

    @Test fun installedServicesAreNotAdded() {
        val r = SetupTasks.pick(none, "radarr", true, setOf("prowlarr"))
        assertEquals(setOf("radarr"), r.selected)
        assertNull(r.reason)
    }
}
