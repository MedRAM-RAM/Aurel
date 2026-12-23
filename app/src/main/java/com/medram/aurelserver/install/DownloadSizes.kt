package com.medram.aurelserver.install

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Size of what a service downloads (the archive or the packages), not its size once unpacked.
 * Asked from the download server itself; the answer is kept for the run of the app.
 */
object DownloadSizes {
    private const val TAG = "DownloadSizes"
    private val known = ConcurrentHashMap<String, Long>()

    /** The size in bytes if already learned, else null. */
    @JvmStatic
    fun cached(id: String): Long? {
        // qBittorrent is one archive of a known size (pinned by its SHA-256).
        if (id == "qbittorrent" || (id == "transmission" && com.medram.aurelserver.services.QBit.activeSlot())) return QBIT_BYTES
        return known[id.lowercase()]
    }

    private const val QBIT_BYTES = 21659825L
    /** Free space it needs while it is installed: the archive and what it unpacks to, beside the installed one. */
    internal const val QBIT_SPACE = 120L * 1024 * 1024

    /** What the first setup installs, in the order it is shown. */
    val SETUP = listOf("jellyfin", "radarr", "sonarr", "transmission", "prowlarr")
    /** Their usual sizes, until their servers have answered. */
    private val USUAL = mapOf("jellyfin" to 137_019_436L, "radarr" to 85_000_000L, "sonarr" to 85_000_000L,
        "transmission" to 5_000_000L, "prowlarr" to 85_000_000L)

    /** Bytes the first setup downloads. */
    fun setupTotal(): Long = SETUP.sumOf { cached(it) ?: USUAL.getValue(it) }

    /** Looks the size up (network, call off the main thread). Null when no server answered. */
    @JvmStatic
    fun fetch(id: String): Long? {
        val key = id.lowercase()
        cached(key)?.let { return it }
        val size = try {
            when (key) {
                "transmission" -> transmissionSize()
                "jellyfin" -> remoteLength(com.medram.aurelserver.JellyfinBootstrapper.RUNTIME_URL)
                else -> archiveSize(key)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Size of $key unknown: " + t.message)
            null
        }
        if (size != null && size > 0) known[key] = size
        return size?.takeIf { it > 0 }
    }

    private fun transmissionSize(): Long? {
        val index = RuntimePackages.fetchIndex() ?: return null
        val sizes = ServiceInstaller.TRANSMISSION_DEPS.mapNotNull { index[it]?.size?.takeIf { s -> s > 0 } }
        return if (sizes.isEmpty()) null else sizes.sum()
    }

    private fun archiveSize(id: String): Long? {
        val url = ServiceInstaller.downloadUrl(id) ?: return null
        return remoteLength(url) ?: ServiceInstaller.gitHubFallbackUrl(id)?.let { remoteLength(it) }
    }

    /**
     * Size of the file behind [url]: a GET for its first byte, because the projects' servers refuse HEAD and send
     * a GET on to GitHub.
     */
    internal fun remoteLength(url: String): Long? {
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "Aurel-Server")
                c.setRequestProperty("Range", "bytes=0-0")
                c.setRequestProperty("Accept-Encoding", "identity")
                when (c.responseCode) {
                    in 300..399 -> u = URL(URL(u), c.getHeaderField("Location") ?: return null).toString()
                    206 -> return c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    200 -> return c.contentLengthLong.takeIf { it > 0 }
                    else -> return null
                }
            } finally { c.disconnect() }
        }
        return null
    }
}
