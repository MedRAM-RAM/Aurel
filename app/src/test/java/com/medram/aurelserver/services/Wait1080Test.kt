package com.medram.aurelserver.services

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wait1080Test {
    private val own = """{"id":1,"order":2147483647,"torrentDelay":0,"tags":[]}"""
    private val mine = """{"id":4,"order":1,"torrentDelay":60,"tags":[9]}"""
    private val movies = """[{"id":11,"qualityProfileId":7,"tags":[]},{"id":12,"qualityProfileId":1,"tags":[]},{"id":13,"qualityProfileId":7,"tags":[1]}]"""

    @Test fun onlyTitlesOnTheProfileWait() {
        val api = FakeRest("/tag" to """[{"id":9,"label":"kids"}]""", "/delayprofile" to "[$own,$mine]", "/movie" to movies)
        Wait1080.set(api, "radarr", 7, true)
        val tag = api.list("/tag").single { it.getString("label") == "aurel-1080p-first" }.getInt("id")
        val delay = api.list("/delayprofile").last()
        assertEquals("[$tag]", delay.getJSONArray("tags").toString())
        assertEquals(720, delay.getInt("torrentDelay"))
        assertTrue("1080p never waits", delay.getBoolean("bypassIfHighestQuality"))
        assertEquals("the user's own stay", listOf(0, 60), api.list("/delayprofile").take(2).map { it.getInt("torrentDelay") })
        val auto = api.list("/autotagging").single()
        assertTrue(auto.getBoolean("removeTagsAutomatically"))
        assertEquals(7, auto.getJSONArray("specifications").getJSONObject(0).getJSONArray("fields").getJSONObject(0).getInt("value"))
        val tagged = JSONObject(api.writes.single { it.first == "PUT /movie/editor" }.second!!)
        assertEquals("[11,13]", tagged.getJSONArray("movieIds").toString())
        assertEquals("add", tagged.getString("applyTags"))
    }

    @Test fun aSecondApplyMakesNothingTwiceAndFollowsTheProfile() {
        val api = FakeRest("/tag" to "[]", "/delayprofile" to "[$own]", "/series" to """[{"id":5,"qualityProfileId":8,"tags":[1]}]""")
        Wait1080.set(api, "sonarr", 7, true)
        Wait1080.set(api, "sonarr", 8, true)
        assertEquals(1, api.list("/tag").size)
        assertEquals(2, api.list("/delayprofile").size)
        assertEquals(8, api.list("/autotagging").single().getJSONArray("specifications").getJSONObject(0).getJSONArray("fields").getJSONObject(0).getInt("value"))
        assertTrue("it has the tag already", api.writes.none { it.first == "PUT /series/editor" })
    }

    @Test fun switchedOffNothingWaits() {
        val api = FakeRest("/tag" to """[{"id":9,"label":"kids"}]""", "/delayprofile" to "[$own,$mine]", "/movie" to movies)
        Wait1080.set(api, "radarr", 7, false)
        assertTrue("never switched on", api.writes.isEmpty())
        Wait1080.set(api, "radarr", 7, true)
        Wait1080.set(api, "radarr", 7, false)
        assertEquals(listOf(1, 4), api.list("/delayprofile").map { it.getInt("id") })
    }

    private fun held(item: Int, title: String, until: String, profile: Int = 7, resolution: Int = 720, status: String = "delay") =
        """{"movieId":$item,"title":"$title","status":"$status","estimatedCompletionTime":"$until","movie":{"qualityProfileId":$profile},
            "quality":{"quality":{"resolution":$resolution}}}"""

    @Test fun theSitesAreAskedOnceMoreInTheLastHour() {
        val now = java.time.Instant.parse("2026-12-23T20:30:00Z").toEpochMilli()
        val api = FakeRest()
        api.answers["GET /queue?page=1&pageSize=200&includeMovie=true"] = {
            "{\"records\":[" + listOf(held(1, "soon", "2026-12-23T21:00:00Z"), held(2, "later", "2026-12-23T23:00:00Z"), held(3, "other profile", "2026-12-23T21:00:00Z", profile = 1),
                held(4, "running", "2026-12-23T21:00:00Z", status = "downloading"), held(5, "user's own wait", "2026-12-23T21:00:00Z", resolution = 1080)).joinToString(",") + "]}" }
        Wait1080.lastLook(api, "radarr", 7, now)
        val search = JSONObject(api.writes.single().second!!)
        assertEquals("MoviesSearch", search.getString("name"))
        assertEquals("[1]", search.getJSONArray("movieIds").toString())
        Wait1080.lastLook(api, "radarr", 7, now + 60_000)
        assertEquals("once is enough", 1, api.writes.size)
        assertEquals(3, Wait1080.held(JSONObject(api.call("GET", "/queue?page=1&pageSize=200&includeMovie=true", null))))
    }

    @Test fun onlyWhatIsNewWaits() {
        assertTrue(Wait1080.fresh(11 * 3_600_000L))
        assertFalse(Wait1080.fresh(12 * 3_600_000L))
    }
}
