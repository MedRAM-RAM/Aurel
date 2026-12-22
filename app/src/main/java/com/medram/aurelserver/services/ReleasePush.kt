package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject

/**
 * A Prowlarr search result handed to Sonarr / Radarr with POST /api/v3/release/push: they parse it, decide as for
 * their own searches and grab it when they accept it. Used for results shown before their own search is done.
 */
internal object ReleasePush {
    fun body(r: JSONObject): String {
        val magnet = r.optString("magnetUrl", "").takeIf { it.isNotEmpty() && it != "null" }
        val link = r.optString("downloadUrl", "").takeIf { it.isNotEmpty() && it != "null" } ?: magnet
        return JSONObject()
            .put("title", r.optString("title"))
            .put("downloadUrl", link ?: "")
            .put("magnetUrl", magnet ?: "")
            .put("infoHash", r.optString("infoHash", ""))
            .put("protocol", r.optString("protocol", "torrent").ifEmpty { "torrent" })
            .put("publishDate", r.optString("publishDate", ""))
            .put("size", r.optLong("size"))
            .put("indexer", r.optString("indexer", ""))
            .put("seeders", r.optInt("seeders"))
            .put("leechers", r.optInt("leechers"))
            .toString()
    }

    /** Null when the push was accepted (and grabbed); otherwise why it was not. */
    fun refusal(raw: String): String? {
        val t = raw.trim()
        val o = when {
            t.startsWith("[") -> JSONArray(t).optJSONObject(0)
            t.startsWith("{") -> JSONObject(t)
            else -> null
        } ?: return null
        val rej = o.optJSONArray("rejections")
        val reasons = (0 until (rej?.length() ?: 0)).mapNotNull { i ->
            val x = rej!!.opt(i)
            (if (x is JSONObject) x.optString("reason") else x?.toString())?.takeIf { it.isNotBlank() && it != "null" }
        }
        if (reasons.isNotEmpty()) return reasons.map { ArrMessages.plain(it) }.distinct().joinToString("\n")
        return if (o.has("approved") && !o.optBoolean("approved")) "Not accepted" else null
    }
}
