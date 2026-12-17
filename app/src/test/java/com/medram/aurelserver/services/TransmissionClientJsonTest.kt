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

    @Test fun qbitUsesSeparateCategoriesAndLocalPort() {
        for ((service, category) in mapOf("radarr" to "movieCategory", "sonarr" to "tvCategory")) {
            val client = ArrApi.qbitClient(service, "user", "test-password")
            assertEquals("QBittorrentSettings", client.getString("configContract"))
            assertEquals(service, field(client, category))
            assertEquals("127.0.0.1", field(client, "host"))
            assertEquals(9092, field(client, "port"))
            assertFalse(client.getBoolean("enable"))
        }
    }

    @Test fun switchingPreservesBothIdsAndDisablesThePreviousClientFirst() {
        for (service in listOf("radarr", "sonarr")) {
            fun clients() = listOf(JSONObject(ArrApi.transmissionClientJson(service == "radarr", "/d/$service")),
                ArrApi.qbitClient(service, "user", "test-password"))
            val existing = org.json.JSONArray(clients().mapIndexed { index, client -> client.put("id", index + 1) })
            for (active in listOf("qBittorrent", "Transmission")) {
                val updates = ArrApi.clientUpdates(existing, clients(), active)
                assertEquals(2, updates.size)
                assertFalse(updates.first().getBoolean("enable"))
                assertTrue(updates.last().getBoolean("enable"))
                assertEquals(active, updates.last().getString("name"))
                assertEquals(if (active == "Transmission") 1 else 2, updates.last().getInt("id"))
            }
        }
    }
}
