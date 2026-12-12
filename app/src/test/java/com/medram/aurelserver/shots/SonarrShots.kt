package com.medram.aurelserver.shots

import com.medram.aurelserver.SonarrTabView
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
class SonarrShots {
    private fun series(id: Int, title: String, files: Int, eps: Int, status: String, mon: Boolean = true) = JSONObject()
        .put("id", id).put("title", title).put("year", 2019).put("monitored", mon).put("status", status).put("network", "HBO")
        .put("overview", "Two families fight over a city while a war builds in the north.")
        .put("statistics", JSONObject().put("episodeFileCount", files).put("episodeCount", eps).put("seasonCount", 3).put("sizeOnDisk", files * 1_200_000_000L))
        .put("seasons", JSONArray().put(JSONObject().put("seasonNumber", 1).put("monitored", true)).put(JSONObject().put("seasonNumber", 2).put("monitored", true)))

    private val list = JSONArray().put(series(1, "Severance", 19, 19, "continuing")).put(series(2, "The Bear", 20, 28, "continuing"))
        .put(series(3, "Chernobyl", 5, 5, "ended")).put(series(4, "Dark", 10, 26, "ended", mon = false))

    private fun ep(id: Int, s: Int, n: Int, has: Boolean) = JSONObject().put("id", id).put("seasonNumber", s).put("episodeNumber", n)
        .put("title", "Episode $n").put("hasFile", has).put("monitored", true).put("airDateUtc", "2024-0$s-1${n}T20:00:00Z")

    @Test fun sonarrList() { val a = Shots.activity(); val v = SonarrTabView(a); v.preview(list, false); Shots.view(a, "sonarr_list", v.root) }
    @Test fun sonarrDetail() {
        val a = Shots.activity(); val v = SonarrTabView(a)
        val eps = JSONArray().put(ep(1, 1, 1, true)).put(ep(2, 1, 2, true)).put(ep(3, 2, 1, true)).put(ep(4, 2, 2, false)).put(ep(5, 2, 3, false))
        v.preview(list, false, series(2, "The Bear", 20, 28, "continuing"), eps); Shots.view(a, "sonarr_detail", v.root, 2400)
    }
}
