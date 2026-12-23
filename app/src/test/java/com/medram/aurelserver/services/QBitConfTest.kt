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

    @Test fun phoneDefaultsAreFilledInAndAChoiceMadeInQBittorrentStays() {
        val fresh = QBitConf(QBit.conf("", "me", hash))
        assertEquals("SimplePreadPwrite", fresh["[BitTorrent]", "Session\\DiskIOType"])
        assertEquals("1", fresh["[BitTorrent]", "Session\\SaveResumeDataInterval"])
        assertEquals("10", fresh["[BitTorrent]", "Session\\ShutdownTimeout"])
        assertEquals("60", fresh["[WebUI]", "BanDuration"])

        val chosen = """
            [BitTorrent]
            Session\DiskIOType=Posix

            [WebUI]
            BanDuration=3600
        """.trimIndent()
        var text = QBit.conf(chosen, "me", hash)
        val out = QBitConf(text)
        assertEquals("Posix", out["[BitTorrent]", "Session\\DiskIOType"])
        assertEquals("1", out["[BitTorrent]", "Session\\SaveResumeDataInterval"])
        assertEquals("3600", out["[WebUI]", "BanDuration"])
        assertEquals("10", out["[WebUI]", "MaxAuthenticationFailCount"])
        // Every start writes the file again: it must not grow.
        repeat(3) { text = QBit.conf(text, "me", hash) }
        assertEquals(1, text.lines().count { it.startsWith("BanDuration=") })
        assertEquals(1, text.lines().count { it.startsWith("Session\\DiskIOType=") })
        assertEquals(text, QBit.conf(text, "me", hash))
    }

    /** Someone who typed a path to look for Python before it shipped would keep the search broken. */
    @Test fun aPythonPathSetByHandIsDropped() {
        val old = "[Preferences]\nSearch\\pythonExecutablePath=/data/data/com.termux/files/usr/bin/python\nSearch\\SearchEnabled=true\n"
        val text = QBit.conf(old, "me", hash)
        assertFalse(text.contains("pythonExecutablePath"))
        assertTrue(text.contains("Search\\SearchEnabled=true"))
    }

    /** The app's log says so at every start on Android, although nothing failed; a port that really fails is shown. */
    @Test fun onlyTheMissingRoutesAreNoError() {
        fun failed(port: String, why: String) = "Failed to listen on IP. IP: \"0.0.0.0\". Port: \"$port\". Reason: \"$why\""
        assertTrue(QBit.falseAlarm(failed("TCP/0", "Operation not supported on transport endpoint")))
        assertFalse(QBit.falseAlarm(failed("TCP/6881", "Address already in use")))
        assertFalse(QBit.falseAlarm(failed("TCP/0", "Permission denied")))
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
