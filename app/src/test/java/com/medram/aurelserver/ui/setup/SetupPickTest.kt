package com.medram.aurelserver.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupPickTest {
    private val none = emptySet<String>()
    private val all = setOf("transmission", "radarr", "sonarr", "prowlarr")

    @Test fun radarrOrSonarrPicksProwlarrAndTransmission() {
        val r = SetupTasks.pick(none, "radarr", true, none)
        assertEquals(setOf("radarr", "prowlarr", "transmission"), r.selected)
        assertEquals(SetupTasks.REASON_NEEDS_PROWLARR, r.reason)
        assertEquals(setOf("sonarr", "prowlarr", "transmission"), SetupTasks.pick(none, "sonarr", true, none).selected)
    }

    @Test fun prowlarrOrTransmissionPicksAllFour() {
        for (id in listOf("prowlarr", "transmission")) {
            val r = SetupTasks.pick(none, id, true, none)
            assertEquals(all, r.selected)
            assertEquals(SetupTasks.REASON_GROUP_NEEDS, r.reason)
        }
    }

    @Test fun unpickingProwlarrOrTransmissionDropsAllFour() {
        for (id in listOf("prowlarr", "transmission")) {
            val r = SetupTasks.pick(all, id, false, none)
            assertEquals(none, r.selected)
            assertEquals(SetupTasks.REASON_DROP_STACK, r.reason)
        }
    }

    @Test fun unpickingOneArrKeepsTheRestUntilBothAreGone() {
        val one = SetupTasks.pick(all, "sonarr", false, none)
        assertEquals(setOf("transmission", "radarr", "prowlarr"), one.selected)
        assertNull(one.reason)
        val both = SetupTasks.pick(one.selected, "radarr", false, none)
        assertEquals(none, both.selected)
        assertEquals(SetupTasks.REASON_DROP_HELPERS, both.reason)
    }

    @Test fun installedServicesAreNotAdded() {
        val r = SetupTasks.pick(none, "radarr", true, setOf("prowlarr", "transmission"))
        assertEquals(setOf("radarr"), r.selected)
        assertNull(r.reason)
    }

    private val q = SetupTasks.QBITTORRENT

    @Test fun qbittorrentPicksTheStackButNotTransmission() {
        val r = SetupTasks.pick(none, q, true, none)
        assertEquals(setOf(q, "radarr", "sonarr", "prowlarr"), r.selected)
        assertEquals(SetupTasks.REASON_GROUP_NEEDS, r.reason)
    }

    @Test fun bothClientsCanBePickedAndOneDropsAlone() {
        val both = SetupTasks.pick(all, q, true, none).selected
        assertEquals(all + q, both)
        val r = SetupTasks.pick(both, "transmission", false, none)
        assertEquals(setOf(q, "radarr", "sonarr", "prowlarr"), r.selected)
        assertNull(r.reason)
    }

    @Test fun unpickingTheLastClientDropsTheStack() {
        val only = setOf(q, "radarr", "sonarr", "prowlarr")
        assertEquals(none, SetupTasks.pick(only, q, false, none).selected)
    }

    @Test fun anInstalledClientKeepsTheStackWhenTheOtherIsUnpicked() {
        val r = SetupTasks.pick(setOf(q, "radarr", "sonarr", "prowlarr"), q, false, setOf("transmission"))
        assertEquals(setOf("radarr", "sonarr", "prowlarr"), r.selected)
    }

    @Test fun arrWithQbittorrentPickedAddsNoTransmission() {
        val r = SetupTasks.pick(setOf(q), "radarr", true, none)
        assertEquals(setOf(q, "radarr", "prowlarr"), r.selected)
    }

    @Test fun losingBothArrDropsBothClients() {
        val r = SetupTasks.pick(setOf(q, "transmission", "radarr", "prowlarr"), "radarr", false, none)
        assertEquals(none, r.selected)
        assertEquals(SetupTasks.REASON_DROP_HELPERS, r.reason)
    }
}
