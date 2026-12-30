package com.medram.aurelserver

import com.medram.aurelserver.services.Ports
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

object NetworkUtils {

    class LanEndpoint(
        @JvmField val interfaceName: String,
        @JvmField val ip: String,
        @JvmField val label: String,
    ) {
        fun getUrl(port: Int, webPath: String?): String {
            val path = if (webPath == null || webPath == "/") "" else webPath
            return "http://$ip:$port$path"
        }

        val displayLabel: String get() = "[$label] $ip"
    }

    private val EXCLUDED_PREFIXES = listOf("rmnet", "ccmni", "pdp", "radio", "dummy", "tun", "sit", "gre", "ifb", "ip_vti")

    private fun label(name: String, other: String): String = when {
        name.startsWith("wlan") -> "Wi-Fi"
        name.startsWith("rndis") || name.startsWith("usb") -> "USB Tether"
        name.startsWith("eth") -> "Ethernet"
        name.startsWith("ap") || name.startsWith("softap") -> "Hotspot"
        else -> other
    }

    /**
     * Every usable LAN IPv4 address as (interface name, address): cellular, carrier CGNAT (100.64.0.0/10, 192.0.0.x),
     * tunnel and virtual interfaces are left out.
     */
    private fun lanAddresses(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (intf in ifaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = (intf.name ?: "").lowercase(Locale.ROOT)
                if (EXCLUDED_PREFIXES.any { name.startsWith(it) }) continue
                for (addr in intf.inetAddresses) {
                    if (addr.isLoopbackAddress || addr !is Inet4Address) continue
                    val ip = addr.hostAddress ?: continue
                    if (isCgnatIp(ip) || ip.startsWith("192.0.0.") || ip.startsWith("100.64.")) continue
                    out.add(name to ip)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Discovers all active, usable LAN IPv4 endpoints across physical and tethered interfaces. */
    @JvmStatic
    fun getAllAvailableLanEndpoints(): List<LanEndpoint> =
        lanAddresses().map { (name, ip) -> LanEndpoint(name, ip, label(name, "LAN ($name)")) }

    /** True for an IPv4 address in the carrier-grade NAT range (100.64.0.0/10): never a home-network address. */
    @JvmStatic
    fun isCgnatIp(ip: String?): Boolean {
        if (ip == null || !ip.startsWith("100.")) return false
        return try {
            val parts = ip.split(".")
            parts.size == 4 && parts[1].toInt() in 64..127
        } catch (_: Exception) {
            false
        }
    }

    /** The cellular (rmnet) IPv4 address if there is one, otherwise "192.0.0.2". */
    @JvmStatic
    fun getDefaultIp(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            if (ifaces != null) {
                for (intf in ifaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = (intf.name ?: "").lowercase(Locale.ROOT)
                    if (!(name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") || name.startsWith("radio"))) continue
                    for (addr in intf.inetAddresses) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            val ip = addr.hostAddress
                            if (!ip.isNullOrEmpty()) return ip
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "192.0.0.2"
    }

    /**
     * The primary LAN endpoint by priority: Wi-Fi (wlan*), then USB tethering / Ethernet (rndis*, usb*, eth*),
     * then access point / hotspot and anything else.
     */
    @JvmStatic
    fun getActiveLanEndpoint(): LanEndpoint? {
        var tether: LanEndpoint? = null
        var fallback: LanEndpoint? = null
        for ((name, ip) in lanAddresses()) {
            val ep = LanEndpoint(name, ip, label(name, "LAN"))
            if (name.startsWith("wlan")) return ep
            if (name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("eth")) tether = ep
            else if (name.startsWith("ap") || name.startsWith("softap") || fallback == null) fallback = ep
        }
        return tether ?: fallback
    }

    /** The primary LAN IPv4 address of the device (same priority as [getActiveLanEndpoint]), or null. */
    @JvmStatic
    fun getRawLanIp(): String? = getActiveLanEndpoint()?.ip

    /** The full HTTP LAN URL for a port, or null without a LAN address. */
    @JvmStatic
    fun getLanAddress(port: Int): String? = getRawLanIp()?.let { "http://$it:$port" }

    /** The primary Jellyfin HTTP LAN URL . */
    @JvmStatic
    fun getLanAddress(): String? = getLanAddress(Ports.jellyfin)
}
