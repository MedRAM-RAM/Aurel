package com.medram.aurelserver

import android.content.Context
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.QualityRecommendation.Size
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DownloadQualityApplyTest {
    private class Fake : DownloadQuality.Gateway {
        val existing = JSONArray("""[{"id":1,"name":"Any"},{"id":2,"name":"Aurel Server Download quality"}]""")
        val media = JSONArray("""[{"id":10,"qualityProfileId":1},{"id":11,"qualityProfileId":1}]""")
        val changedDefinitions = mutableListOf<JSONObject>()
        var created: JSONObject? = null
        var updated: JSONObject? = null
        var failNext = false
        override fun schema() = JSONObject("""{"items":[{"quality":{"id":1,"name":"SDTV"}},{"quality":{"id":2,"name":"WEBDL-1080p"}}]}""")
        override fun definitions() = JSONArray("""[{"quality":{"id":1,"name":"SDTV"}},{"quality":{"id":2,"name":"WEBDL-1080p"}}]""")
        override fun profiles() = existing
        override fun create(profile: JSONObject): JSONObject {
            created = JSONObject(profile.toString()).put("id", 3)
            existing.put(created)
            return created!!
        }
        override fun update(profile: JSONObject) { updated = JSONObject(profile.toString()) }
        override fun updateDefinition(definition: JSONObject) { changedDefinitions.add(JSONObject(definition.toString())) }
        override fun items() = media
        override fun updateItem(item: JSONObject) {
            if (failNext) { failNext = false; throw IllegalStateException("offline") }
        }
    }

    @Test fun applyCreatesSeparateProfileUpdatesSizeAndLibraryAndCanBeRetried() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("download_quality", Context.MODE_PRIVATE).edit().clear().commit()
        val fake = Fake()
        val id = DownloadQuality.apply(context, "radarr", 1080, Size.SMALL, fake)
        assertEquals(3, id)
        assertEquals("Aurel Server Download quality 2", fake.created!!.getString("name"))
        assertEquals(16.0, fake.changedDefinitions.single().getDouble("maxSize"), 0.001)
        assertEquals(3, fake.media.getJSONObject(0).getInt("qualityProfileId"))
        assertEquals(3, fake.media.getJSONObject(1).getInt("qualityProfileId"))
        assertEquals(3, DownloadQuality.selectedId(context, "radarr", fake.profiles()))
        DownloadQuality.apply(context, "radarr", 1080, Size.LARGE, fake)
        assertEquals(3, fake.updated!!.getInt("id"))
        assertEquals(3, fake.existing.length())
    }

    @Test fun failedApplyDoesNotSetActiveProfile() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("download_quality", Context.MODE_PRIVATE).edit().clear().commit()
        val fake = Fake().apply { failNext = true }
        try {
            DownloadQuality.apply(context, "sonarr", 1080, Size.SMALL, fake)
            fail("Expected a service error")
        } catch (_: IllegalStateException) {}
        assertNull(DownloadQuality.selectedId(context, "sonarr", fake.profiles()))
    }
}
