package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.discover.DiscoverQuality
import org.json.JSONArray
import java.util.Locale

/**
 * Download quality, in one place: the app keeps a single profile per service (Radarr, Sonarr) built from a
 * resolution and a size level, and makes it the profile new titles are added with. [StackPresets] does the writing
 * (custom formats, size limits, the profile itself); this object decides what to ask it for, remembers the choice
 * per service and activates the result.
 *
 * Titles already in the library follow the choice too unless the user turned that off ([StrictQuality]).
 */
object DownloadQuality {
    private const val PREFS = "download_quality"
    private const val LAST_720 = "_720_last"

    /** What the screen shows as applied for one service. */
    data class Choice(val resolution: String, val level: Int)

    /** The resolution and level last applied to [service], or null when another profile became the active one. */
    fun lastChoice(context: Context, service: String): Choice? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = ownProfile(context, service)
        if (id <= 0 || id != DiscoverQuality.selected(context, service)) return null
        // 5.0.15-beta.2 stored the resolution as a number (720) and the size as "_size"; beta.3 stores "720p" and "_level".
        val raw = prefs.all["${service}_resolution"]
        val resolution = when (raw) {
            is String -> raw
            is Int -> "${raw}p"
            else -> return null
        }
        if (resolution !in StackPresets.RESOLUTIONS) return null
        val level = (prefs.all["${service}_level"] as? Int) ?: (prefs.all["${service}_size"] as? Int) ?: 0
        return Choice(resolution, level.coerceIn(0, 2))
    }

    /** Resolves the active profile against [profiles], for the places that add a title (Discover, Trakt). */
    fun selectedId(context: Context, service: String, profiles: JSONArray): Int? {
        val id = DiscoverQuality.selected(context, service)
        return if (id > 0) DiscoverQuality.resolve(profiles, id) else null
    }

    /**
     * Applies [selection] to the services it names and makes the app's own profile the active one for each.
     * Blocking: call it from a worker thread. Returns true when nothing failed.
     */
    fun apply(context: Context, presets: StackPresets, selection: StackPresets.Selection, log: StackPresets.Log): Boolean {
        val ok = presets.apply(context, selection, log)
        activate(context, selection)
        return ok
    }

    /** Makes the profile each service reported the active one and remembers the choice behind it. */
    internal fun activate(context: Context, selection: StackPresets.Selection) {
        if (!selection.ownProfile) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for ((service, id) in selection.appliedIds) {
            DiscoverQuality.select(context, service, id)
            prefs.putInt(service, id).putString("${service}_resolution", selection.resolution)
                .putInt("${service}_level", selection.level).putBoolean("$service$LAST_720", true)
                .putBoolean(StrictQuality.KEY, selection.existingTitles)
        }
        prefs.apply()
    }

    /** The app's own profile of [service], 0 before the first apply. */
    fun ownProfile(context: Context, service: String): Int = (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all[service] as? Int) ?: 0

    /**
     * 720p only when there is no 1080p: once for a profile applied before 5.6.01, which had no such order yet, then the last
     * look before a waiting 720p release is taken ([Wait1080]). Blocking; the service must run.
     */
    fun keep720Last(context: Context, service: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = ownProfile(context, service)
        if (id <= 0) return
        if (!prefs.getBoolean("$service$LAST_720", false)) {
            StackPresets.load(context).put720Last(context, service, id)
            prefs.edit().putBoolean("$service$LAST_720", true).apply()
        }
        Wait1080.lastLook(if (service == "radarr") RadarrApi.get(context) else SonarrApi.get(context), service, id)
    }

    /** A selection that applies one resolution and level to the named services, nothing else. */
    fun selectionFor(presets: StackPresets, resolution: String, level: Int, radarr: Boolean, sonarr: Boolean): StackPresets.Selection =
        StackPresets.Selection().apply {
            indexerIds.clear()
            profileIds.clear()
            ownProfile = true
            this.resolution = resolution
            this.level = level
            this.radarr = radarr
            this.sonarr = sonarr
            for (format in presets.formats) if (format.defaultOn) filterKeys.add(format.key)
        }

    /**
     * Called for a service installed during a first setup that restored no backup: gives it the app's profile at the
     * smallest size, unless the user already chose something or the library is not empty. Each service is judged by its
     * own profiles: a flag shared by both made Radarr's turn stop Sonarr's.
     */
    @Synchronized
    fun applyForFreshInstall(context: Context, service: String): Boolean {
        if (DiscoverQuality.selected(context, service) > 0) return false
        val presets = StackPresets.load(context)
        val profiles: JSONArray
        val titles: JSONArray
        if (service == "radarr") {
            val api = RadarrApi.get(context)
            profiles = api.qualityProfiles(); titles = api.movies()
        } else {
            require(service == "sonarr")
            val api = SonarrApi.get(context)
            profiles = api.qualityProfiles(); titles = api.series()
        }
        if (!isUntouched(profiles, titles)) return false
        val selection = freshSelection(presets, QualityRecommendation.forDevice(context).resolution, service)
        return apply(context, presets, selection, StackPresets.Log { })
    }

    private val SERVICE_DEFAULTS = setOf("any", "sd", "hd-720p", "hd-1080p", "ultra-hd", "hd-720p/1080p", "hd - 720p/1080p",
        "hd-1080p/720p", "hd - 720p", "hd - 1080p", "ultra hd", "remux + web 1080p", "remux + web 2160p", "web-1080p", "web-2160p")

    /** An empty library and only the profiles the service came with: nobody chose anything in it yet. */
    internal fun isUntouched(profiles: JSONArray, titles: JSONArray): Boolean = titles.length() == 0 &&
        (0 until profiles.length()).all { profiles.getJSONObject(it).optString("name").lowercase(Locale.ROOT) in SERVICE_DEFAULTS }

    /**
     * A new install's quality: the smallest size, 1080p when the screen shows 1080p (720p only when no 1080p release
     * came), else 720p. Never 4K: the phone's storage is limited. No upgrades, so nothing is downloaded twice.
     */
    fun freshSelection(presets: StackPresets, deviceResolution: String, service: String): StackPresets.Selection =
        selectionFor(presets, if (deviceResolution == "720p") "720p" else "1080p", 0, service == "radarr", service == "sonarr").apply {
            fallback720 = resolution == "1080p"
            upgrades = false
        }

    /** The nearest resolution the presets know; standard definition follows 720p. */
    fun resolutionName(pixels: Int): String = when {
        pixels >= 2160 -> "2160p"
        pixels >= 1080 -> "1080p"
        else -> "720p"
    }
}
