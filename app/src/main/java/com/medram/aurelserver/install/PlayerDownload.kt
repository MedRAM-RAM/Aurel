package com.medram.aurelserver.install

import android.content.Context
import org.json.JSONObject

object PlayerDownload {
    private const val BASE = "https://github.com/MedRAM-RAM/AurelPlayer/releases/latest/download/"
    const val TV = BASE + "AurelPlayer-tv.apk"
    const val PHONE = BASE + "AurelPlayer-phone.apk"
    const val DOWNLOADER_CODE_TV = "2274676"
    const val DOWNLOADER_CODE_PHONE = ""

    // Only cache a stable tag. A failed refresh leaves the previous answer usable offline.
    internal fun stableTag(json: JSONObject): String? =
        json.optString("tag_name").removePrefix("v").takeIf {
            !json.optBoolean("prerelease") && !json.optBoolean("draft") && Regex("[0-9]+[.][0-9]+[.][0-9]+").matches(it)
        }

    fun version(context: Context): String? {
        val prefs = context.getSharedPreferences("player_release", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("checked", 0L) !in 0L until 43_200_000L) {
            runCatching { stableTag(PlayerInstall.latest()) }.getOrNull()?.let {
                prefs.edit().putString("version", it).putLong("checked", now).apply()
            }
        }
        return prefs.getString("version", null)
    }
}
