package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QBitConfTest {
    private val hash = "@ByteArray(c2FsdA==:a2V5)"

    @Test fun freshConfigPutsTheLoginUnderPreferences() {
        val out = QBitConf(QBit.conf("", "me", hash))
        assertEquals("\"me\"", out["[Preferences]", "WebUI\\Username"])
        assertEquals("\"$hash\"", out["[Preferences]", "WebUI\\Password_PBKDF2"])
        assertEquals("9092", out["[Preferences]", "WebUI\\Port"])
        assertEquals("true", out["[LegalNotice]", "Accepted"])
    }

    @Test fun oldWebUiGroupIsDroppedAndOtherSettingsKept() {
        val old = """
            [BitTorrent]
            Session\DefaultSavePath=/data/torrents

            [Preferences]
            WebUI\Username=admin
            General\Locale=en

            [WebUI]
            Username="old"
            Port=9092
        """.trimIndent()
        val text = QBit.conf(old, "me", hash)
        assertFalse(text.contains("[WebUI]"))
        assertFalse(text.contains("Username=admin"))
        val out = QBitConf(text)
        assertEquals("/data/torrents", out["[BitTorrent]", "Session\\DefaultSavePath"])
        assertEquals("en", out["[Preferences]", "General\\Locale"])
        assertEquals("\"me\"", out["[Preferences]", "WebUI\\Username"])
        assertEquals(1, text.lines().count { it.startsWith("WebUI\\Username=") })
    }

    @Test fun quotesAndBackslashesInTheUsernameAreEscaped() {
        val text = QBit.conf("", "a\"b\\c", hash)
        assertTrue(text.contains("WebUI\\Username=\"a\\\"b\\\\c\""))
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
