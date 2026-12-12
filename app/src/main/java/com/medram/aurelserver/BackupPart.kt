package com.medram.aurelserver

import java.io.InputStream
import java.util.EnumMap
import java.util.zip.ZipInputStream

/** A separately selectable piece of an Aurel Server backup. [prefix] is its folder inside the archive. */
enum class BackupPart(val prefix: String, val title: String, val what: String) {
    SETTINGS("shared_prefs", "App settings", "Appearance, options, the account name and API keys of this app."),
    SERVICES("config", "Download services", "Sonarr, Radarr, Prowlarr and Transmission: settings, indexers, download clients and their libraries."),
    JELLYFIN_ACCOUNTS("jellyfin_data", "Jellyfin accounts and data", "Jellyfin users, passwords, watch history and server settings (its database)."),
    JELLYFIN_LIBRARIES("jellyfin_share/root", "Jellyfin libraries", "The list of libraries and the folders they point to."),
    JELLYFIN_PLUGINS("jellyfin_share/plugins", "Jellyfin plugins", "Installed plugins and their settings."),
    JELLYFIN_ARTWORK("jellyfin_share/metadata", "Posters and artwork", "Downloaded posters, backdrops and metadata. Large, and Jellyfin can fetch them again.");

    companion object {
        @JvmStatic
        fun all(): Set<BackupPart> = values().toSet()

        /** The part an archive entry belongs to, or null (the manifest, unknown files). */
        @JvmStatic
        fun of(entryName: String): BackupPart? {
            val n = entryName.removePrefix("./")
            return values().firstOrNull { n == it.prefix || n.startsWith(it.prefix + "/") }
        }

        /** Number of files per part found in a zip stream (the stream is read to its end and closed). */
        @JvmStatic
        fun inspect(input: InputStream): Map<BackupPart, Int> {
            val out = EnumMap<BackupPart, Int>(BackupPart::class.java)
            ZipInputStream(input).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (!e.isDirectory) of(e.name)?.let { out[it] = (out[it] ?: 0) + 1 }
                    zis.closeEntry()
                }
            }
            return out
        }
    }
}
