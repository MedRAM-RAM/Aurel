package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedLibrariesTest {
    @Test fun listsTheFoldersOfMovieAndShowLibraries() {
        val out = JSONObject(SharedLibraries.list(JSONArray("""[
            {"CollectionType":"movies","Locations":["/storage/emulated/0/Films","/storage/1234-ABCD/Movies"]},
            {"CollectionType":"tvshows","Locations":["/storage/emulated/0/Series"]},
            {"CollectionType":"music","Locations":["/storage/emulated/0/Music"]},
            {"Locations":["/storage/emulated/0/Mixed"]}]""")))
        assertEquals("""["/storage/emulated/0/Films","/storage/1234-ABCD/Movies"]""", out.getJSONArray("movies").toString().replace("\\/", "/"))
        assertEquals("/storage/emulated/0/Series", out.getJSONArray("shows").getString(0))
        assertEquals(1, out.getJSONArray("shows").length())
    }
}
