package com.medram.aurelserver.install

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * What a Radarr / Sonarr / Prowlarr download must be: the address of the newest linux-arm64 build and its SHA-256,
 * both published by the project's own release service (servarr.com, services.sonarr.tv), a different host from
 * the GitHub release file itself. The installer refuses a file that does not match, so a replaced or damaged
 * download is never unpacked.
 */
object ServiceChecksums {
    class Release(val version: String, val url: String, val sha256: String)

    /** Where each service's files must come from. */
    private val ORIGINS = mapOf(
        "radarr" to "https://github.com/Radarr/Radarr/releases/download/",
        "sonarr" to "https://github.com/Sonarr/Sonarr/releases/download/",
        "prowlarr" to "https://github.com/Prowlarr/Prowlarr/releases/download/",
    )
    private val HASH = Regex("[0-9a-fA-F]{64}")

    internal fun metadataUrl(id: String): String? = when (id) {
        "radarr" -> "https://radarr.servarr.com/v1/update/master/changes?os=linux&runtime=netcore&arch=arm64"
        "prowlarr" -> "https://prowlarr.servarr.com/v1/update/master/changes?os=linux&runtime=netcore&arch=arm64"
        "sonarr" -> "https://services.sonarr.tv/v1/releases"
        else -> null
    }

    private fun accept(id: String, version: String, url: String, hash: String): Release? {
        val origin = ORIGINS[id] ?: return null
        if (!url.startsWith(origin) || !url.endsWith(".tar.gz") || !HASH.matches(hash) || version.isEmpty()) return null
        return Release(version, url, hash.lowercase())
    }

    /** Radarr / Prowlarr: the newest entry of the update list that has a linux-core-arm64 archive and a hash. */
    @JvmStatic
    internal fun parseServarr(id: String, json: String): Release? {
        val list = JSONArray(json)
        for (i in 0 until list.length()) {
            val r = list.optJSONObject(i) ?: continue
            val url = r.optString("url")
            if (!url.endsWith("linux-core-arm64.tar.gz")) continue
            accept(id, r.optString("version"), url, r.optString("hash"))?.let { return it }
        }
        return null
    }

    /** Sonarr: the v4 stable release's linux arm64 archive. */
    @JvmStatic
    internal fun parseSonarr(json: String): Release? {
        val stable = JSONObject(json).optJSONObject("v4-stable") ?: return null
        val archive = stable.optJSONObject("linux")?.optJSONObject("arm64")?.optJSONObject("archive") ?: return null
        return accept("sonarr", stable.optString("version"), archive.optString("url"), archive.optString("hash"))
    }

    @JvmStatic
    internal fun parse(id: String, json: String): Release? = if (id == "sonarr") parseSonarr(json) else parseServarr(id, json)

    /** The release to install, or an exception saying why it cannot be verified. Blocking. */
    @JvmStatic
    @Throws(Exception::class)
    fun resolve(id: String): Release {
        val address = metadataUrl(id) ?: throw IllegalStateException("unknown service")
        val conn = URL(address).openConnection() as HttpURLConnection
        val text = try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) throw IllegalStateException("The release information answered HTTP ${conn.responseCode}.")
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_METADATA) throw IllegalStateException("The release information is too large.")
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        } finally {
            conn.disconnect()
        }
        return parse(id, text)
            ?: throw IllegalStateException("The release information has no checksum for this download. Nothing was installed.")
    }

    @JvmStatic
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Deletes [file] and throws when its SHA-256 is not [expected]. */
    @JvmStatic
    @Throws(Exception::class)
    fun verify(file: File, expected: String) {
        if (!sha256(file).equals(expected, ignoreCase = true)) {
            file.delete()
            throw IllegalStateException("The download does not match its published checksum. Nothing was installed.")
        }
    }

    private const val MAX_METADATA = 1024 * 1024
}
