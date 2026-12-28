package com.medram.aurelserver.services

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Ready-made stack presets: Prowlarr indexers, plus Radarr/Sonarr quality profiles with size limits and a few
 * custom formats. The catalogue lives in `assets/stack_presets.json`; a file named `stack_presets.json` in the app's
 * files directory replaces it (so it can be updated without a new release).
 *
 * Size definitions are shared by all profiles. Profiles this class creates are named "<prefix> ..." and re-applying
 * updates those items in place instead of duplicating them.
 */
class StackPresets private constructor() {

    class Indexer {
        @JvmField var id: String = ""
        @JvmField var label: String = ""
        @JvmField var group: String = ""
        @JvmField var note: String = ""
        @JvmField val aliases: MutableList<String> = ArrayList()
        @JvmField var recommended: Boolean = false
        @JvmField var cloudflare: Boolean = false
    }

    class Profile {
        @JvmField var id: String = ""
        @JvmField var name: String = ""
        @JvmField var summary: String = ""
        @JvmField var cutoff: String = ""
        @JvmField val qualities: MutableList<String> = ArrayList()

        /** Qualities that count as equal, the best group last: name -> members. Empty = the service's own order. */
        @JvmField val groups: MutableMap<String, List<String>> = LinkedHashMap()
    }

    class Format {
        @JvmField var key: String = ""
        @JvmField var name: String = ""
        @JvmField var description: String = ""

        /** Score in every chosen profile: -10000 rejects the release, a positive score prefers it. */
        @JvmField var score: Int = 0
        @JvmField var defaultOn: Boolean = false
        @JvmField var specs: JSONArray = JSONArray()
    }

    /** What the user picked in the dialog. */
    class Selection {
        @JvmField val indexerIds: MutableSet<String> = HashSet()
        @JvmField val profileIds: MutableSet<String> = HashSet()
        @JvmField var radarr: Boolean = true
        @JvmField var sonarr: Boolean = true
        @JvmField var sizeLimits: Boolean = true
        @JvmField var upgrades: Boolean = true

        /** Move the titles already in the library onto the app's own profile, so "1080p only" holds for them too ([StrictQuality]). */
        @JvmField var existingTitles: Boolean = true

        /** Add and switch on every chosen search site even when its first test fails (the first-run setup). */
        @JvmField var forceIndexers: Boolean = false

        /** The own profile at 1080p also takes 720p, as the last choice: ranked below, and only after [Wait1080]. */
        @JvmField var fallback720: Boolean = false

        /** True when the app's own "Download quality" profile is created or refreshed by this apply. */
        @JvmField var ownProfile: Boolean = false

        /** The resolution of the app's own profile, and the size level its limits come from. */
        @JvmField var resolution: String = "1080p"
        @JvmField var level: Int = 0

        /** "$app/$res" -> hand-edited {min, preferred, max} MB, overriding what [level] gives. */
        val customSizes: MutableMap<String, DoubleArray> = HashMap()

        /** Profile id per app after a successful [apply], for the caller to activate. */
        @JvmField val appliedIds: MutableMap<String, Int> = HashMap()

        fun encode(): String = JSONObject().apply {
            put("indexers", JSONArray(indexerIds.toList()))
            put("profiles", JSONArray(profileIds.toList()))
            put("filters", JSONArray(filterKeys.toList()))
            put("own", ownProfile); put("resolution", resolution); put("level", level)
            put("radarr", radarr); put("sonarr", sonarr); put("sizes", sizeLimits); put("upgrades", upgrades)
            put("fallback720", fallback720); put("existing", existingTitles)
            put("custom", JSONObject().apply { customSizes.forEach { (k, v) -> put(k, JSONArray(v.toList())) } })
        }.toString()

