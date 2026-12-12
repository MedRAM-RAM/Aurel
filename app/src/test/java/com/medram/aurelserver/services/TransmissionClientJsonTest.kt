package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Radarr / Sonarr reject a Transmission client that has both a category and a directory. */
class TransmissionClientJsonTest {
    private fun field(o: JSONObject, name: String): Any? {
        val f = o.getJSONArray("fields")
        for (i in 0 until f.length()) if (f.getJSONObject(i).getString("name") == name) return f.getJSONObject(i).opt("value")
        return null
    }

    @Test fun sonarrClientHasEmptyCategoryAndOwnFolder() {
        val o = JSONObject(ArrApi.transmissionClientJson(false, "/sdcard/AurelServerMedia/Downloads/sonarr"))
        assertEquals("", field(o, "tvCategory"))
        assertEquals("/sdcard/AurelServerMedia/Downloads/sonarr", field(o, "tvDirectory"))
        assertEquals(null, field(o, "movieCategory"))
        System.getenv("TRANSMISSION_BODY_OUT")?.let { java.io.File(it).writeText(o.toString()) }
    }

    @Test fun radarrClientHasEmptyCategory() {
        val o = JSONObject(ArrApi.transmissionClientJson(true, "/d/radarr"))
        assertEquals("", field(o, "movieCategory"))
        assertEquals("/d/radarr", field(o, "movieDirectory"))
    }

    @Test fun existingClientWithCategoryOrOtherFolderIsRewritten() {
        val good = JSONObject(ArrApi.transmissionClientJson(false, "/d/sonarr"))
        assertFalse(ArrApi.transmissionNeedsUpdate(good, false, "/d/sonarr/"))
        assertTrue(ArrApi.transmissionNeedsUpdate(good, false, "/d/other"))
        val withCategory = JSONObject(good.toString().replace("\"tvCategory\",\"value\":\"\"", "\"tvCategory\",\"value\":\"tv-sonarr\""))
        assertTrue(ArrApi.transmissionNeedsUpdate(withCategory, false, "/d/sonarr"))
        assertTrue(ArrApi.transmissionNeedsUpdate(JSONObject(good.toString()).put("enable", false), false, "/d/sonarr"))
    }

    @Test fun validationReasonIsReadable() {
        val err = "[{\"propertyName\":\"TvCategory\",\"errorMessage\":\"Cannot use Category and Directory\"}]"
        assertEquals("HTTP 400: Cannot use Category and Directory", ArrHttp.reason(400, err))
    }
}
