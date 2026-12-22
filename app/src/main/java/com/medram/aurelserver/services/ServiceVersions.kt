package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.gateway.GatewayInfo

/** The versions the services report themselves; one that is off or does not answer is left out. Blocking. */
object ServiceVersions {
    fun read(c: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun ask(id: String, version: () -> String?) {
            val v = try { version() } catch (_: Throwable) { null }
            if (!v.isNullOrBlank()) out[id] = v.trim()
        }
        ask("jellyfin") { GatewayInfo.publicInfo(refresh = true)?.optString("Version") }
        ask("radarr") { RadarrApi.get(c).status().optString("version") }
        ask("sonarr") { SonarrApi.get(c).status().optString("version") }
        ask("prowlarr") { ProwlarrApi.get(c).status().optString("version") }
        // Transmission adds its revision: "4.1.4 (abcdef)"
        ask("transmission") { TransmissionApi.get(c).sessionGet().optString("version").substringBefore(' ') }
        return out
    }
}