        fun restore(raw: String) {
            val o = JSONObject(raw)
            fun read(key: String, target: MutableSet<String>) {
                target.clear()
                val a = o.getJSONArray(key)
                for (i in 0 until a.length()) target.add(a.getString(i))
            }
            read("indexers", indexerIds); read("profiles", profileIds); read("filters", filterKeys)
            // "customResolutions" is what builds before 5.0.15 saved: keep the highest of them.
            val legacy = o.optJSONArray("customResolutions")
            resolution = o.optString("resolution", "").ifEmpty {
                (0 until (legacy?.length() ?: 0)).map { legacy!!.getString(it) }
                    .filter { it in RESOLUTIONS }.maxByOrNull { RESOLUTIONS.indexOf(it) } ?: "1080p"
            }
            require(resolution in RESOLUTIONS) { "Unknown resolution" }
            level = o.optInt("level", 0).coerceIn(0, 2)
            ownProfile = o.optBoolean("own", false)
            radarr = o.getBoolean("radarr"); sonarr = o.getBoolean("sonarr")
            sizeLimits = o.getBoolean("sizes"); upgrades = o.optBoolean("upgrades", true)
            fallback720 = o.optBoolean("fallback720", false); existingTitles = o.optBoolean("existing", true)
            customSizes.clear()
            val custom = o.optJSONObject("custom") ?: JSONObject()
            for (k in custom.keys()) {
                val a = custom.getJSONArray(k)
                val v = DoubleArray(3) { a.getDouble(it) }
                require(validSizes(v)) { "Invalid size limits" }
                customSizes[k] = v
            }
        }

        /** Keys of the smart filters (custom formats) to create and score. */
        @JvmField val filterKeys: MutableSet<String> = HashSet()

        val isEmpty: Boolean get() = indexerIds.isEmpty() && profileIds.isEmpty() && !ownProfile
    }

    fun interface Log { fun line(s: String) }

    /** A [Log] that also hears what became of each search site. */
    interface SiteLog : Log { fun site(id: String, ok: Boolean) }

    @JvmField var prefix: String = "Aurel Server"

    /** app ("radarr" / "sonarr") -> resolution ("720p", "1080p", "2160p") -> {min, preferred, max} MB per item. */
    @JvmField val sizes: MutableMap<String, MutableMap<String, DoubleArray>> = HashMap()

    /** app -> typical runtime in minutes, used to turn MB per item into the MB per minute *arr stores. */
    @JvmField val runtime: MutableMap<String, Int> = HashMap()

    @JvmField val indexers: MutableList<Indexer> = ArrayList()
    @JvmField val profiles: MutableList<Profile> = ArrayList()
    @JvmField val formats: MutableList<Format> = ArrayList()

    fun fullName(name: String): String = "$prefix $name"

    /** Sizes for a resolution in MB per item (movie or episode) at the medium level, or null. */
    fun sizeFor(app: String, res: String): DoubleArray? = sizes[app]?.get(res)

    /**
     * The size limits one level of the slider stands for, in MB per item: the curated numbers of [sizeFor] are the
     * middle level, the outer levels scale them. This is the single source of the limits shown, edited and applied.
     */
    fun sizeForLevel(app: String, res: String, level: Int): DoubleArray? {
        val base = sizeFor(app, res) ?: return null
        val factor = when (level.coerceIn(0, 2)) { 0 -> 0.6; 1 -> 1.0; else -> 1.8 }
        return DoubleArray(3) { round2(base[it] * factor) }
    }

    /** What [app] will be given for [res]: a hand-edited override, else the level, else the curated numbers. */
    fun effectiveSize(app: String, res: String, sel: Selection): DoubleArray? =
        sel.customSizes["$app/$res"] ?: sizeForLevel(app, res, sel.level) ?: sizeFor(app, res)

    // ------------------------------------------------------------------ apply

    /** Blocking: run it on a worker thread. Progress goes to [log]. Returns true when nothing failed. */
    fun apply(ctx: Context, sel: Selection, log: Log): Boolean {
        require(sel.customSizes.values.all { validSizes(it) }) { "Invalid size limits" }
        var ok = true
        sel.appliedIds.clear()
        if (sel.indexerIds.isNotEmpty()) ok = applyIndexers(ctx, sel, log) && ok
        if (sel.profileIds.isNotEmpty() || sel.ownProfile) {
            if (sel.radarr) ok = applyQuality(radarrAdapter(ctx), "radarr", sel, log) && ok
            if (sel.sonarr) ok = applyQuality(sonarrAdapter(ctx), "sonarr", sel, log) && ok
        }
        if (ok) {
            val key = if (sel.profileIds.isEmpty() && !sel.ownProfile) "last_indexers" else "last_selection"
            ctx.getSharedPreferences(PREFS, 0).edit().putString(key, sel.encode()).apply()
        }
        return ok
    }

    // ---- indexers

    private fun keys(ix: Indexer): List<String> = listOf(ix.id.lowercase(Locale.ROOT), ix.label.lowercase(Locale.ROOT)) + ix.aliases

