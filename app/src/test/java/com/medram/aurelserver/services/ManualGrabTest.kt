package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualGrabTest {
    private fun rel(guid: String, title: String, indexer: String = "") =
        JSONObject().put("guid", guid).put("title", title).put("indexer", indexer)

    @Test fun matchesTheServiceCopyByGuid() {
        val list = listOf(rel("a", "Other"), rel("x", "Movie 2020 720p"))
        assertEquals("x", ManualGrab.match(rel("x", "renamed"), list)!!.optString("guid"))
    }

    @Test fun fallsBackToTheTitleAndPrefersTheSameIndexer() {
        val list = listOf(rel("1", "Movie.2020.1080p.WEB", "Other site"), rel("2", "Movie 2020 1080p WEB", "Nyaa.si (Prowlarr)"))
        assertEquals("2", ManualGrab.match(rel("z", "movie 2020 1080p web", "Nyaa.si"), list)!!.optString("guid"))
    }

    @Test fun noMatchWhenTheTitleDiffers() {
        assertNull(ManualGrab.match(rel("z", "Something else"), listOf(rel("1", "Movie 2020"))))
    }

    @Test fun magnetWinsOverTheDownloadAddress() {
        assertEquals("magnet:?xt=1", ManualGrab.link(JSONObject().put("magnetUrl", "magnet:?xt=1").put("downloadUrl", "http://x")))
        assertEquals("http://x", ManualGrab.link(JSONObject().put("magnetUrl", "null").put("downloadUrl", "http://x")))
        assertNull(ManualGrab.link(JSONObject()))
    }

    @Test fun prowlarrCategoriesPickTheService() {
        fun cats(vararg ids: Int) = JSONObject().put("categories", JSONArray().apply { ids.forEach { put(JSONObject().put("id", it)) } })
        assertEquals("radarr", ManualGrab.serviceForCategories(cats(2040)))
        assertEquals("sonarr", ManualGrab.serviceForCategories(cats(100001, 5070)))
        assertNull(ManualGrab.serviceForCategories(cats(3000)))
    }

    @Test fun aPickIsKnownAgainByItsHash() {
        val hash = "00124C0E6BBA254A9DC9F519B335AA7C1367A88A"
        assertEquals(hash, ManualGrab.magnetHash("magnet:?xt=urn:btih:${hash.lowercase()}&dn=Film"))
        assertEquals("in base 32", hash, ManualGrab.magnetHash("magnet:?dn=Film&xt=urn%3Abtih%3AAAJEYDTLXISUVHOJ6UM3GNNKPQJWPKEK"))
        assertNull(ManualGrab.magnetHash("magnet:?xt=urn:btmh:1220abcdef"))
        val info = "d6:lengthi5e4:name1:a12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaae"
        assertEquals("D0D24694DA2B8AA2FB5978C5A9F0DED040B4FB36", ManualGrab.torrentHash("d8:announce3:url4:info${info}e".toByteArray()))
        assertNull("no torrent file", ManualGrab.torrentHash("<html></html>".toByteArray()))
    }
}
