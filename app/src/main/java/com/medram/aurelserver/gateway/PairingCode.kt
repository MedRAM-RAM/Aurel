package com.medram.aurelserver.gateway

/** No host or credential in a QR. Only the local Jellyfin instance can approve it. */
internal data class PairingCode(val digits: String, val serverId: String) {
    fun matches(id: String) = serverId.isEmpty() || serverId.equals(id, ignoreCase = true)

    companion object {
        private val format = Regex("""aurel://pair/([0-9]{6})(?:\?server=([A-Za-z0-9_-]{1,128}))?""")

        // The original player (2.1.2) omits the server id.
        fun parse(raw: String?): PairingCode? {
            val match = format.matchEntire(raw ?: return null) ?: return null
            return PairingCode(match.groupValues[1], match.groupValues[2])
        }

        fun manual(raw: String): PairingCode? {
            val digits = raw.trim().map { it.digitToIntOrNull() ?: return null }.joinToString("")
            return if (digits.length == 6) PairingCode(digits, "") else null
        }
    }
}
