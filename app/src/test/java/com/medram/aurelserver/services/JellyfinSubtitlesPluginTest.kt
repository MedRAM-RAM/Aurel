package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinSubtitlesPluginTest {
    @Test
    fun versionsCompareNumerically() {
        assertEquals(0, JellyfinSubtitlesPlugin.compare("1.0.0.0", "1.0.0.0"))
        assertEquals(0, JellyfinSubtitlesPlugin.compare("1.0", "1.0.0.0"))
        assertTrue(JellyfinSubtitlesPlugin.compare("1.10.0.0", "1.9.0.0") > 0)
        assertTrue(JellyfinSubtitlesPlugin.compare("1.0.0.0", "1.0.0.1") < 0)
    }
}
