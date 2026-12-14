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
        fun assign(ids: List<Int>, profile: Int)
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
                override fun assign(ids: List<Int>, profile: Int) = api.assignQuality(ids, profile)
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
                override fun assign(ids: List<Int>, profile: Int) = api.assignQuality(ids, profile)
            }
        }
    }

    fun lastChoice(context: Context, service: String): QualityRecommendation.Choice? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getInt(service, 0)
        if (id <= 0 || id != DiscoverQuality.selected(context, service)) return null
        val resolution = prefs.getInt("${service}_resolution", 0)
        val size = QualityRecommendation.Size.entries.getOrNull(prefs.getInt("${service}_size", -1)) ?: return null
        return if (resolution in listOf(480, 720, 1080, 2160)) QualityRecommendation.Choice(resolution, size) else null
    }

    fun selectedId(context: Context, service: String, profiles: JSONArray): Int? {
        val id = DiscoverQuality.selected(context, service)
        return if (id > 0) DiscoverQuality.resolve(profiles, id) else null
    }

    /** Called for services installed during an unrestored first setup. */
    @Synchronized
    fun applyForFreshInstall(context: Context, service: String): Boolean {
        if (DiscoverQuality.selected(context, service) > 0 || StackPresets.wasApplied(context)) return false
        val api = gateway(context, service)
        val profiles = api.profiles()
        if (api.items().length() != 0) return false
        val knownDefaults = setOf("any", "sd", "hd-720p", "hd-1080p", "ultra-hd", "hd-720p/1080p", "hd - 720p/1080p", "hd-1080p/720p", "hd - 720p", "hd - 1080p", "ultra hd",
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

    @Synchronized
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
        val existing = allProfiles.firstOrNull {
            savedId > 0 && it.optInt("id") == savedId &&
                it.optString("name").matches(Regex("${Regex.escape(baseName)}( [0-9]+)?"))
        }
        var name = existing?.optString("name") ?: baseName
        var suffix = 2
        val names = allProfiles.map { it.optString("name") }.toSet()
        if (existing == null) {
            while (name in names) name = "$baseName ${suffix++}"
        }
        body.put("name", name)
        val items = api.items()
        val previous = (0 until items.length()).associate { index ->
            val item = items.getJSONObject(index)
            item.getInt("id") to item.getInt("qualityProfileId")
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = existing?.getInt("id") ?: api.create(body).getInt("id").also {
            require(it > 0)
            prefs.edit().putInt("${service}_owned", it).apply()
        }
        val maximum = maxPerMinute(resolution, size)
        val targets = previous.filterValues { it != id }
        val changed = mutableListOf<JSONObject>()
        var assigning = false
        var updating = false
        try {
            for (definition in selected) {
                val next = JSONObject(definition.toString())
                    .put("minSize", 0).put("preferredSize", maximum * 0.7).put("maxSize", maximum)
                changed.add(definition)
                api.updateDefinition(next)
            }
            if (existing != null) {
                updating = true
                api.update(body.put("id", id))
            }
            if (targets.isNotEmpty()) {
                assigning = true
                api.assign(targets.keys.toList(), id)
                val verified = api.items()
                val assigned = (0 until verified.length()).map { verified.getJSONObject(it) }
                    .filter { it.optInt("qualityProfileId") == id }.map { it.getInt("id") }.toSet()
                check(assigned.containsAll(targets.keys)) { "Profile assignment was incomplete" }
            }
        } catch (failure: Exception) {
            // A timeout can occur after a write. Restore only the profile field on affected titles.
            fun restore(action: () -> Unit) {
                try { action() } catch (error: Exception) { failure.addSuppressed(error) }
            }
            if (assigning) targets.keys.groupBy { targets.getValue(it) }.forEach { (old, ids) ->
                restore { api.assign(ids, old) }
            }
            if (updating && existing != null) restore { api.update(existing) }
            changed.asReversed().forEach { original -> restore { api.updateDefinition(original) } }
            throw failure
        }
        prefs.edit().putInt(service, id).putInt("${service}_resolution", resolution)
            .putInt("${service}_size", size.ordinal).apply()
        DiscoverQuality.select(context, service, id)
        return id
    }

    internal fun maxPerMinute(resolution: Int, size: QualityRecommendation.Size): Double {
        val perMinute = when (resolution) { 480 -> 8.0; 720 -> 16.0; 1080 -> 32.0; else -> 85.0 }
        val multiplier = when (size) {
            QualityRecommendation.Size.SMALL -> 0.5
            QualityRecommendation.Size.MEDIUM -> 1.0
            QualityRecommendation.Size.LARGE -> 2.0
        }
        return perMinute * multiplier
    }

    internal fun matches(name: String, resolution: Int): Boolean {
        val value = name.lowercase(Locale.ROOT)
        if (value.contains("remux") || value.contains("raw") || value.contains("br-disk")) return false
        return if (resolution == 480) value.contains("480p") || value == "sdtv" || value == "dvd"
        else value.contains("${resolution}p")
    }
}
