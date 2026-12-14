package com.medram.aurelserver

import com.medram.aurelserver.services.DownloadQuality
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.medram.aurelserver.services.StackPresets
import org.json.JSONObject

class DownloadQualityTest {
    @Test fun qualitySelectionExcludesDiscAndRemux() {
        assertTrue(DownloadQuality.matches("SDTV", 480))
        assertTrue(DownloadQuality.matches("DVD", 480))
        assertTrue(DownloadQuality.matches("WEBDL-1080p", 1080))
        assertFalse(DownloadQuality.matches("Bluray-720p", 1080))
        assertFalse(DownloadQuality.matches("Remux-1080p", 1080))
        assertFalse(DownloadQuality.matches("BR-DISK", 1080))
    }

    @Test fun generatedProfileAllowsChosenQualityAndSetsCutoff() {
        val schema = JSONObject("""{"items":[{"quality":{"id":1,"name":"SDTV"}},{"quality":{"id":2,"name":"WEBDL-1080p"}}]}""")
        val profile = StackPresets.Profile().apply {
            qualities.add("WEBDL-1080p")
            cutoff = "WEBDL-1080p"
        }
        val result = StackPresets.profileBody(schema, profile, emptyMap(), emptyMap())
        assertFalse(result.getJSONArray("items").getJSONObject(0).getBoolean("allowed"))
        assertTrue(result.getJSONArray("items").getJSONObject(1).getBoolean("allowed"))
        org.junit.Assert.assertEquals(2, result.getInt("cutoff"))
    }
}