    /** What Prowlarr has, by definition and by name. */
    private fun existing(api: ProwlarrApi): Map<String, JSONObject> {
        val have = HashMap<String, JSONObject>()
        val cur = api.indexers()
        for (i in 0 until cur.length()) {
            val o = cur.optJSONObject(i) ?: continue
            have[o.optString("definitionName", "").lowercase(Locale.ROOT)] = o
            have[o.optString("name", "").lowercase(Locale.ROOT)] = o
        }
        return have
    }

    /** The ids of the ready-made sites Prowlarr already has. Blocking; throws when Prowlarr does not run. */
    fun sitesInUse(ctx: Context): Set<String> {
        val have = existing(ProwlarrApi.get(ctx))
        return indexers.filter { ix -> keys(ix).any { it in have } }.mapTo(HashSet()) { it.id }
    }

    private fun applyIndexers(ctx: Context, sel: Selection, log: Log): Boolean {
        log.line("Prowlarr: indexers")
        val api: ProwlarrApi
        try {
            api = ProwlarrApi.get(ctx)
        } catch (t: Throwable) {
            log.line("  ✖ Prowlarr is not available: " + t.message)
            return false
        }
        var ok = true
        try {
            val schema = HashMap<String, JSONObject>()
            val sch = api.indexerSchema()
            for (i in 0 until sch.length()) {
                val d = sch.optJSONObject(i) ?: continue
                val key = d.optString("definitionName", "").lowercase(Locale.ROOT)
                if (key.isNotEmpty() && !schema.containsKey(key)) schema[key] = d
                val nm = d.optString("name", "").lowercase(Locale.ROOT)
                if (nm.isNotEmpty() && !schema.containsKey(nm)) schema[nm] = d
            }
            val have = existing(api)
            val sites = log as? SiteLog
            var appProfileId = 1
            try {
                val aps = api.appProfiles()
                if (aps.length() > 0) appProfileId = aps.getJSONObject(0).optInt("id", 1)
                for (i in 0 until aps.length()) {
                    val a = aps.getJSONObject(i)
                    if ("standard".equals(a.optString("name"), ignoreCase = true)) { appProfileId = a.optInt("id", appProfileId); break }
                }
            } catch (ignored: Throwable) {
                // keep the default id
            }
            var added = 0
            var cfTag = -1
            for (ix in indexers) {
                if (!sel.indexerIds.contains(ix.id)) continue
                val keys = keys(ix)
                val existing = keys.firstNotNullOfOrNull { have[it] }
                val def = keys.firstNotNullOfOrNull { schema[it] }
                if (existing != null) {
                    if (sel.forceIndexers && !existing.optBoolean("enable", true)) {
                        try {
                            api.updateIndexer(JSONObject(existing.toString()).put("enable", true), true)
                            log.line("  ✔ ${ix.label}: switched on")
                        } catch (t: Throwable) {
                            log.line("  • ${ix.label}: could not switch it on: ${t.message}")
                        }
                    } else log.line("  • ${ix.label}: already added")
                    sites?.site(ix.id, true)
                    continue
                }
                if (def == null) {
                    log.line("  • ${ix.label}: not available in this Prowlarr version, skipped")
                    sites?.site(ix.id, false)
                    continue
                }
                try {
                    val body = JSONObject(def.toString())
                    body.put("name", ix.label)
                    body.put("enable", true)
                    body.put("appProfileId", appProfileId)
                    body.put("priority", 25)
                    val tags = JSONArray()
                    if (ix.cloudflare) {
                        if (cfTag < 0) cfTag = cloudflareTag(api)
                        if (cfTag > 0) tags.put(cfTag)
                    }
                    body.put("tags", tags)
                    body.remove("id")
                    // Without forceSave Prowlarr tests the indexer first and refuses it when the test fails.
                    api.addIndexer(body, sel.forceIndexers)
                    added++
                    sites?.site(ix.id, true)
                    log.line("  ✔ ${ix.label}: added" + (if (sel.forceIndexers) "" else " and tested") + (if (ix.cloudflare && cfTag > 0) " (Cloudflare solver on)" else ""))
                } catch (t: Throwable) {
                    ok = false
                    sites?.site(ix.id, false)
                    var msg = t.message.toString()
                    if (msg.length > 160) msg = msg.substring(0, 160) + "…"
                    log.line("  ✖ ${ix.label}: $msg — skipped")
                }
            }
            if (added > 0) {
                try {
                    api.simpleCommand("ApplicationIndexerSync")
                    log.line("  ✔ Indexers are being pushed to Radarr and Sonarr")
                } catch (t: Throwable) {
                    log.line("  • Could not trigger the push; tap Link now in Settings > Account & linking to finish")
                }
            }
        } catch (t: Throwable) {
            ok = false
            log.line("  ✖ " + t.message)
        }
        return ok
    }

