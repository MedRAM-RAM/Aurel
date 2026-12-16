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

    // The dashboard worker sends both languages for every message; the one that was not written has an empty body.
    @Test fun usesTheOtherLanguageWhenTheDevicesOwnIsEmpty() {
        val served = """{"messages":[{"id":"x","min":0,"max":0,"until":"","url":"",
            "ar":{"title":"عنوان","body":"نص عربي"},"en":{"title":"","body":""}}]}"""
        assertEquals("نص عربي", Announcements.pick(served, 120038, false, emptySet(), now)?.body)
        assertEquals("نص عربي", Announcements.pick(served, 120038, true, emptySet(), now)?.body)
        val noBody = """{"messages":[{"id":"y","ar":{"body":" "},"en":{"body":""}}]}"""
        assertNull(Announcements.pick(noBody, 1, false, emptySet(), now))
    }

    @Test fun mergesSourcesAndSkipsABrokenOne() {
        val a = """{"messages":[{"id":"a","ar":{"body":"x"}}]}"""
        val b = """{"messages":[{"id":"b","ar":{"body":"y"}}]}"""
        val merged = Announcements.merge(listOf(a, "not json", b))
        assertEquals("a", Announcements.pick(merged, 1, true, emptySet(), now)?.id)
        assertEquals("b", Announcements.pick(merged, 1, true, setOf("a"), now)?.id)
    }
}
