package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackStatsTest {
    @Test fun namesTheAddonAndSkipsTheAppsOwnClients() {
        val json = """[
            {"Client":"Aurel","DeviceId":"jellyarr-bridge"},
            {"Client":"Aurel Server","DeviceId":"fishbowl-library"},
            {"Client":"Jellyfin Android","DeviceId":"abc"},
            {"Client":"Jellyfin Android","DeviceId":"def"},
            {"Client":"","DeviceId":"x"}]"""
        assertEquals(listOf("addon", "Jellyfin Android"), PlaybackStats.clientsFromSessions(json))
    }

    @Test fun brokenJsonGivesNothing() {
        assertEquals(emptyList<String>(), PlaybackStats.clientsFromSessions("<html>"))
    }

    @Test fun knownPlayersOnly() {
        assertEquals("Stremio", PlaybackStats.playerName("com.stremio.one"))
        assertEquals("VLC", PlaybackStats.playerName("org.videolan.vlc"))
        assertNull(PlaybackStats.playerName("com.google.android.youtube"))
    }

    @Test fun forgetsAfterADay() {
        val now = 10L * 24 * 60 * 60 * 1000
        val o = JSONObject().put("addon", now - 1000).put("Kodi", now - 25L * 60 * 60 * 1000)
        assertEquals(listOf("addon"), PlaybackStats.prune(o, now).keys().asSequence().toList())
    }
}