    // ---- Radarr / Sonarr

    internal interface Arr : Rest {
        fun label(): String
        fun schema(): JSONObject
        fun profiles(): JSONArray
        fun addProfile(p: JSONObject): JSONObject
        fun updateProfile(p: JSONObject)
        fun defs(): JSONArray
        fun updateDef(d: JSONObject)
        fun formats(): JSONArray
        fun addFormat(f: JSONObject): JSONObject
        fun updateFormat(f: JSONObject)
    }

    private fun radarrAdapter(ctx: Context): Arr {
        val a = try { RadarrApi.get(ctx) } catch (t: Throwable) { return failed("Radarr", t) }
        return object : Arr {
            override fun label() = "Radarr"
            override fun schema() = a.qualityProfileSchema()
            override fun profiles() = a.qualityProfiles()
            override fun addProfile(p: JSONObject) = a.addQualityProfile(p)
            override fun updateProfile(p: JSONObject) = a.updateQualityProfile(p)
            override fun defs() = a.qualityDefinitions()
            override fun updateDef(d: JSONObject) = a.updateQualityDefinition(d)
            override fun formats() = a.customFormats()
            override fun addFormat(f: JSONObject) = a.addCustomFormat(f)
            override fun updateFormat(f: JSONObject) = a.updateCustomFormat(f)
            override fun call(method: String, path: String, body: String?) = a.call(method, path, body)
        }
    }

    private fun sonarrAdapter(ctx: Context): Arr {
        val a = try { SonarrApi.get(ctx) } catch (t: Throwable) { return failed("Sonarr", t) }
        return object : Arr {
            override fun label() = "Sonarr"
            override fun schema() = a.qualityProfileSchema()
            override fun profiles() = a.qualityProfiles()
            override fun addProfile(p: JSONObject) = a.addQualityProfile(p)
            override fun updateProfile(p: JSONObject) = a.updateQualityProfile(p)
            override fun defs() = a.qualityDefinitions()
            override fun updateDef(d: JSONObject) = a.updateQualityDefinition(d)
            override fun formats() = a.customFormats()
            override fun addFormat(f: JSONObject) = a.addCustomFormat(f)
            override fun updateFormat(f: JSONObject) = a.updateCustomFormat(f)
            override fun call(method: String, path: String, body: String?) = a.call(method, path, body)
        }
    }

    /** An Arr whose every call fails with the original reason (service not installed or not running). */
    private fun failed(label: String, why: Throwable): Arr = object : Arr {
        private fun no(): Nothing = throw Exception(why.message)
        override fun label() = label
        override fun schema(): JSONObject = no()
        override fun profiles(): JSONArray = no()
        override fun addProfile(p: JSONObject): JSONObject = no()
        override fun updateProfile(p: JSONObject) = no()
        override fun defs(): JSONArray = no()
        override fun updateDef(d: JSONObject) = no()
        override fun formats(): JSONArray = no()
        override fun addFormat(f: JSONObject): JSONObject = no()
        override fun updateFormat(f: JSONObject) = no()
        override fun call(method: String, path: String, body: String?): String = no()
    }

    private fun isNotFound(t: Throwable): Boolean = t.message.toString().contains("HTTP 404")

    /**
     * The one profile the app manages itself: every web, HDTV and Blu-ray quality of the chosen resolution, with
     * Blu-ray as the cutoff. Remux and raw disc releases stay out of it; they are far larger than the size limits.
     * With [fallback720] a 1080p profile also allows the 720p qualities, as the last choice: each resolution is one group,
     * 1080p above 720p (Sonarr's own order has 720p from the web above 1080p from television).
     */
    fun ownProfile(resolution: String, fallback720: Boolean = false): Profile {
        require(resolution in RESOLUTIONS) { "Unknown resolution $resolution" }
        return Profile().apply {
            id = OWN_PROFILE
            name = OWN_PROFILE_NAME
            if (fallback720 && resolution == "1080p") groups.putAll(LAST_720)
            qualities.addAll(groups.values.flatten().ifEmpty { of(resolution) })
            cutoff = "Bluray-$resolution"
        }
    }

