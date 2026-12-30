package com.medram.aurelserver.services

import android.util.Log
import com.medram.aurelserver.NetworkUtils
import com.termux.shared.termux.TermuxConstants
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Tells this app's Jellyfin from any other one. Two Jellyfin servers look the same from outside: the app took one of
 * another app on the phone for its own and signed in to it, which failed. The id Jellyfin keeps in its data folder differs.
 */
internal object JellyfinIdentity {
    private const val TAG = "JellyfinIdentity"
    private const val DISCOVERY_PORT = 7359

    private fun file() = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/device.txt")

    fun own(): String? = runCatching { file().readText().trim() }.getOrNull()?.ifEmpty { null }

    internal fun same(a: String, b: String) = a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)

    /** True when the public info [body] comes from this app's server, whose id is [own]. */
    internal fun isOurs(body: String, own: String?): Boolean {
        val id = runCatching { JSONObject(body).optString("Id") }.getOrDefault("")
        return own != null && id.isNotEmpty() && same(id, own)
    }

    /**
     * A backup restored on a second phone brings the first one's id along. While both run on one network, apps mix them up
     * and sign in to the wrong one. Called while Jellyfin is off: when another device answers with our id, ours is dropped
     * and Jellyfin makes a new one as it starts. True when that happened.
     */
    fun makeUnique(): Boolean {
        val own = own() ?: return false
        return try {
            if (answers().none { (from, body) -> !isThisPhone(from) && isOurs(body, own) }) return false
            file().delete()
        } catch (t: Throwable) {
            Log.w(TAG, "looking for other servers: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun isThisPhone(a: InetAddress) = a.isLoopbackAddress || NetworkInterface.getByInetAddress(a) != null

    /** Who answers Jellyfin's own "who is there" call on the home network within a moment. */
    private fun answers(): List<Pair<InetAddress, String>> {
        if (NetworkUtils.getRawLanIp() == null) return emptyList()
        val out = ArrayList<Pair<InetAddress, String>>()
        DatagramSocket().use { s ->
            s.broadcast = true
            val ask = "who is JellyfinServer?".toByteArray()
            s.send(DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT))
            val end = System.nanoTime() + 700_000_000L
            while (out.size < 50) {
                val left = ((end - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) break
                s.soTimeout = left
                val p = DatagramPacket(ByteArray(4096), 4096)
                try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { break }
                out.add(p.address to String(p.data, 0, p.length))
            }
        }
        return out
    }
}
