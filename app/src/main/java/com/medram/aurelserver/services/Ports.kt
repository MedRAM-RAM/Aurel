package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import com.medram.aurelserver.AurelApplication
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * The port each part of the server answers on: the usual one, until another app on this phone holds it. A service that
 * finds its port taken moves to the next free one and goes on starting ([move]); the user is told once ([moves]) and can
 * choose another number. Nothing else in the app writes a port number: links, configs and pages ask here.
 */
object Ports {
    const val JELLYFIN = "jellyfin"
    const val RADARR = "radarr"
    const val SONARR = "sonarr"
    const val PROWLARR = "prowlarr"
    const val TRANSMISSION = "transmission"
    const val QBITTORRENT = "qbittorrent"
    const val GATEWAY = "gateway"
    const val SOLVER = "solver"

    private val USUAL = linkedMapOf(JELLYFIN to 8096, RADARR to 7878, SONARR to 8989, PROWLARR to 9696,
        TRANSMISSION to 9091, QBITTORRENT to 9092, GATEWAY to 8097, SOLVER to 8191)
    /** Jellyfin's HTTPS port and the Stremio addon. */
    private val RESERVED = setOf(8920, 7070)
    /** Chromium refuses to open pages on these. */
    private val BLOCKED = setOf(1719, 1720, 1723, 2049, 3659, 4045, 4190, 5060, 5061, 6000, 6566, 6665, 6666, 6667, 6668, 6669, 6679, 6697, 10080)

    private fun prefs(): SharedPreferences? = try {
        AurelApplication.getInstance()?.getSharedPreferences("service_ports", Context.MODE_PRIVATE)
    } catch (_: Throwable) {
        null
    }

    fun of(key: String, usual: Int = USUAL[key] ?: 0): Int = prefs()?.getInt(key, 0)?.takeIf { it > 0 } ?: usual

    val jellyfin: Int get() = of(JELLYFIN)
    val radarr: Int get() = of(RADARR)
    val sonarr: Int get() = of(SONARR)
    val prowlarr: Int get() = of(PROWLARR)
    val transmission: Int get() = of(TRANSMISSION)
    val qbittorrent: Int get() = of(QBITTORRENT)
    val gateway: Int get() = of(GATEWAY)
    val solver: Int get() = of(SOLVER)

    /** Radarr and Sonarr with their ports. */
    fun arrs(): List<Pair<Int, String>> = listOf(radarr to RADARR, sonarr to SONARR)

    /** The ports of the programs that run as processes of their own. */
    fun stack(): List<Pair<Int, String>> = listOf(jellyfin to JELLYFIN, radarr to RADARR, sonarr to SONARR, prowlarr to PROWLARR,
        transmission to TRANSMISSION, qbittorrent to TRANSMISSION)

    /** The service that answers on [port], or null. Both download clients are "transmission". */
    fun serviceOn(port: Int): String? = stack().firstOrNull { it.first == port }?.second

    /** The download slot holds one of two clients, each with a port of its own. */
    fun keyOf(ctx: Context, serviceId: String): String = if (serviceId == TRANSMISSION && QBit.enabled(ctx)) QBITTORRENT else serviceId

    fun set(key: String, port: Int) {
        prefs()?.edit()?.putInt(key, port)?.remove("moved_$key")?.putBoolean("relink", true)?.commit()
    }

    // ------------------------------------------------------------------ which ports can be used

    /** True when nothing on this phone listens on [port], on any address. */
    fun isFree(port: Int): Boolean = try {
        ServerSocket().use {
            it.reuseAddress = true
            it.bind(InetSocketAddress(port))
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun ownedByOther(key: String, port: Int) = port in RESERVED || USUAL.keys.any { it != key && of(it) == port }

    /** Why [port] cannot be given to [key], in plain words, or null when it can. */
    fun refusal(key: String, port: Int?): String? = when {
        port == null || port !in 1024..65535 -> "Write a number from 1024 to 65535."
        port in BLOCKED -> "Browsers do not open this port. Choose another number."
        ownedByOther(key, port) -> "Another service of Aurel Server uses this port. Choose another number."
        port != of(key) && !isFree(port) -> "Another app uses this port. Choose another number."
        else -> null
    }

    /** The next port [key] can use, looking upwards from the one it has. */
    fun next(key: String): Int? {
        val from = of(key)
        return (from + 1..from + 200).firstOrNull { it <= 65535 && it !in BLOCKED && !ownedByOther(key, it) && isFree(it) }
    }

    /** A port changed, and the services that talk to each other have not all been told: they are linked again even with automatic linking off. */
    var relink: Boolean
        get() = prefs()?.getBoolean("relink", false) == true
        set(on) { prefs()?.edit()?.putBoolean("relink", on)?.apply() }

    // ------------------------------------------------------------------ moved by itself

    class Move(val key: String, val from: Int, val to: Int)

    /** Gives [key] the next free port and remembers to tell the user. Null when there is none. */
    @Synchronized
    fun move(key: String): Move? {
        val from = of(key)
        val to = next(key) ?: return null
        prefs()?.edit()?.putInt(key, to)?.putInt("moved_$key", from)?.putBoolean("relink", true)?.commit() ?: return null
        return Move(key, from, to)
    }

    /** What moved since the user was last told. */
    fun moves(): List<Move> {
        val p = prefs() ?: return emptyList()
        return (USUAL.keys - SOLVER).mapNotNull { key -> p.getInt("moved_$key", 0).takeIf { it > 0 }?.let { Move(key, it, of(key)) } }
    }

    fun told(moves: List<Move>) {
        val e = prefs()?.edit() ?: return
        moves.forEach { e.remove("moved_${it.key}") }
        e.apply()
    }
}
