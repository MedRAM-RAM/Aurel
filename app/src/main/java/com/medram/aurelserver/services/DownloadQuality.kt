package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.discover.DiscoverQuality
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Applies the selected quality to each service and to its existing library. */
object DownloadQuality {
    private const val PREFS = "download_quality"
    internal interface Gateway {
        fun schema(): JSONObject
        fun definitions(): JSONArray
        fun profiles(): JSONArray
        fun create(profile: JSONObject): JSONObject
        fun update(profile: JSONObject)
        fun updateDefinition(definition: JSONObject)
        fun items(): JSONArray
        fun updateItem(item: JSONObject)
    }

    private fun gateway(context: Context, service: String): Gateway {
        return if (service == "radarr") {
            val api = RadarrApi.get(context)
            object : Gateway {
                override fun schema() = api.qualityProfileSchema()
                override fun definitions() = api.qualityDefinitions()
                override fun profiles() = api.qualityProfiles()
                override fun create(profile: JSONObject) = api.addQualityProfile(profile)
                override fun update(profile: JSONObject) = api.updateQualityProfile(profile)
                override fun updateDefinition(definition: JSONObject) = api.updateQualityDefinition(definition)
                override fun items() = api.movies()
                override fun updateItem(item: JSONObject) { api.putMovie(item) }
            }
        } else {
            require(service == "sonarr")
            val api = SonarrApi.get(context)
            object : Gateway {
                override fun schema() = api.qualityProfileSchema()
                override fun definitions() = api.qualityDefinitions()
                override fun profiles() = api.qualityProfiles()
                override fun create(profile: JSONObject) = api.addQualityProfile(profile)
                override fun update(profile: JSONObject) = api.updateQualityProfile(profile)
                override fun updateDefinition(definition: JSONObject) = api.updateQualityDefinition(definition)
                override fun items() = api.series()
                override fun updateItem(item: JSONObject) = api.putSeries(item)
            }
        }
    }

    fun lastChoice(context: Context): QualityRecommendation.Choice? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resolution = prefs.getInt("last_resolution", 0)
        val size = QualityRecommendation.Size.entries.getOrNull(prefs.getInt("last_size", -1)) ?: return null
        return if (resolution in listOf(480, 720, 1080, 2160)) QualityRecommendation.Choice(resolution, size) else null
    }

    fun selectedId(context: Context, service: String, profiles: JSONArray): Int? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(service, 0)
        return (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
            .firstOrNull { it.optInt("id") == id }?.optInt("id")
    }

    /** Called for services installed during an unrestored first setup. */
    fun applyForFreshInstall(context: Context, service: String): Boolean {
        val profiles: JSONArray
        val items: JSONArray
        if (service == "radarr") {
            val api = RadarrApi.get(context)
            profiles = api.qualityProfiles()
            items = api.movies()
        } else {
            val api = SonarrApi.get(context)
            profiles = api.qualityProfiles()
            items = api.series()
        }
        if (items.length() != 0 || selectedId(context, service, profiles) != null) return false
        val knownDefaults = setOf("any", "sd", "hd-720p", "hd-1080p", "ultra-hd",
            "remux + web 1080p", "remux + web 2160p", "web-1080p", "web-2160p")
        for (i in 0 until profiles.length()) {
            if (profiles.getJSONObject(i).optString("name").lowercase(Locale.ROOT) !in knownDefaults) return false
        }
        val resolution = QualityRecommendation.forDevice(context).resolution
        apply(context, service, resolution, QualityRecommendation.Size.SMALL)
        return true
    }

    fun apply(context: Context, service: String, resolution: Int, size: QualityRecommendation.Size): Int {
        return apply(context, service, resolution, size, gateway(context, service))
    }

    internal fun apply(context: Context, service: String, resolution: Int, size: QualityRecommendation.Size, api: Gateway): Int {
        require(resolution in listOf(480, 720, 1080, 2160))
        require(service == "radarr" || service == "sonarr")
        val schema = api.schema()
        val definitions = api.definitions()
        val selected = ArrayList<JSONObject>()
        for (i in 0 until definitions.length()) {
            val definition = definitions.getJSONObject(i)
            val name = definition.optJSONObject("quality")?.optString("name").orEmpty()
            if (matches(name, resolution)) selected.add(definition)
        }
        require(selected.isNotEmpty()) { "No matching quality is available in $service." }
        val profile = StackPresets.Profile().apply {
            name = "Download quality"
            selected.forEach { qualities.add(it.getJSONObject("quality").getString("name")) }
            cutoff = qualities.last()
        }
        val body = StackPresets.profileBody(schema, profile, emptyMap(), emptyMap())
        val baseName = "Aurel Server Download quality"
        val profiles = api.profiles()
        val savedId = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("${service}_owned", 0)
        val allProfiles = (0 until profiles.length()).mapNotNull { profiles.optJSONObject(it) }
        val existing = allProfiles.firstOrNull { it.optInt("id") == savedId && savedId > 0 }
        var name = existing?.optString("name") ?: baseName
        var suffix = 2
        val names = allProfiles.map { it.optString("name") }.toSet()
        if (existing == null) {
            while (name in names) name = "$baseName ${suffix++}"
        }
        body.put("name", name)
        val id = if (existing != null) {
            val id = existing.getInt("id")
            body.put("id", id)
            api.update(body)
            id
        } else {
            api.create(body).getInt("id")
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("${service}_owned", id).apply()
        val perMinute = when (resolution) { 480 -> 8.0; 720 -> 16.0; 1080 -> 32.0; else -> 85.0 }
        val multiplier = when (size) {
            QualityRecommendation.Size.SMALL -> 0.5
            QualityRecommendation.Size.MEDIUM -> 1.0
            QualityRecommendation.Size.LARGE -> 2.0
        }
        for (definition in selected) {
            definition.put("minSize", 0)
            definition.put("preferredSize", perMinute * multiplier * 0.7)
            definition.put("maxSize", perMinute * multiplier)
            api.updateDefinition(definition)
        }
        val items = api.items()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            if (item.optInt("qualityProfileId") == id) continue
            item.put("qualityProfileId", id)
            api.updateItem(item)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(service, id).putInt("last_resolution", resolution).putInt("last_size", size.ordinal).apply()
        DiscoverQuality.select(context, service, id)
        return id
    }

    internal fun matches(name: String, resolution: Int): Boolean {
        val value = name.lowercase(Locale.ROOT)
        if (value.contains("remux") || value.contains("raw") || value.contains("br-disk")) return false
        return if (resolution == 480) value.contains("480p") || value == "sdtv" || value == "dvd"
        else value.contains("${resolution}p")
    }
}
