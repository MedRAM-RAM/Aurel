package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekPicturesTest {
    @Test fun onlyLibrariesWithVideoAreSwitched() {
        for (kind in listOf("\"movies\"", "\"tvshows\"", "\"homevideos\"", "\"\"", "null")) assertTrue(kind, SeekPictures.holdsVideo(JSONObject("""{"CollectionType":$kind}""")))
        assertTrue(SeekPictures.holdsVideo(JSONObject()))
        for (kind in listOf("music", "books", "boxsets", "playlists")) assertFalse(kind, SeekPictures.holdsVideo(JSONObject().put("CollectionType", kind)))
    }

    @Test fun theOtherOptionsOfALibraryStay() {
        val options = JSONObject("""{"EnableTrickplayImageExtraction":false,"PreferredMetadataLanguage":"ar"}""")
        assertTrue(SeekPictures.wantLibrary(options, true))
        assertTrue(options.getBoolean("EnableTrickplayImageExtraction"))
        assertEquals("ar", options.getString("PreferredMetadataLanguage"))
        assertFalse(SeekPictures.wantLibrary(options, true))
        assertTrue(SeekPictures.wantLibrary(options, false))
    }

    @Test fun picturesAreMadeBehindEverythingElse() {
        val server = JSONObject("""{"ServerName":"x","TrickplayOptions":{"EnableKeyFrameOnlyExtraction":false,"ProcessPriority":"BelowNormal","ProcessThreads":1,"Interval":10000}}""")
        assertTrue(SeekPictures.wantGentle(server))
        val t = server.getJSONObject("TrickplayOptions")
        assertEquals("Idle", t.getString("ProcessPriority"))
        assertTrue(t.getBoolean("EnableKeyFrameOnlyExtraction"))
        assertEquals(10000, t.getInt("Interval"))
        assertFalse(SeekPictures.wantGentle(server))
        assertFalse("a Jellyfin without them", SeekPictures.wantGentle(JSONObject("{}")))
        assertTrue(SeekPictures.wantGentle(JSONObject("""{"TrickplayOptions":{"ProcessPriority":"Normal"}}""")))
    }
}