    /**
     * Phones set up before 5.6.01: makes 720p the last choice in the app's own profile [id] as it is now, and has its titles
     * wait for 1080p. A profile without both resolutions, or one the user added others to, stays as it is.
     */
    fun put720Last(ctx: Context, app: String, id: Int) = put720Last(if (app == "radarr") radarrAdapter(ctx) else sonarrAdapter(ctx), app, id)

    internal fun put720Last(arr: Arr, app: String, id: Int) {
        val profile = arr.profiles().rows().firstOrNull { it.optInt("id") == id && it.optString("name") == fullName(OWN_PROFILE_NAME) } ?: return
        val items = profile.getJSONArray("items")
        val allowed = items.rows().filter { it.optBoolean("allowed") }.flatMap { it.optJSONArray("items").rows().ifEmpty { listOf(it) } }
            .mapNotNull { it.optJSONObject("quality")?.optString("name") }
        val groups = LAST_720.mapValues { (_, names) -> names.filter { it in allowed } }
        if (groups.values.any { it.isEmpty() } || groups.values.flatten().size != allowed.size) return
        val sorted = regroup(items, groups)
        val best = sorted.rows().last { it.optBoolean("allowed") }
        arr.updateProfile(profile.put("items", sorted).put("cutoff", best.optJSONObject("quality")?.getInt("id") ?: best.getInt("id")))
        Wait1080.set(arr, app, id, true)
    }

    internal fun applyQuality(arr: Arr, app: String, sel: Selection, log: Log): Boolean {
        log.line(arr.label() + ": quality profiles")
        var ok = true
        try {
            arr.profiles() // fails fast (with a readable reason) when the service is down
        } catch (t: Throwable) {
            log.line("  ✖ ${arr.label()} is not available: ${t.message}")
            return false
        }

        val chosen = profiles.filter { sel.profileIds.contains(it.id) }.toMutableList()
        if (sel.ownProfile) chosen.add(ownProfile(sel.resolution, sel.fallback720))

        // 1. custom formats: the smart filters the user picked
        val formatIds = HashMap<String, Int>()
        val scores = HashMap<String, Int>()
        for (f in formats) if (sel.filterKeys.contains(f.key)) scores[f.key] = f.score
        val need = scores.keys
        if (need.isNotEmpty()) {
            try {
                val existing = HashMap<String, Int>()
                val cur = arr.formats()
                for (i in 0 until cur.length()) {
                    val o = cur.optJSONObject(i)
                    if (o != null) existing[o.optString("name")] = o.optInt("id")
                }
                for (f in formats) {
                    if (!need.contains(f.key)) continue
                    try {
                        val body = formatBody(f)
                        val id = existing[body.getString("name")]
                        if (id != null) {
                            body.put("id", id)
                            arr.updateFormat(body)
                            formatIds[f.key] = id
                        } else {
                            formatIds[f.key] = arr.addFormat(body).getInt("id")
                        }
                        log.line("  ✔ Filter: ${f.name}")
                    } catch (t: Throwable) {
                        ok = false
                        log.line("  ✖ Filter ${f.name}: ${t.message}")
                    }
                }
            } catch (t: Throwable) {
                if (isNotFound(t)) log.line("  • This ${arr.label()} version has no custom formats; filters skipped")
                else { ok = false; log.line("  ✖ Filters: ${t.message}") }
            }
        }

        // 2. size limits (global per quality in *arr)
        if (sel.sizeLimits) {
            try {
                // One rule per resolution for every quality of that resolution (web, HDTV, Blu-ray ...), so the
                // profiles never fight over a shared quality. Remux and raw disc qualities are left alone.
                val minutes = maxOf(1, runtime[app] ?: 60).toDouble()
                val resolutions = chosen.flatMap { it.qualities }.map { resolutionOf(it) }.toSet()
                val defs = arr.defs()
                var changed = 0
                for (i in 0 until defs.length()) {
                    val d = defs.optJSONObject(i) ?: continue
                    val qn = d.optJSONObject("quality")?.optString("name") ?: ""
                    val lower = qn.lowercase(Locale.ROOT)
                    if (lower.contains("remux") || lower.contains("raw") || lower.contains("br-disk")) continue
                    val res = resolutionOf(qn)
                    if (res !in resolutions) continue
                    val s = effectiveSize(app, res, sel) ?: continue
                    d.put("minSize", round2(s[0] / minutes))
                    d.put("preferredSize", round2(s[1] / minutes))
                    d.put("maxSize", round2(s[2] / minutes))
                    arr.updateDef(d)
                    changed++
                }
                val sum = RESOLUTIONS.filter { it in resolutions }
                    .mapNotNull { res -> effectiveSize(app, res, sel)?.let { "$res ${human(it[0])}–${human(it[2])}" } }.joinToString(", ")
                log.line("  ✔ Size limits set for $changed qualities ($sum" + (if (app == "radarr") " for a ${minutes.toInt()} min movie)" else " for a ${minutes.toInt()} min episode)"))
            } catch (t: Throwable) {
                ok = false
                log.line("  ✖ Size limits: ${t.message}")
            }
        }

        // 3. profiles (the schema is read after the formats exist, so it lists them)
        try {
            val existing = HashMap<String, Int>()
            val cur = arr.profiles()
            for (i in 0 until cur.length()) {
                val o = cur.optJSONObject(i)
                if (o != null) existing[o.optString("name")] = o.optInt("id")
            }
            for (p in chosen) {
                try {
                    val body = profileBody(arr.schema(), p, formatIds, scores)
                    body.put("upgradeAllowed", sel.upgrades)
                    val name = fullName(p.name)
                    body.put("name", name)
                    val id = existing[name]
                    val saved = if (id != null) {
                        body.put("id", id)
                        arr.updateProfile(body)
                        log.line("  ✔ $name: updated")
                        id
                    } else {
                        val made = arr.addProfile(body).optInt("id", 0)
                        log.line("  ✔ $name: created")
                        made
                    }
                    if (p.id == OWN_PROFILE && saved > 0) {
                        sel.appliedIds[app] = saved
                        Wait1080.set(arr, app, saved, p.groups.isNotEmpty())
                        if (p.groups.isNotEmpty()) log.line("  ✔ A new 720p release waits ${Wait1080.HOURS} hours for 1080p")
                    }
                } catch (t: Throwable) {
                    ok = false
                    log.line("  ✖ ${fullName(p.name)}: ${t.message}")
                }
            }
        } catch (t: Throwable) {
            ok = false
            log.line("  ✖ " + t.message)
        }
        return ok
    }

