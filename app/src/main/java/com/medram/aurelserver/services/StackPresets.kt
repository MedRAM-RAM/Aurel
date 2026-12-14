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
        val customResolutions: MutableSet<String> = mutableSetOf("720p", "1080p")
        val customSizes: MutableMap<String, DoubleArray> = HashMap()

        fun encode(): String = JSONObject().apply {
            put("indexers", JSONArray(indexerIds.toList()))
            put("profiles", JSONArray(profileIds.toList()))
            put("filters", JSONArray(filterKeys.toList()))
            put("customResolutions", JSONArray(customResolutions.toList()))
            put("radarr", radarr); put("sonarr", sonarr); put("sizes", sizeLimits); put("upgrades", upgrades)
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
            if (o.has("customResolutions")) read("customResolutions", customResolutions)
            radarr = o.getBoolean("radarr"); sonarr = o.getBoolean("sonarr")
            sizeLimits = o.getBoolean("sizes"); upgrades = o.optBoolean("upgrades", true)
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

        val isEmpty: Boolean get() = indexerIds.isEmpty() && profileIds.isEmpty()
    }

    fun interface Log { fun line(s: String) }

    @JvmField var prefix: String = "Aurel Server"

    /** app ("radarr" / "sonarr") -> resolution ("720p", "1080p", "2160p") -> {min, preferred, max} MB per item. */
    @JvmField val sizes: MutableMap<String, MutableMap<String, DoubleArray>> = HashMap()

    /** app -> typical runtime in minutes, used to turn MB per item into the MB per minute *arr stores. */
    @JvmField val runtime: MutableMap<String, Int> = HashMap()

    @JvmField val indexers: MutableList<Indexer> = ArrayList()
    @JvmField val profiles: MutableList<Profile> = ArrayList()
    @JvmField val formats: MutableList<Format> = ArrayList()

    fun fullName(name: String): String = "$prefix $name"

    /** Sizes for a resolution in MB per item (movie or episode), or null. */
    fun sizeFor(app: String, res: String): DoubleArray? = sizes[app]?.get(res)

    // ------------------------------------------------------------------ apply

    /** Blocking: run it on a worker thread. Progress goes to [log]. Returns true when nothing failed. */
    fun apply(ctx: Context, sel: Selection, log: Log): Boolean {
        require(sel.customSizes.values.all { validSizes(it) }) { "Invalid size limits" }
        var ok = true
        if (sel.indexerIds.isNotEmpty()) ok = applyIndexers(ctx, sel, log) && ok
        if (sel.profileIds.isNotEmpty()) {
            var any = false
            if (sel.radarr) { val r = applyQuality(radarrAdapter(ctx), "radarr", sel, log); ok = ok && r; any = any || r }
            if (sel.sonarr) { val r = applyQuality(sonarrAdapter(ctx), "sonarr", sel, log); ok = ok && r; any = any || r }
            if (any) markApplied(ctx)
        }
        if (ok) {
            val key = if (sel.profileIds.isEmpty()) "last_indexers" else "last_selection"
            ctx.getSharedPreferences(PREFS, 0).edit().putString(key, sel.encode()).apply()
        }
        return ok
    }

    // ---- indexers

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
            val have = HashSet<String>()
            val cur = api.indexers()
            for (i in 0 until cur.length()) {
                val o = cur.optJSONObject(i) ?: continue
                have.add(o.optString("definitionName", "").lowercase(Locale.ROOT))
                have.add(o.optString("name", "").lowercase(Locale.ROOT))
            }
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
                val keys = ArrayList<String>()
                keys.add(ix.id.lowercase(Locale.ROOT))
                keys.add(ix.label.lowercase(Locale.ROOT))
                keys.addAll(ix.aliases)
                val exists = keys.any { have.contains(it) }
                val def = keys.firstNotNullOfOrNull { schema[it] }
                if (exists) { log.line("  • ${ix.label}: already added"); continue }
                if (def == null) { log.line("  • ${ix.label}: not available in this Prowlarr version, skipped"); continue }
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
                    api.addIndexer(body, false)
                    added++
                    log.line("  ✔ ${ix.label}: added and tested" + (if (ix.cloudflare && cfTag > 0) " (Cloudflare solver on)" else ""))
                } catch (t: Throwable) {
                    ok = false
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
                    log.line("  • Could not trigger the push; tap FULL SYNC to finish")
                }
            }
        } catch (t: Throwable) {
            ok = false
            log.line("  ✖ " + t.message)
        }
        return ok
    }

    // ---- Radarr / Sonarr

    private interface Arr {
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
    }

    private fun isNotFound(t: Throwable): Boolean = t.message.toString().contains("HTTP 404")

    private fun applyQuality(arr: Arr, app: String, sel: Selection, log: Log): Boolean {
        log.line(arr.label() + ": quality profiles")
        var ok = true
        try {
            arr.profiles() // fails fast (with a readable reason) when the service is down
        } catch (t: Throwable) {
            log.line("  ✖ ${arr.label()} is not available: ${t.message}")
            return false
        }

        val chosen = profiles.filter { sel.profileIds.contains(it.id) }.toMutableList()
        if (sel.profileIds.contains("custom")) {
            require(sel.customResolutions.isNotEmpty()) { "Choose at least one resolution." }
            val custom = Profile().apply {
                id = "custom"; name = "Custom"
                for (res in RESOLUTIONS) if (sel.customResolutions.contains(res)) {
                    qualities.addAll(listOf("WEBDL-$res", "WEBRip-$res", "HDTV-$res", "Bluray-$res"))
                }
                cutoff = "Bluray-" + RESOLUTIONS.last { sel.customResolutions.contains(it) }
            }
            chosen.add(custom)
        }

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
                    val s = (if (sel.profileIds.contains("custom")) sel.customSizes["$app/$res"] else null) ?: sizeFor(app, res) ?: continue
                    d.put("minSize", round2(s[0] / minutes))
                    d.put("preferredSize", round2(s[1] / minutes))
                    d.put("maxSize", round2(s[2] / minutes))
                    arr.updateDef(d)
                    changed++
                }
                val sum = RESOLUTIONS.filter { it in resolutions }.mapNotNull { res -> ((if (sel.profileIds.contains("custom")) sel.customSizes["$app/$res"] else null) ?: sizeFor(app, res))?.let { "$res ${human(it[0])}–${human(it[2])}" } }.joinToString(", ")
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
                    if (id != null) {
                        body.put("id", id)
                        arr.updateProfile(body)
                        log.line("  ✔ $name: updated")
                    } else {
                        arr.addProfile(body)
                        log.line("  ✔ $name: created")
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

        @JvmField
        val RESOLUTIONS: Array<String> = arrayOf("720p", "1080p", "2160p")

        // ------------------------------------------------------------------ loading

        @JvmStatic
        @Throws(Exception::class)
        fun load(ctx: Context): StackPresets {
            var json: String? = null
            try {
                val f = File(ctx.filesDir, OVERRIDE_FILE)
                if (f.isFile && f.length() > 0 && f.length() < 512 * 1024) {
                    val t = f.readText()
                    JSONObject(t) // valid JSON or fall back to the bundled copy
                    json = t
                }
            } catch (ignored: Throwable) {
                json = null
            }
            if (json == null) json = ctx.assets.open(OVERRIDE_FILE).use { String(it.readBytes(), Charsets.UTF_8) }
            return parse(JSONObject(json))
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

        /** True once quality profiles were applied: SYNC STACK then leaves quality and size alone. */
        @JvmStatic
        fun wasApplied(ctx: Context): Boolean = try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("quality_applied", false)
        } catch (t: Throwable) {
            false
        }

        private fun markApplied(ctx: Context) {
            try {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("quality_applied", true).apply()
            } catch (ignored: Throwable) {
                // the flag only skips the old built-in rules
            }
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

        /** Builds a profile from the service's own template: allowed qualities, cutoff and custom format scores. */
        @JvmStatic
        @Throws(Exception::class)
        fun profileBody(schema: JSONObject, p: Profile, formatIds: Map<String, Int>, scores: Map<String, Int>): JSONObject {
            val b = JSONObject(schema.toString())
            b.remove("id")
            b.put("upgradeAllowed", true)

            val allowedNames = HashSet(p.qualities)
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
