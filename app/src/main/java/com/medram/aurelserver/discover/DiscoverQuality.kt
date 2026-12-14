package com.medram.aurelserver.discover

import android.content.Context
import org.json.JSONArray

/** The app's defaults for Discover; Sonarr and Radarr assign profiles to individual titles. */
object DiscoverQuality {
    data class Profile(val id: Int, val name: String, val titleCount: Int, val details: String = "")

    internal fun details(profile: org.json.JSONObject, definitions: JSONArray?): String {
        val names = linkedSetOf<String>()
        val items = profile.optJSONArray("items") ?: return ""
        fun collect(rows: JSONArray, group: Boolean = false) {
            for (i in 0 until rows.length()) {
                val item = rows.getJSONObject(i)
                if (!item.optBoolean("allowed", group)) continue
                val children = item.optJSONArray("items")
                if (children != null && children.length() > 0) collect(children, true)
                else item.optJSONObject("quality")?.optString("name")?.let { names.add(it) }
            }
        }
        collect(items)
        val limits = mutableMapOf<String, String>()
        if (definitions != null) for (i in 0 until definitions.length()) {
            val def = definitions.getJSONObject(i)
            val name = def.optJSONObject("quality")?.optString("name") ?: continue
            val max = def.optDouble("maxSize", 0.0)
            if (max > 0) limits[name] = "≤ $max MB/min"
        }
        return names.groupBy { limits[it] }.entries.joinToString("\n") { (limit, qualities) ->
            qualities.joinToString(", ") + (limit?.let { " · $it" } ?: "")
        }
    }

    fun profiles(profiles: JSONArray, titles: JSONArray, definitions: JSONArray? = null): List<Profile> {
        val counts = mutableMapOf<Int, Int>()
        for (i in 0 until titles.length()) {
            val id = titles.optJSONObject(i)?.optInt("qualityProfileId", 0) ?: 0
            if (id > 0) counts[id] = (counts[id] ?: 0) + 1
        }
        return (0 until profiles.length()).mapNotNull { i ->
            val item = profiles.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optInt("id", 0)
            if (id <= 0) null else Profile(id, item.optString("name", "#$id"), counts[id] ?: 0, details(item, definitions))
        }
    }

    data class Loaded(val profiles: List<Profile>, val libraryAvailable: Boolean)

    /** A library read failure must not prevent choosing an otherwise available profile. */
    fun load(readProfiles: () -> JSONArray, readTitles: () -> JSONArray, definitions: JSONArray? = null): Loaded {
        val profileData = readProfiles()
        val titles = try { readTitles() } catch (_: Exception) { null }
        return Loaded(profiles(profileData, titles ?: JSONArray(), definitions), titles != null)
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
            require(ids.contains(selected)) { "The selected quality profile no longer exists. Choose another in Download quality." }
            return selected
        }
        return ids.firstOrNull() ?: throw IllegalStateException("No quality profiles available.")
    }
}
