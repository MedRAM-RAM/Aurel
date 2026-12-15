package com.medram.aurelserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.medram.aurelserver.services.StackPresets
import org.json.JSONObject

class DownloadQualityTest {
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
