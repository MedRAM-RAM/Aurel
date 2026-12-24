package com.medram.aurelserver.services

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The small pictures players show while somebody moves along the timeline. Jellyfin makes them itself ("trickplay"), but only
 * for libraries where that is switched on. Each library is switched once, so what is chosen for it in Jellyfin afterwards stays.
 */
object SeekPictures {
    private const val TASK = "RefreshTrickplayImages"

    fun isOn(c: Context): Boolean = JellyfinMediaSetup.prefs(c).getBoolean("seek_pictures", true)

    fun setOn(c: Context, on: Boolean) {
        JellyfinMediaSetup.prefs(c).edit().putBoolean("seek_pictures", on).remove("seek_done").remove("seek_run").apply()
        JellyfinMediaSetup.applyNow(c)
    }

    /** Libraries with films or episodes in them. One of mixed kind has no type. */
    fun holdsVideo(library: JSONObject): Boolean = library.optString("CollectionType").takeUnless { library.isNull("CollectionType") }.orEmpty().lowercase() in listOf("", "movies", "tvshows", "homevideos", "mixed", "unknown")

    /** True when the options of a library had to be changed. */
    fun wantLibrary(options: JSONObject, on: Boolean): Boolean {
        if (options.optBoolean("EnableTrickplayImageExtraction") == on) return false
        options.put("EnableTrickplayImageExtraction", on)
        return true
    }

    /** The gentlest way for a phone: whole frames only, on one thread, behind everything else. True when something changed. */
    fun wantGentle(server: JSONObject): Boolean {
        val t = server.optJSONObject("TrickplayOptions") ?: return false
        var changed = false
        for ((key, value) in listOf("EnableKeyFrameOnlyExtraction" to true, "ProcessPriority" to "Idle", "ProcessThreads" to 1)) {
            // A field this Jellyfin does not have is not added.
            if (!t.has(key) || t.opt(key)?.toString() == value.toString()) continue
            t.put(key, value)
            changed = true
        }
        return changed
    }

    /** One pass: switches libraries that were not looked at yet, then has the pictures made once while nobody watches. */
    internal fun tick(c: Context) {
        val p = JellyfinMediaSetup.prefs(c)
        val on = isOn(c)
        val libraries = JellyfinMediaSetup.http(c, "GET", "/Library/VirtualFolders").takeIf { it.ok }?.let { JSONArray(it.body) } ?: return
        val done = p.getStringSet("seek_done", emptySet()).orEmpty().toMutableSet()
        var turned = false
        for (i in 0 until libraries.length()) {
            val library = libraries.getJSONObject(i)
            val id = library.optString("ItemId").ifEmpty { null } ?: continue
            val options = library.optJSONObject("LibraryOptions") ?: continue
            if (id in done || !holdsVideo(library)) continue
            if (wantLibrary(options, on)) {
                if (!JellyfinMediaSetup.http(c, "POST", "/Library/VirtualFolders/LibraryOptions", JSONObject().put("Id", id).put("LibraryOptions", options).toString()).ok) continue
                turned = true
            }
            done += id
        }
        if (turned && on) JellyfinMediaSetup.http(c, "GET", "/System/Configuration").takeIf { it.ok }?.let {
            val server = JSONObject(it.body)
            if (wantGentle(server)) JellyfinMediaSetup.http(c, "POST", "/System/Configuration", server.toString())
        }
        p.edit().putStringSet("seek_done", done).putBoolean("seek_run", if (turned) true else p.getBoolean("seek_run", false)).apply()
        if (!p.getBoolean("seek_run", false) || on && !JellyfinMediaSetup.idle(c)) return
        val tasks = JellyfinMediaSetup.http(c, "GET", "/ScheduledTasks").takeIf { it.ok }?.let { JSONArray(it.body) } ?: return
        val task = (0 until tasks.length()).map { tasks.getJSONObject(it) }.find { it.optString("Key") == TASK }?.optString("Id") ?: return
        if (JellyfinMediaSetup.http(c, if (on) "POST" else "DELETE", "/ScheduledTasks/Running/$task").ok) p.edit().putBoolean("seek_run", false).apply()
    }
}
