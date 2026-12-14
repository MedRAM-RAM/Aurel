package com.medram.aurelserver.discover

import android.content.Context
import org.json.JSONArray

/** The app's defaults for Discover; Sonarr and Radarr assign profiles to individual titles. */
object DiscoverQuality {
    data class Profile(val id: Int, val name: String, val titleCount: Int)

    fun profiles(profiles: JSONArray, titles: JSONArray): List<Profile> {
        val counts = mutableMapOf<Int, Int>()
        for (i in 0 until titles.length()) {
            val id = titles.optJSONObject(i)?.optInt("qualityProfileId", 0) ?: 0
            if (id > 0) counts[id] = (counts[id] ?: 0) + 1
        }
        return (0 until profiles.length()).mapNotNull { i ->
            val item = profiles.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optInt("id", 0)
            if (id <= 0) null else Profile(id, item.optString("name", "#$id"), counts[id] ?: 0)
        }
    }

    data class Loaded(val profiles: List<Profile>, val libraryAvailable: Boolean)

    /** A library read failure must not prevent choosing an otherwise available profile. */
    fun load(readProfiles: () -> JSONArray, readTitles: () -> JSONArray): Loaded {
        val profileData = readProfiles()
        val titles = try { readTitles() } catch (_: Exception) { null }
        return Loaded(profiles(profileData, titles ?: JSONArray()), titles != null)
    }

    fun selected(ctx: Context, service: String): Int =
        ctx.getSharedPreferences("discover_quality", Context.MODE_PRIVATE).getInt(service, 0)

    fun select(ctx: Context, service: String, id: Int) {
        ctx.getSharedPreferences("discover_quality", Context.MODE_PRIVATE).edit().putInt(service, id).apply()
    }

    /** Zero means the first available profile; an explicit missing profile must never silently change. */
    fun resolve(profiles: JSONArray, selected: Int): Int {
        val ids = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it)?.optInt("id", 0)?.takeIf { id -> id > 0 } }
        if (selected > 0) {
            require(ids.contains(selected)) { "The selected quality profile no longer exists. Choose another in Setup presets." }
            return selected
        }
        return ids.firstOrNull() ?: throw IllegalStateException("No quality profiles available.")
    }
}