    companion object {
        @JvmStatic fun validSizes(v: DoubleArray): Boolean = v.size == 3 &&
            v.all { it.isFinite() && it >= 0 && it <= 1048576 } && v[2] > 0 && v[0] <= v[1] && v[1] <= v[2]

        fun lastSelection(ctx: Context, indexers: Boolean = false): String? {
            val prefs = ctx.getSharedPreferences(PREFS, 0)
            val saved = prefs.getString("last_selection", null)
            return if (indexers) prefs.getString("last_indexers", saved) else saved
        }

        const val OVERRIDE_FILE = "stack_presets.json"
        private const val PREFS = "stack_presets"

        /** Id and name of the profile the app manages; the name is what Radarr / Sonarr show, after the prefix. */
        const val OWN_PROFILE = "own"
        const val OWN_PROFILE_NAME = "Download quality"

        @JvmField
        val RESOLUTIONS: Array<String> = arrayOf("720p", "1080p", "2160p")

        private fun of(resolution: String) = listOf("WEBDL", "WEBRip", "HDTV", "Bluray").map { "$it-$resolution" }

        /** 1080p with 720p as the last choice: the two groups of the profile, the best last. */
        private val LAST_720 = listOf("720p", "1080p").associateWith(::of)

        // ------------------------------------------------------------------ loading

        @JvmStatic
        @Throws(Exception::class)
        fun load(ctx: Context): StackPresets {
            val own = File(ctx.filesDir, OVERRIDE_FILE)
            if (own.isFile && own.length() in 1 until 512 * 1024) runCatching { return parse(JSONObject(own.readText())) }   // unusable: the bundled copy
            return parse(JSONObject(ctx.assets.open(OVERRIDE_FILE).use { String(it.readBytes(), Charsets.UTF_8) }))
        }

        @JvmStatic
        @Throws(Exception::class)
        fun parse(root: JSONObject): StackPresets {
            val p = StackPresets()
            p.prefix = root.optString("namePrefix", "Aurel Server")
            root.optJSONArray("indexers")?.let { ix ->
                for (i in 0 until ix.length()) {
                    val o = ix.getJSONObject(i)
                    val d = Indexer()
                    d.id = o.getString("id")
                    d.label = o.optString("label", d.id)
                    d.group = o.optString("group", "general")
                    d.note = o.optString("note", "")
                    d.recommended = o.optBoolean("recommended", false)
                    d.cloudflare = o.optBoolean("cloudflare", false)
                    o.optJSONArray("aliases")?.let { al ->
                        for (j in 0 until al.length()) d.aliases.add(al.getString(j).lowercase(Locale.ROOT))
                    }
                    p.indexers.add(d)
                }
            }
            root.optJSONArray("qualityProfiles")?.let { qp ->
                for (i in 0 until qp.length()) {
                    val o = qp.getJSONObject(i)
                    val d = Profile()
                    d.id = o.getString("id")
                    d.name = o.getString("name")
                    d.summary = o.optString("summary", "")
                    d.cutoff = o.optString("cutoff", "")
                    val q = o.getJSONArray("qualities")
                    for (j in 0 until q.length()) d.qualities.add(q.getString(j))
                    p.profiles.add(d)
                }
            }
            root.optJSONObject("sizes")?.let { sz ->
                val rt = sz.optJSONObject("runtimeMinutes")
                for (app in arrayOf("radarr", "sonarr")) {
                    val dflt = if (app == "radarr") 120 else 45
                    p.runtime[app] = rt?.optInt(app, dflt) ?: dflt
                    val a = sz.optJSONObject(app) ?: continue
                    val m = LinkedHashMap<String, DoubleArray>()
                    for (res in RESOLUTIONS) {
                        val r = a.optJSONObject(res)
                        if (r != null) m[res] = doubleArrayOf(r.optDouble("min", 0.0), r.optDouble("preferred", 0.0), r.optDouble("max", 0.0))
                    }
                    p.sizes[app] = m
                }
            }
            root.optJSONArray("customFormats")?.let { cf ->
                for (i in 0 until cf.length()) {
                    val o = cf.getJSONObject(i)
                    val f = Format()
                    f.key = o.getString("key")
                    f.name = o.getString("name")
                    f.description = o.optString("description", "")
                    f.score = o.optInt("score", 0)
                    f.defaultOn = o.optBoolean("default", false)
                    f.specs = o.getJSONArray("specs")
                    p.formats.add(f)
                }
            }
            return p
        }

        /** "720p" / "1080p" / "2160p" for a quality name such as "WEBDL-1080p", or "" when it has no resolution. */
        @JvmStatic
        fun resolutionOf(qualityName: String?): String {
            val q = qualityName?.lowercase(Locale.ROOT) ?: ""
            for (r in RESOLUTIONS) if (q.contains(r)) return r
            return ""
        }

        /** Human size: "700 MB", "1.5 GB". */
        @JvmStatic
        fun human(mb: Double): String {
            if (mb >= 1000) {
                val gb = mb / 1024.0
                return (if (gb == Math.floor(gb)) gb.toInt().toString() else String.format(Locale.US, "%.1f", gb)) + " GB"
            }
            return Math.round(mb).toInt().toString() + " MB"
        }

        /**
         * Id of Prowlarr's "flaresolverr" tag (created when missing). Indexers carrying it go through the built-in
         * Cloudflare solver proxy that SYNC STACK registers in Prowlarr. Returns 0 when it cannot be had.
         */
        private fun cloudflareTag(api: ProwlarrApi): Int = try {
            val tags = api.tags()
            var found = -1
            for (i in 0 until tags.length()) {
                val t = tags.optJSONObject(i)
                if (t != null && "flaresolverr".equals(t.optString("label"), ignoreCase = true)) { found = t.optInt("id"); break }
            }
            if (found >= 0) found else api.createTag("flaresolverr").optInt("id", 0)
        } catch (t: Throwable) {
            0
        }

        private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

        @Throws(Exception::class)
        private fun formatBody(f: Format): JSONObject {
            val b = JSONObject()
            b.put("name", f.name)
            b.put("includeCustomFormatWhenRenaming", false)
            val specs = JSONArray()
            for (i in 0 until f.specs.length()) {
                val s = f.specs.getJSONObject(i)
                val spec = JSONObject()
                spec.put("name", s.optString("name", f.name))
                spec.put("implementation", s.optString("implementation", "ReleaseTitleSpecification"))
                spec.put("negate", s.optBoolean("negate", false))
                spec.put("required", s.optBoolean("required", true))
                spec.put("fields", JSONArray().put(JSONObject().put("name", "value").put("value", s.getString("regex"))))
                specs.put(spec)
            }
            b.put("specifications", specs)
            return b
        }

        /**
         * The [items] of a quality profile with each of [groups] as one allowed entry, one after the other where the first
         * of their members was. A group of the service loses the members taken from it; one member alone is no group.
         */
        internal fun regroup(items: JSONArray, groups: Map<String, List<String>>): JSONArray {
            val wanted = groups.values.flatten()
            val taken = HashMap<String, JSONObject>()
            val out = ArrayList<JSONObject>()
            var place = -1
            var lastId = 1000
            fun take(entry: JSONObject): Boolean {
                val name = entry.optJSONObject("quality")?.optString("name") ?: return false
                if (name !in wanted) return false
                if (place < 0) place = out.size
                taken[name] = entry.put("allowed", true)
                return true
            }
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val members = item.optJSONArray("items").rows()
                if (members.isEmpty()) { if (!take(item)) out.add(item); continue }
                val left = members.filterNot(::take)
                if (left.size == 1) out.add(left[0].put("allowed", item.optBoolean("allowed")))
                else if (left.isNotEmpty()) {
                    lastId = maxOf(lastId, item.optInt("id"))
                    out.add(item.put("items", JSONArray(left)))
                }
            }
            val made = groups.mapNotNull { (name, names) ->
                val members = names.mapNotNull { taken[it] }
                if (members.size < 2) members.firstOrNull()
                else JSONObject().put("id", ++lastId).put("name", name).put("allowed", true).put("items", JSONArray(members))
            }
            if (made.isNotEmpty()) out.addAll(place, made)
            return JSONArray(out)
        }

