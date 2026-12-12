package com.medram.aurelserver.services

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Quality rules for Radarr and Sonarr: 720p / 1080p only, nothing in 4K, sizes capped at 100 MB per minute
 * (under 15 GB), and scored custom formats (IMAX, HDR, x265, Hindi-English dual audio...).
 * Every step is idempotent and best effort: a failure is logged and the next step still runs.
 */
object ArrQuality {
    private const val TAG = "ArrQuality"

    private class Target(val name: String, val port: Int, val dbRelative: String, val enforceCutoff: Boolean) {
        val base get() = "http://127.0.0.1:$port/api/v3"
    }

    private val RADARR = Target("Radarr", 7878, ".config/Radarr/radarr.db", true)
    private val SONARR = Target("Sonarr", 8989, ".config/Sonarr/sonarr.db", false)

    private const val REGEX_4K = "(?i)\\b(2160p|4k|uhd|ultra[ ._-]?hd)\\b"

    @JvmStatic
    fun configureRadarr(apiKey: String, log: StringBuilder) = configure(RADARR, apiKey, log)

    @JvmStatic
    fun configureSonarr(apiKey: String, log: StringBuilder) = configure(SONARR, apiKey, log)

    private fun configure(t: Target, apiKey: String, log: StringBuilder) {
        log.append("[CONFIG] Enforcing ${t.name} Quality: Strictly 720p/1080p Only, NO 4K, Max < 15GB, Custom Formats\n")
        guardDatabase(t)
        capQualityDefinitions(t, apiKey, log)
        val formatIds = registerCustomFormats(t, apiKey, log)
        enforceProfiles(t, apiKey, formatIds, log)
    }

