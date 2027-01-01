package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.MediaStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The folders of Jellyfin's movie and show libraries, written to shared storage for Aurelio on the same phone, which
 * cannot ask Jellyfin. Always in the default media folder, wherever the media root is: that is where Aurelio looks
 * (its `AurelServerCore.LIBRARIES`). Change both together.
 */
object SharedLibraries {
    private const val NAME = "libraries.json"

    /** The file's text from the answer of `/Library/VirtualFolders`. */
    fun list(libraries: JSONArray): String {
        val movies = JSONArray()
        val shows = JSONArray()
        for (i in 0 until libraries.length()) {
            val lib = libraries.optJSONObject(i) ?: continue
            val into = when (lib.optString("CollectionType")) { "movies" -> movies; "tvshows" -> shows; else -> continue }
            val paths = lib.optJSONArray("Locations") ?: continue
            for (p in 0 until paths.length()) into.put(paths.getString(p))
        }
        return JSONObject().put("movies", movies).put("shows", shows).toString()
    }

    fun tick(c: Context) {
        val reply = JellyfinMediaSetup.http(c, "GET", "/Library/VirtualFolders").takeIf { it.ok } ?: return
        val text = list(JSONArray(reply.body))
        val file = File(MediaStorageManager.DEFAULT_MEDIA_ROOT, NAME)
        if (file.isFile && file.readText() == text) return
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(text)
        if (!part.renameTo(file)) part.delete()
    }
}
