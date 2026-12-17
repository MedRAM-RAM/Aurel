package com.medram.aurelserver.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ServiceChecksumsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val h1 = "79c97999edd1" + "0".repeat(52)
    private val h2 = "8bf3c336ebe0" + "1".repeat(52)

    private val radarr = """[
      {"version":"7.0.3.10918","filename":"Radarr.master.7.0.3.10918.linux-core-arm64.tar.gz",
       "url":"https://github.com/Radarr/Radarr/releases/download/v7.0.3.10918/Radarr.master.7.0.3.10918.linux-core-arm64.tar.gz","hash":"$h1"},
      {"version":"6.4.4.10685","url":"https://github.com/Radarr/Radarr/releases/download/v6.4.4.10685/Radarr.master.6.4.4.10685.linux-core-arm64.tar.gz","hash":"$h2"}]"""

    @Test fun servarrTakesTheNewestEntry() {
        val r = ServiceChecksums.parseServarr("radarr", radarr)!!
        assertEquals("7.0.3.10918", r.version)
        assertEquals(h1, r.sha256)
        assertTrue(r.url.endsWith("linux-core-arm64.tar.gz"))
    }

    @Test fun servarrSkipsEntriesWithoutHashAndRefusesForeignHosts() {
        val noHash = """[{"version":"9","url":"https://github.com/Radarr/Radarr/releases/download/v9/x.linux-core-arm64.tar.gz"},
            {"version":"8","url":"https://github.com/Radarr/Radarr/releases/download/v8/x.linux-core-arm64.tar.gz","hash":"$h2"}]"""
        assertEquals("8", ServiceChecksums.parseServarr("radarr", noHash)!!.version)
        val foreign = """[{"version":"9","url":"https://evil.example/Radarr.linux-core-arm64.tar.gz","hash":"$h1"}]"""
        assertNull(ServiceChecksums.parseServarr("radarr", foreign))
        // a Radarr file offered for Prowlarr is not accepted either
        assertNull(ServiceChecksums.parseServarr("prowlarr", radarr))
        val shortHash = """[{"version":"9","url":"https://github.com/Radarr/Radarr/releases/download/v9/x.linux-core-arm64.tar.gz","hash":"abc"}]"""
        assertNull(ServiceChecksums.parseServarr("radarr", shortHash))
    }

    @Test fun sonarrUsesTheV4StableArm64Archive() {
        val json = """{"v5-nightly":{"version":"5.0.0.1"},"v4-stable":{"version":"4.0.20.3014","linux":{"arm64":{"archive":{
            "url":"https://github.com/Sonarr/Sonarr/releases/download/v4.0.20.3014/Sonarr.main.4.0.20.3014.linux-arm64.tar.gz","hash":"${h2.uppercase()}"}}}}}"""
        val r = ServiceChecksums.parse("sonarr", json)!!
        assertEquals("4.0.20.3014", r.version)
        assertEquals(h2, r.sha256) // lower-cased
        assertNull(ServiceChecksums.parse("sonarr", """{"v4-stable":{"version":"4"}}"""))
    }

    @Test fun verifyAcceptsTheRightFileAndDeletesAWrongOne() {
        val f = tmp.newFile("a.tar.gz").apply { writeText("hello") }
        val sha = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        assertEquals(sha, ServiceChecksums.sha256(f))
        ServiceChecksums.verify(f, sha.uppercase())
        assertTrue(f.exists())
        try {
            ServiceChecksums.verify(f, h1)
            fail("a wrong checksum must throw")
        } catch (e: IllegalStateException) {
            assertNotNull(e.message)
        }
        assertFalse(f.exists())
    }
}
