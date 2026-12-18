package com.medram.aurelserver.install

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Size of what an optional service downloads (the archive or the packages), not its size once unpacked.
 * Asked from the download server itself; the answer is kept for the run of the app.
 */
object DownloadSizes {
    private const val TAG = "DownloadSizes"
    private val known = ConcurrentHashMap<String, Long>()

    /** The size in bytes if already learned, else null. */
    @JvmStatic
    fun cached(id: String): Long? {
        // qBittorrent is one binary plus its C++ runtime, a known size (pinned by its SHA-256).
        if (id == "qbittorrent" || (id == "transmission" && com.medram.aurelserver.services.QBit.activeSlot())) return QBIT_BYTES
        return known[id.lowercase()]
    }

    private const val QBIT_BYTES = 11903736L

    /** Looks the size up (network, call off the main thread). Null when no server answered. */
    @JvmStatic
    fun fetch(id: String): Long? {
        val key = id.lowercase()
        cached(key)?.let { return it }
        val size = try {
            if (key == "transmission") transmissionSize() else archiveSize(key)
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
        return headLength(url) ?: ServiceInstaller.gitHubFallbackUrl(id)?.let { headLength(it) }
    }

    private fun headLength(url: String): Long? {
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "HEAD"
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "Aurel-Server")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    u = URL(URL(u), loc).toString()
                } else if (code == 200) {
                    return c.contentLengthLong.takeIf { it > 0 }
                } else return null
            } finally { c.disconnect() }
        }
        return null
    }
}
