package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1080p with 720p as the last choice, in the order the services keep their qualities (Radarr 7.0.3, Sonarr 4.0.20). */
class Last720Test {
    private val presets = StackPresets.parse(JSONObject("""{"namePrefix":"Aurel Server","customFormats":[]}"""))

    /** "A|1000 Group: B, C|D": single qualities and groups, from the worst to the best. */
    private fun items(order: String, allowed: (String) -> Boolean = { false }): JSONArray {
        var id = 0
        fun one(name: String) = JSONObject().put("quality", JSONObject().put("id", ++id).put("name", name)).put("items", JSONArray()).put("allowed", allowed(name))
        return JSONArray(order.split("|").map { part ->
            if (':' !in part) one(part) else {
                val members = part.substringAfter(": ").split(", ")
                JSONObject().put("id", part.substringBefore(' ').toInt()).put("name", part.substringAfter(' ').substringBefore(':'))
                    .put("items", JSONArray(members.map(::one))).put("allowed", members.any(allowed))
            }
        })
    }

    private val radarr = "SDTV|Bluray-576p|HDTV-720p|1001 WEB 720p: WEBDL-720p, WEBRip-720p|Bluray-720p|HDTV-1080p|1002 WEB 1080p: WEBDL-1080p, WEBRip-1080p|" +
        "Bluray-1080p|Remux-1080p|1003 WEB 2160p: WEBDL-2160p, WEBRip-2160p"
    private val sonarr = "SDTV|Bluray-576p|HDTV-720p|HDTV-1080p|Raw-HD|1001 WEB 720p: WEBRip-720p, WEBDL-720p|Bluray-720p|" +
        "1002 WEB 1080p: WEBRip-1080p, WEBDL-1080p|Bluray-1080p|Bluray-1080p Remux|1003 WEB 2160p: WEBRip-2160p, WEBDL-2160p"
    private val wanted = listOf("720p", "1080p").flatMap { r -> listOf("HDTV", "WEBDL", "WEBRip", "Bluray").map { "$it-$r" } }

    private fun names(i: JSONObject): List<String> = i.optJSONObject("quality")?.let { listOf(it.getString("name")) } ?: i.getJSONArray("items").rows().flatMap(::names)
    private fun allowed(items: JSONArray) = items.rows().filter { it.getBoolean("allowed") }

    private fun check(items: JSONArray, before: String) {
        val two = allowed(items)
        assertEquals("each resolution is one choice, 1080p the better one", listOf("720p", "1080p"), two.map { it.getString("name") })
        for (group in two) assertTrue(names(group).size == 4 && names(group).all { it.endsWith("-" + group.getString("name")) })
        assertEquals("no quality is lost or there twice", items(before).rows().flatMap(::names).sorted(), items.rows().flatMap(::names).sorted())
        val ids = items.rows().filter { !it.has("quality") }.map { it.getInt("id") }
        assertEquals("every group has its own number", ids.distinct(), ids)
    }

    @Test fun aNewProfileTakes720pOnlyBelowEvery1080p() {
        for (order in listOf(radarr, sonarr)) {
            val body = StackPresets.profileBody(JSONObject().put("items", items(order)).put("formatItems", JSONArray()), presets.ownProfile("1080p", true), emptyMap(), emptyMap())
            check(body.getJSONArray("items"), order)
            assertEquals("the wait lets only 1080p through at once", allowed(body.getJSONArray("items")).last().getInt("id"), body.getInt("cutoff"))
        }
    }

    @Test fun without720pTheOrderOfTheServiceStays() {
        val body = StackPresets.profileBody(JSONObject().put("items", items(sonarr)).put("formatItems", JSONArray()), presets.ownProfile("1080p"), emptyMap(), emptyMap())
        assertEquals(items(sonarr).rows().map(::names), body.getJSONArray("items").rows().map(::names))
        assertTrue(allowed(body.getJSONArray("items")).flatMap(::names).all { it.endsWith("1080p") })
    }

    private class Profiles(vararg profiles: JSONObject) : StackPresets.Arr {
        val rest = FakeRest("/qualityprofile" to JSONArray(profiles.toList()).toString(), "/movie" to "[]")
        var updated: JSONObject? = null
        override fun label() = "Radarr"
        override fun schema() = JSONObject()
        override fun profiles() = JSONArray(rest.list("/qualityprofile"))
        override fun addProfile(p: JSONObject) = p
        override fun updateProfile(p: JSONObject) { updated = p }
        override fun defs() = JSONArray()
        override fun updateDef(d: JSONObject) {}
        override fun formats() = JSONArray()
        override fun addFormat(f: JSONObject) = f
        override fun updateFormat(f: JSONObject) {}
        override fun call(method: String, path: String, body: String?) = rest.call(method, path, body)
    }

    private fun old(allowed: (String) -> Boolean, name: String = "Aurel Server Download quality") =
        JSONObject().put("id", 7).put("name", name).put("cutoff", 5).put("upgradeAllowed", false).put("minFormatScore", 3).put("items", items(sonarr, allowed))

    @Test fun aProfileMadeBeforeIsPutInOrder() {
        val arr = Profiles(old({ it in wanted }))
        presets.put720Last(arr, "radarr", 7)
        val now = arr.updated!!
        check(now.getJSONArray("items"), sonarr)
        assertEquals(allowed(now.getJSONArray("items")).last().getInt("id"), now.getInt("cutoff"))
        assertEquals("the rest of it stays", 3, now.getInt("minFormatScore"))
        assertEquals(1, arr.rest.list("/delayprofile").size)
        // Once more changes nothing.
        val again = Profiles(now)
        presets.put720Last(again, "radarr", 7)
        assertEquals(now.toString(), again.updated.toString())
    }

    @Test fun otherProfilesStayAsTheyAre() {
        for (profile in listOf(old({ it in wanted }, "My own"), old({ it.endsWith("1080p") }), old({ it.endsWith("720p") }), old({ it in wanted || it == "SDTV" }))) {
            val arr = Profiles(profile)
            presets.put720Last(arr, "radarr", 7)
            assertEquals(null, arr.updated)
            assertTrue(arr.rest.writes.isEmpty())
        }
    }
}
