package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QBitConfTest {
    private val hash = "@ByteArray(c2FsdA==:a2V5)"

    @Test fun freshConfigPutsTheLoginUnderWebUi() {
        val out = QBitConf(QBit.conf("", "me", hash))
        assertEquals("\"me\"", out["[WebUI]", "Username"])
        assertEquals("\"$hash\"", out["[WebUI]", "Password_PBKDF2"])
        assertEquals("9092", out["[WebUI]", "Port"])
        assertEquals("true", out["[LegalNotice]", "Accepted"])
    }

    @Test fun oldPreferencesLoginIsDroppedAndOtherSettingsKept() {
        // What qBittorrent writes after its first run, plus the keys 5.0.36-5.0.39 put under [Preferences].
        val old = """
            [BitTorrent]
            Session\DefaultSavePath=/data/torrents

            [Meta]
            MigrationVersion=12

            [Preferences]
            WebUI\Username="me"
            WebUI\Password_PBKDF2="@ByteArray(old)"
            General\Locale=en

            [WebUI]
            Username="old"
            Password_PBKDF2="@ByteArray(stale)"
            HostHeaderValidation=true
        """.trimIndent()
        val text = QBit.conf(old, "me", hash)
        assertFalse(text.contains("WebUI\\"))
        assertFalse(text.contains("stale"))
        val out = QBitConf(text)
        assertEquals("/data/torrents", out["[BitTorrent]", "Session\\DefaultSavePath"])
        assertEquals("en", out["[Preferences]", "General\\Locale"])
        assertEquals("true", out["[WebUI]", "HostHeaderValidation"])
        assertEquals("\"me\"", out["[WebUI]", "Username"])
        assertEquals("\"$hash\"", out["[WebUI]", "Password_PBKDF2"])
        assertEquals(1, text.lines().count { it.startsWith("Username=") })
        assertEquals(1, text.lines().count { it == "[WebUI]" })
    }

    @Test fun quotesAndBackslashesInTheUsernameAreEscaped() {
        val text = QBit.conf("", "a\"b\\c", hash)
        assertTrue(text.contains("Username=\"a\\\"b\\\\c\""))
    }

    /** Minimal ini reader: group -> key -> value. */
    private class QBitConf(text: String) {
        private val map = HashMap<String, String>()
        init {
            var group = ""
            for (l in text.lines()) {
                val t = l.trim()
                if (t.startsWith("[")) group = t
                else if ('=' in t) map["$group|${t.substringBefore('=')}"] = t.substringAfter('=')
            }
        }
        operator fun get(group: String, key: String) = map["$group|$key"]
    }
}
