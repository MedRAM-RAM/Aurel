package com.medram.aurelserver.discover

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DiscoverQualityTest {
    private val profiles = JSONArray("""[{"id":1,"name":"HD"},{"id":2,"name":"4K"}]""")
    @Test fun countsTheProfilesActuallyAssignedToTitles() {
        val titles = JSONArray("""[{"qualityProfileId":2},{"qualityProfileId":2},{"qualityProfileId":1}]""")
        assertEquals(listOf(1, 2), DiscoverQuality.profiles(profiles, titles).map { it.titleCount })
    }
    @Test fun resolvesSeparateSelectionsAndRejectsDeletedProfiles() {
        assertEquals(1, DiscoverQuality.resolve(profiles, 0))
        assertEquals(2, DiscoverQuality.resolve(profiles, 2))
        try {
            DiscoverQuality.resolve(profiles, 3)
            fail("A removed profile must not silently fall back")
        } catch (_: IllegalArgumentException) { }
    }
}
