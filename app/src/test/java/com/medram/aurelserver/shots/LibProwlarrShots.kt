package com.medram.aurelserver.shots

import com.medram.aurelserver.LibraryTabView
import com.medram.aurelserver.ProwlarrTabView
import com.medram.aurelserver.services.JellyfinLibraryClient.LibItem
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
class LibProwlarrShots {
    private fun item(id: String, name: String, year: Int, played: Boolean) = LibItem().apply {
        this.id = id; type = "Movie"; this.name = name; this.year = year; this.played = played
    }

    private val movies = listOf(item("1", "Fjord", 2026, true), item("2", "The Long Night", 2024, false),
        item("3", "Paper Moon", 1973, false), item("4", "Dune: Part Two", 2024, true))

    private fun ix(id: Int, name: String, on: Boolean, privacy: String = "public") = JSONObject().put("id", id).put("name", name)
        .put("enable", on).put("protocol", "torrent").put("privacy", privacy).put("priority", 25)

    @Test fun libraryList() { val a = Shots.activity(); val v = LibraryTabView(a); v.preview(movies, false); Shots.view(a, "library_list", v.root) }
    @Test fun libraryGrid() { val a = Shots.activity(); val v = LibraryTabView(a); v.preview(movies, true); Shots.view(a, "library_grid", v.root) }

    @Test fun prowlarrIndexers() {
        val a = Shots.activity()
        val v = ProwlarrTabView(a)
        val until = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 3_600_000L).toString()
        v.preview(JSONArray().put(ix(1, "1337x", true)).put(ix(2, "YTS", true)).put(ix(3, "EZTV", false)).put(ix(4, "TorrentLeech", true, "private")),
            JSONArray().put(JSONObject().put("indexerId", 4).put("disabledTill", until)))
        Shots.view(a, "prowlarr_indexers", v.root)
    }
}
