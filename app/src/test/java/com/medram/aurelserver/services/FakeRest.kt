package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject

/** Radarr / Sonarr as far as the tests need them: named lists that can be read, added to, changed and deleted from. */
internal class FakeRest(vararg lists: Pair<String, String>) : Rest {
    private val lists = lists.associate { (path, json) -> path to JSONArray(json).rows().toMutableList() }.toMutableMap()

    /** Everything that changed something: "POST /tag" to its body. */
    val writes = ArrayList<Pair<String, String?>>()
    /** Answers that are no plain list: a path with its method to what it says for a body. */
    val answers = HashMap<String, (String?) -> String>()

    fun list(path: String): List<JSONObject> = lists[path].orEmpty()

    override fun call(method: String, path: String, body: String?): String {
        if (method != "GET") writes.add("$method $path" to body)
        answers["$method $path"]?.let { return it(body) }
        if (method == "GET") return JSONArray(list(path)).toString()
        val name = path.substringBeforeLast('/')
        val id = path.substringAfterLast('/').toIntOrNull()
        when {
            method == "POST" -> {
                val rows = lists.getOrPut(path) { ArrayList() }
                val made = JSONObject(body!!).put("id", (rows.maxOfOrNull { it.optInt("id") } ?: 0) + 1)
                rows.add(made)
                return made.toString()
            }
            method == "DELETE" -> check(lists.getValue(name).removeAll { it.optInt("id") == id }) { "nothing at $path" }
            method == "PUT" && id != null -> lists.getValue(name).let { rows ->
                val at = rows.indexOfFirst { it.optInt("id") == id }
                check(at >= 0) { "nothing at $path" }
                rows[at] = JSONObject(body!!)
            }
        }
        return "{}"
    }
}
