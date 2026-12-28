package com.medram.aurelserver

import com.medram.aurelserver.services.StrictQuality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrictQualityTest {
    private val profile = JSONObject("""{"items":[
        {"quality":{"id":4},"allowed":false},
        {"quality":{"id":7},"allowed":true},
        {"name":"1080p","allowed":true,"items":[{"quality":{"id":3}},{"quality":{"id":15}}]},
        {"name":"720p","allowed":false,"items":[{"quality":{"id":5}}]}]}""")

    @Test fun allowedQualitiesIncludeOpenedGroupsOnly() {
        assertEquals(setOf(7, 3, 15), StrictQuality.allowedIds(profile))
    }

    @Test fun aDownloadOfAForbiddenQualityIsRefused() {
        val allowed = StrictQuality.allowedIds(profile)
        fun rec(id: Int, status: String) = JSONObject("""{"status":"$status","quality":{"quality":{"id":$id}}}""")
        assertTrue(StrictQuality.refused(rec(5, "downloading"), allowed))
        assertFalse(StrictQuality.refused(rec(3, "downloading"), allowed))
        assertFalse(StrictQuality.refused(rec(5, "completed"), allowed))
    }
}
