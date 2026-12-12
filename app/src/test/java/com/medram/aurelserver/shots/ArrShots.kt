package com.medram.aurelserver.shots

import com.medram.aurelserver.RadarrTabView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ArrShots {
    private fun movie(id: Int, title: String, year: Int, has: Boolean, mon: Boolean = true) = JSONObject()
        .put("id", id).put("title", title).put("year", year).put("hasFile", has).put("monitored", mon).put("runtime", 118)
        .put("status", "released").put("studio", "A24").put("sizeOnDisk", if (has) 2_340_000_000L else 0L)
        .put("overview", "A heist goes wrong in a small town, and the crew has one night to fix it before the police arrive.")
        .put("movieFile", if (has) JSONObject().put("id", id).put("size", 2_340_000_000L)
            .put("quality", JSONObject().put("quality", JSONObject().put("name", "WEBDL-1080p"))) else JSONObject.NULL)

    private val list = JSONArray().put(movie(1, "How to Rob a Bank", 2026, false)).put(movie(2, "Fjord", 2026, true))
        .put(movie(3, "The Long Night", 2024, true)).put(movie(4, "Paper Moon", 1973, false, mon = false))
        .put(movie(5, "Dune: Part Two", 2024, true))

    @Test fun radarrList() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, false); Shots.view(a, "radarr_list", v.root) }
    @Test fun radarrGrid() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, true); Shots.view(a, "radarr_grid", v.root) }
    @Test fun radarrDetail() { val a = Shots.activity(); val v = RadarrTabView(a); v.preview(list, false, movie(2, "Fjord", 2026, true)); Shots.view(a, "radarr_detail", v.root) }
}