        /** Builds a profile from the service's own template: allowed qualities, cutoff and custom format scores. */
        @JvmStatic
        @Throws(Exception::class)
        fun profileBody(schema: JSONObject, p: Profile, formatIds: Map<String, Int>, scores: Map<String, Int>): JSONObject {
            val b = JSONObject(schema.toString())
            b.remove("id")
            b.put("upgradeAllowed", true)

            val allowedNames = HashSet(p.qualities)
            if (p.groups.isNotEmpty()) b.put("items", regroup(b.getJSONArray("items"), p.groups))
            val items = b.getJSONArray("items")
            var lastAllowedId = -1
            var cutoffId = -1
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val kids = it.optJSONArray("items")
                val isGroup = kids != null && kids.length() > 0
                if (!isGroup) {
                    val q = it.optJSONObject("quality")
                    val qn = q?.optString("name") ?: ""
                    val allow = allowedNames.contains(qn)
                    it.put("allowed", allow)
                    if (allow) {
                        lastAllowedId = q!!.optInt("id")
                        if (qn == p.cutoff) cutoffId = q.optInt("id")
                    }
                } else {
                    var any = false
                    var isCutoff = false
                    for (j in 0 until kids!!.length()) {
                        val qn = kids.getJSONObject(j).optJSONObject("quality")?.optString("name") ?: ""
                        if (allowedNames.contains(qn)) any = true
                        if (qn == p.cutoff) isCutoff = true
                    }
                    for (j in 0 until kids.length()) kids.getJSONObject(j).put("allowed", any)
                    it.put("allowed", any)
                    if (any) {
                        lastAllowedId = it.optInt("id")
                        if (isCutoff) cutoffId = it.optInt("id")
                    }
                }
            }
            if (lastAllowedId < 0) throw Exception("none of the preset qualities exist in this version")
            b.put("cutoff", if (cutoffId >= 0) cutoffId else lastAllowedId)

            val fi = b.optJSONArray("formatItems")
            if (fi != null) {
                val byId = HashMap<Int, Int>()
                for ((key, score) in scores) formatIds[key]?.let { byId[it] = score }
                for (i in 0 until fi.length()) {
                    val f = fi.getJSONObject(i)
                    f.put("score", byId[f.optInt("format")] ?: 0)
                }
                b.put("minFormatScore", 0)
                b.put("cutoffFormatScore", 0)
            }
            return b
        }
    }
}
