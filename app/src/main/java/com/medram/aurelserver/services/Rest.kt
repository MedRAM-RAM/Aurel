package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject

/** One call of a service's API by its path below `/api/v3`: Radarr and Sonarr answer most of them alike. Blocking. */
fun interface Rest {
    @Throws(Exception::class)
    fun call(method: String, path: String, body: String?): String
}

internal fun JSONArray?.rows(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }

/** The list [path] answers with. */
internal fun Rest.list(path: String): List<JSONObject> = JSONArray(call("GET", path, null).ifBlank { "[]" }).rows()
