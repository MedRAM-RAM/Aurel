package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnnouncementsTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_797_000_000_000L // 2026-12-12
    private val json = """{"messages":[
        {"id":"old","ar":{"body":"قديم"},"until":"2020-01-01"},
        {"id":"new","min":111200,"ar":{"title":"عنوان","body":"نص"},"en":{"body":"text"},"url":"https://jellyarr.medram.win"},
        {"id":"v","max":100,"en":{"body":"only old apps"}}]}"""

    @Test fun skipsExpiredAndPicksByLanguage() {
        assertEquals("new", Announcements.pick(json, 111200, true, emptySet(), now)?.id)
        assertEquals("text", Announcements.pick(json, 111200, false, emptySet(), now)?.body)
    }

    @Test fun showsEachIdOnce() {
        assertNull(Announcements.pick(json, 111200, true, setOf("new"), now))
    }

    @Test fun respectsVersionRange() {
        assertNull(Announcements.pick(json, 111100, true, emptySet(), now))
        assertEquals("v", Announcements.pick(json, 90, false, emptySet(), now)?.id)
    }

    @Test fun ignoresNonHttpsLinksAndBrokenJson() {
        val bad = """{"messages":[{"id":"a","ar":{"body":"x"},"url":"http://evil.example"}]}"""
        assertEquals("", Announcements.pick(bad, 1, true, emptySet(), now)?.url)
        assertNull(Announcements.pick("not json", 1, true, emptySet(), now))
    }

    @Test fun mergesSourcesAndSkipsABrokenOne() {
        val a = """{"messages":[{"id":"a","ar":{"body":"x"}}]}"""
        val b = """{"messages":[{"id":"b","ar":{"body":"y"}}]}"""
        val merged = Announcements.merge(listOf(a, "not json", b))
        assertEquals("a", Announcements.pick(merged, 1, true, emptySet(), now)?.id)
        assertEquals("b", Announcements.pick(merged, 1, true, setOf("a"), now)?.id)
    }
}
