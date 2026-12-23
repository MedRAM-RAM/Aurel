package com.medram.aurelserver

import android.content.Context
import com.medram.aurelserver.discover.DiscoverQuality
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.FakeRest
import com.medram.aurelserver.services.StackPresets
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** One engine: the screen's resolution and size level end up as one profile and one set of size limits. */
@RunWith(RobolectricTestRunner::class)
class DownloadQualityApplyTest {

    private class Fake : StackPresets.Arr {
        val existing = JSONArray("""[{"id":1,"name":"Any"}]""")
        val definitions = JSONArray("""[
            {"id":1,"quality":{"id":1,"name":"WEBDL-1080p"}},
            {"id":2,"quality":{"id":2,"name":"Bluray-1080p"}},
            {"id":3,"quality":{"id":3,"name":"WEBDL-720p"}},
            {"id":4,"quality":{"id":4,"name":"Remux-1080p"}}]""")
        val changed = mutableListOf<JSONObject>()
        var created: JSONObject? = null
        var updated: JSONObject? = null
        var nextId = 7
        override fun label() = "Radarr"
        override fun schema() = JSONObject("""{"items":[
            {"quality":{"id":3,"name":"WEBDL-720p"}},
            {"quality":{"id":1,"name":"WEBDL-1080p"}},
            {"quality":{"id":2,"name":"Bluray-1080p"}},
            {"quality":{"id":4,"name":"Remux-1080p"}}],"formatItems":[]}""")
        override fun profiles() = existing
        override fun addProfile(p: JSONObject): JSONObject {
            created = JSONObject(p.toString()).put("id", nextId)
            existing.put(created)
            return created!!
        }
        override fun updateProfile(p: JSONObject) { updated = JSONObject(p.toString()) }
        override fun defs() = definitions
        override fun updateDef(d: JSONObject) { changed.add(JSONObject(d.toString())) }
        override fun formats() = JSONArray()
        override fun addFormat(f: JSONObject): JSONObject = JSONObject().put("id", 1)
        override fun updateFormat(f: JSONObject) { }
        val rest = FakeRest("/movie" to """[{"id":11,"qualityProfileId":7,"tags":[]},{"id":12,"qualityProfileId":1,"tags":[]}]""")
        override fun call(method: String, path: String, body: String?) = rest.call(method, path, body)
    }

    private fun presets(): StackPresets = StackPresets.parse(JSONObject("""{
        "namePrefix": "Aurel Server",
        "qualityProfiles": [{"id":"balanced","name":"Balanced 1080p","qualities":["WEBDL-1080p"],"cutoff":"WEBDL-1080p"}],
        "sizes": {"runtimeMinutes": {"radarr": 120, "sonarr": 45},
            "radarr": {"720p": {"min": 400, "preferred": 900, "max": 2048},
                       "1080p": {"min": 700, "preferred": 1500, "max": 4000}}},
        "customFormats": []}"""))

    @Test fun ownProfileCoversTheChosenResolutionOnly() {
        val own = presets().ownProfile("1080p")
        assertEquals(StackPresets.OWN_PROFILE_NAME, own.name)
        assertEquals(listOf("WEBDL-1080p", "WEBRip-1080p", "HDTV-1080p", "Bluray-1080p"), own.qualities)
        assertEquals("Bluray-1080p", own.cutoff)
    }

    @Test fun oneApplyWritesTheProfileAndTheLimitsOfThatResolution() {
        val presets = presets()
        val selection = DownloadQuality.selectionFor(presets, "1080p", 1, radarr = true, sonarr = false)
        val fake = Fake()
        assertTrue(presets.applyQuality(fake, "radarr", selection, StackPresets.Log { }))

        // the app's own profile, created once and reported back for activation
        assertEquals("Aurel Server Download quality", fake.created!!.getString("name"))
        assertEquals(7, selection.appliedIds["radarr"])
        // the medium level is the curated number: 4000 MB for a 120 minute movie
        val maxima = fake.changed.associate { it.getJSONObject("quality").getString("name") to it.getDouble("maxSize") }
        assertEquals(mapOf("WEBDL-1080p" to 33.33, "Bluray-1080p" to 33.33), maxima)
        assertNull("Remux stays untouched", maxima["Remux-1080p"])
        assertNull("another resolution is left alone", maxima["WEBDL-720p"])
    }

