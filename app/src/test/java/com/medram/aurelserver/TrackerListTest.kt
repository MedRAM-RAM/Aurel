package com.medram.aurelserver

import com.medram.aurelserver.services.TrackerList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerListTest {
    @Test
    fun parseKeepsAnnounceUrlsOnly() {
        val text = "udp://a.example:6969/announce\n\n  http://b.example/announce  \nnot a tracker\nudp://a.example:6969/announce\nwss://skip.example"
        assertEquals(listOf("udp://a.example:6969/announce", "http://b.example/announce"), TrackerList.parse(text))
    }

    @Test
    fun mergePutsFreshFirstWithoutRepeatsAndCaps() {
        val merged = TrackerList.merge(listOf("udp://x:1/announce", TrackerList.BUILT_IN[0]))
        assertEquals("udp://x:1/announce", merged[0])
        assertEquals(1, merged.count { it == TrackerList.BUILT_IN[0] })
        val many = (1..300).map { "udp://t$it:1/announce" }
        assertEquals(100, TrackerList.merge(many).size)
    }

    @Test
    fun builtInListIsValidAndHasNoRepeats() {
        assertTrue(TrackerList.BUILT_IN.size >= 40)
        assertEquals(TrackerList.BUILT_IN.size, TrackerList.BUILT_IN.toSet().size)
        assertEquals(TrackerList.BUILT_IN, TrackerList.parse(TrackerList.BUILT_IN.joinToString("\n")))
    }
}