    /** 1. Direct SQLite safety guard for the size limit and 4K removal. */
    private fun guardDatabase(t: Target) {
        try {
            val file = File(TermuxConstants.TERMUX_HOME_DIR, t.dbRelative)
            if (!file.exists()) return
            val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE) ?: return
            try {
                db.execSQL("UPDATE QualityDefinitions SET MaxSize = 100.0 WHERE MaxSize > 100.0 OR MaxSize IS NULL;")
                db.execSQL("UPDATE QualityDefinitions SET MaxSize = 0.0, MinSize = 0.0 WHERE Title LIKE '%2160%' OR Title LIKE '%4K%' OR Title LIKE '%Ultra%';")
                db.execSQL("DELETE FROM QualityProfiles WHERE Name LIKE '%4K%' OR Name LIKE '%Ultra%' OR Name LIKE '%2160%';")
            } finally {
                db.close()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "${t.name} direct SQLite update notice: ${e.message}")
        }
    }

    /** 2. Size limit through the API: every quality definition capped at 100 MB per minute, 0 for 4K. */
    private fun capQualityDefinitions(t: Target, apiKey: String, log: StringBuilder) {
        try {
            val resp = ArrHttp.get("${t.base}/qualitydefinition?apiKey=$apiKey")
            if (!resp.startsWith("[")) return
            val arr = JSONArray(resp)
            var modified = false
            for (i in 0 until arr.length()) {
                val qd = arr.getJSONObject(i)
                val title = qd.optString("title", "")
                if (title.contains("2160") || title.contains("4K") || title.contains("Ultra")) {
                    qd.put("maxSize", 0.0)
                    qd.put("minSize", 0.0)
                    modified = true
                } else {
                    val max = qd.optDouble("maxSize", 0.0)
                    if (max > 100.0 || max <= 0 || qd.isNull("maxSize")) {
                        qd.put("maxSize", 100.0)
                        modified = true
                    }
                }
            }
            if (modified) {
                ArrHttp.put("${t.base}/qualitydefinition/update?apiKey=$apiKey", arr.toString())
                log.append("[OK] ${t.name} quality definitions capped at 100 MB/min (<15 GB limit, 0 for 4K)\n")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "${t.name} quality definitions API config error: ${e.message}")
        }
    }

    /** 3. Make sure the custom formats exist and collect their ids by name. */
    private fun registerCustomFormats(t: Target, apiKey: String, log: StringBuilder): Map<String, Int> {
        val ids = HashMap<String, Int>()
        try {
            ensureFormat(t, apiKey, "Reject 4K", "ReleaseTitleSpecification", regexField(REGEX_4K), ids)
            ensureFormat(t, apiKey, "Reject Over 15GB", "SizeSpecification", sizeFields(15.0), ids)
            ensureFormat(t, apiKey, "IMAX Enhanced", "ReleaseTitleSpecification", regexField("(?i)\\b(IMAX|IMAX[ ._-]?ENHANCED)\\b"), ids)
            ensureFormat(t, apiKey, "IMAX with HDR", "ReleaseTitleSpecification", regexField("(?i)\\bIMAX\\b.*?(HDR|HDR10|HDR10\\+|DOVI|DV)\\b"), ids)
            ensureFormat(t, apiKey, "HDR / Dolby Vision", "ReleaseTitleSpecification", regexField("(?i)\\b(HDR|HDR10|HDR10\\+|HDR10PLUS|DV|DOVI|DOLBY[ ._-]?VISION)\\b"), ids)
            ensureFormat(t, apiKey, "x265 / HEVC", "ReleaseTitleSpecification", regexField("(?i)\\b(HEVC|H[ ._-]?265|X265)\\b"), ids)
            ensureFormat(t, apiKey, "x264 / AVC", "ReleaseTitleSpecification", regexField("(?i)\\b(AVC|H[ ._-]?264|X264)\\b"), ids)
            ensureFormat(t, apiKey, "Hindi - English Dual Audio", "ReleaseTitleSpecification",
                regexField("(?i)(DUAL[ ._-]?AUDIO|MULTI[ ._-]?AUDIO|HIN[ ._-]?ENG|ENG[ ._-]?HIN|HINDI.*ENGLISH|ENGLISH.*HINDI|\\bHINDI\\b)"), ids)
            log.append("[OK] ${t.name} Custom Formats registered (Reject 4K, Reject >15GB, IMAX, HDR, x265, x264, Hindi-English)\n")
        } catch (e: Throwable) {
            Log.w(TAG, "${t.name} custom format registration error: ${e.message}")
        }
        return ids
    }

    private fun regexField(regex: String) = JSONArray().put(JSONObject().put("name", "value").put("value", regex))

    private fun sizeFields(minGb: Double) = JSONArray()
        .put(JSONObject().put("name", "min").put("value", minGb))
        .put(JSONObject().put("name", "max").put("value", 1000.0))

    private fun ensureFormat(t: Target, apiKey: String, name: String, implementation: String, fields: JSONArray,
                             formatIds: MutableMap<String, Int>) {
        try {
            val resp = ArrHttp.get("${t.base}/customformat?apiKey=$apiKey")
            if (resp.startsWith("[")) {
                val arr = JSONArray(resp)
                for (i in 0 until arr.length()) {
                    val cf = arr.getJSONObject(i)
                    if (name.equals(cf.optString("name", ""), ignoreCase = true)) {
                        formatIds[name] = cf.getInt("id")
                        return
                    }
                }
            }
            val spec = JSONObject()
                .put("name", name)
                .put("implementation", implementation)
                .put("negate", false)
                .put("required", true)
                .put("fields", fields)
            val cf = JSONObject()
                .put("name", name)
                .put("includeCustomFormatWhenRenaming", false)
                .put("specifications", JSONArray().put(spec))
            val post = ArrHttp.postForResponse("${t.base}/customformat?apiKey=$apiKey", cf.toString())
            if (post != null && post.startsWith("{")) formatIds[name] = JSONObject(post).getInt("id")
        } catch (e: Throwable) {
            Log.w(TAG, "ensure custom format $name (${t.name}) error: ${e.message}")
        }
    }

    /** 4. Quality profiles: delete the 4K ones, allow only 720p / 1080p, score the custom formats. */
    private fun enforceProfiles(t: Target, apiKey: String, formatIds: Map<String, Int>, log: StringBuilder) {
        try {
            val resp = ArrHttp.get("${t.base}/qualityprofile?apiKey=$apiKey")
            if (!resp.startsWith("[")) return
            val profiles = JSONArray(resp)
            for (i in 0 until profiles.length()) {
                val prof = profiles.getJSONObject(i)
                val profId = prof.getInt("id")
                val profName = prof.optString("name", "")
                val lower = profName.lowercase(Locale.US)

                if (lower.contains("4k") || lower.contains("ultra") || lower.contains("2160")) {
                    ArrHttp.delete("${t.base}/qualityprofile/$profId?apiKey=$apiKey")
                    log.append("[OK] Removed 4K ${t.name} Profile: ").append(profName).append("\n")
                    continue
                }

                val items = prof.optJSONArray("items")
                var firstAllowedId = -1
                var cutoffAllowed = false
                val currentCutoff = prof.optInt("cutoff", -1)
                if (items != null) {
                    for (j in 0 until items.length()) {
                        val it = items.getJSONObject(j)
                        filterQualityItem(it)
                        if (!t.enforceCutoff) continue
                        val itId = it.optInt("id", -1)
                        val qId = it.optJSONObject("quality")?.optInt("id", -1) ?: -1
                        if (it.optBoolean("allowed", false)) {
                            val candidate = if (qId > 0) qId else itId
                            if (firstAllowedId == -1 && candidate > 0) firstAllowedId = candidate
                            if (currentCutoff == itId || currentCutoff == qId) cutoffAllowed = true
                        }
                    }
                }
                if (t.enforceCutoff && !cutoffAllowed && firstAllowedId > 0) prof.put("cutoff", firstAllowedId)

                val formatItems = prof.optJSONArray("formatItems") ?: JSONArray()
                applyFormatScore(formatItems, formatIds["Reject 4K"], -10000)
                applyFormatScore(formatItems, formatIds["Reject Over 15GB"], -10000)
                applyFormatScore(formatItems, formatIds["IMAX with HDR"], 150)
                applyFormatScore(formatItems, formatIds["IMAX Enhanced"], 120)
                applyFormatScore(formatItems, formatIds["HDR / Dolby Vision"], 100)
                applyFormatScore(formatItems, formatIds["Hindi - English Dual Audio"], 90)
                applyFormatScore(formatItems, formatIds["x265 / HEVC"], 80)
                applyFormatScore(formatItems, formatIds["x264 / AVC"], 60)
                prof.put("formatItems", formatItems)
                prof.put("minFormatScore", 0)
                prof.put("cutoffFormatScore", 250)

                ArrHttp.put("${t.base}/qualityprofile/$profId?apiKey=$apiKey", prof.toString())
                log.append("[OK] Profile '").append(profName).append("' configured: Strictly 720p/1080p, Max <15GB, scored formats\n")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "${t.name} quality profile enforcement error: ${e.message}")
        }
    }

    private fun is4kOrBlocked(res: Int, id: Int, name: String) =
        res == 2160 || id == 16 || id == 17 || id == 18 || id == 19 || id == 21 || id == 31 ||
            name.contains("2160") || name.contains("4K") || name.contains("Ultra") || name.contains("UHD")

    /** Allow only 720p and 1080p in one quality item (a group or a single quality). */
    private fun filterQualityItem(item: JSONObject) {
        try {
            val subItems = item.optJSONArray("items")
            if (subItems != null && subItems.length() > 0) {
                var anyAllowed = false
                for (s in 0 until subItems.length()) {
                    val sub = subItems.getJSONObject(s)
                    val sq = sub.optJSONObject("quality")
                    val res = sq?.optInt("resolution", 0) ?: 0
                    val id = sq?.optInt("id", -1) ?: sub.optInt("quality", -1)
                    val name = sq?.optString("name", "") ?: sub.optString("name", "")
                    var allow = res == 720 || res == 1080
                    if (is4kOrBlocked(res, id, name)) allow = false
                    if (res in 1..719) allow = false
                    sub.put("allowed", allow)
                    if (allow) anyAllowed = true
                }
                item.put("allowed", anyAllowed)
                return
            }

            val q = item.optJSONObject("quality")
            val res = q?.optInt("resolution", 0) ?: 0
            val id = q?.optInt("id", -1) ?: item.optInt("quality", -1)
            val name = q?.optString("name", "") ?: item.optString("name", "")

            var allow = res == 720 || res == 1080
            if (is4kOrBlocked(res, id, name)) allow = false
            if (res in 1..719) allow = false
            if (id in 23..29) allow = false
            if (id == 0 || id == 1 || id == 2 || id == 8 || id == 12 || id == 20 || id == 21 || id == 1000) allow = false
            item.put("allowed", allow)
        } catch (ignored: Throwable) {}
    }

    private fun applyFormatScore(formatItems: JSONArray?, formatId: Int?, score: Int) {
        if (formatId == null || formatId <= 0 || formatItems == null) return
        try {
            for (i in 0 until formatItems.length()) {
                val fi = formatItems.getJSONObject(i)
                if (fi.optInt("format", -1) == formatId) {
                    fi.put("score", score)
                    return
                }
            }
            formatItems.put(JSONObject().put("format", formatId).put("name", "").put("score", score))
        } catch (ignored: Throwable) {}
    }
}