    @Test fun sizeLevelsScaleTheCuratedNumbersAndAnEditWins() {
        val presets = presets()
        assertArrayEquals(doubleArrayOf(420.0, 900.0, 2400.0), presets.sizeForLevel("radarr", "1080p", 0), 0.01)
        assertArrayEquals(doubleArrayOf(700.0, 1500.0, 4000.0), presets.sizeForLevel("radarr", "1080p", 1), 0.01)
        assertArrayEquals(doubleArrayOf(1260.0, 2700.0, 7200.0), presets.sizeForLevel("radarr", "1080p", 2), 0.01)
        val selection = DownloadQuality.selectionFor(presets, "1080p", 2, radarr = true, sonarr = true)
        selection.customSizes["radarr/1080p"] = doubleArrayOf(100.0, 200.0, 300.0)
        assertArrayEquals(doubleArrayOf(100.0, 200.0, 300.0), presets.effectiveSize("radarr", "1080p", selection), 0.01)
        assertNull("a resolution the catalogue has no sizes for", presets.effectiveSize("radarr", "2160p", selection))
    }

    @Test fun reapplyingUpdatesTheSameProfileInsteadOfAddingAnother() {
        val presets = presets()
        val fake = Fake()
        val first = DownloadQuality.selectionFor(presets, "1080p", 0, radarr = true, sonarr = false)
        presets.applyQuality(fake, "radarr", first, StackPresets.Log { })
        val again = DownloadQuality.selectionFor(presets, "720p", 2, radarr = true, sonarr = false)
        presets.applyQuality(fake, "radarr", again, StackPresets.Log { })
        assertEquals(2, fake.existing.length())
        assertEquals(7, fake.updated!!.getInt("id"))
        assertEquals(7, again.appliedIds["radarr"])
    }

    @Test fun activationMakesTheProfileTheOneNewTitlesUse() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("download_quality", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("discover_quality", Context.MODE_PRIVATE).edit().clear().commit()
        val selection = DownloadQuality.selectionFor(presets(), "720p", 2, radarr = true, sonarr = true)
        selection.appliedIds["radarr"] = 5
        selection.appliedIds["sonarr"] = 9
        DownloadQuality.activate(context, selection)

        assertEquals(5, DiscoverQuality.selected(context, "radarr"))
        assertEquals(9, DiscoverQuality.selected(context, "sonarr"))
        assertEquals(DownloadQuality.Choice("720p", 2), DownloadQuality.lastChoice(context, "radarr"))
        assertEquals(5, DownloadQuality.selectedId(context, "radarr", JSONArray("""[{"id":5}]""")))

        // choosing another profile by hand is not reported as the app's own choice any more
        DiscoverQuality.select(context, "radarr", 1)
        assertNull(DownloadQuality.lastChoice(context, "radarr"))
        assertEquals(DownloadQuality.Choice("720p", 2), DownloadQuality.lastChoice(context, "sonarr"))
    }

    @Test fun choiceSavedByBeta2AsANumberStillReadsInsteadOfCrashing() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("discover_quality", Context.MODE_PRIVATE).edit().clear().putInt("radarr", 4).putInt("sonarr", 6).commit()
        context.getSharedPreferences("download_quality", Context.MODE_PRIVATE).edit().clear()
            .putInt("radarr", 4).putInt("radarr_resolution", 1080).putInt("radarr_size", 2)
            .putInt("sonarr", 6).putInt("sonarr_resolution", 480).putInt("sonarr_size", 1).commit()
        assertEquals(DownloadQuality.Choice("1080p", 2), DownloadQuality.lastChoice(context, "radarr"))
        assertNull("480p no longer exists, so it is not shown as the choice", DownloadQuality.lastChoice(context, "sonarr"))
    }

    @Test fun detailsIncludeOnlyAllowedGroupsAndTheirLimits() {
        val profile = JSONObject("""{"items":[{"allowed":false,"quality":{"name":"SDTV"}},
            {"allowed":true,"items":[{"quality":{"name":"WEBDL-1080p"}}]}]}""")
        val definitions = JSONArray("""[{"quality":{"name":"WEBDL-1080p"},"maxSize":16}]""")
        assertEquals("WEBDL-1080p · ≤ 16.0 MB/min", DiscoverQuality.details(profile, definitions))
    }
}
