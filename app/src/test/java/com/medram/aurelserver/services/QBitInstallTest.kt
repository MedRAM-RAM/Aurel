package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Putting a new qBittorrent build in the place of the old one, and what its process is given to find. */
class QBitInstallTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(root: File, path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun theNewBuildReplacesTheOldOneAndLeavesNothingOfIt() {
        val prefix = tmp.newFolder("usr")
        file(prefix, "bin/qbittorrent-nox", "old")
        file(prefix, "bin/transmission-daemon", "other")
        file(prefix, "lib/qbittorrent/libc++_shared.so", "old")
        file(prefix, "lib/qbittorrent/python/lib/old.pyc", "old")
        file(prefix, "lib/qbittorrent/build", "old")
        val fresh = File(prefix, "lib/qbittorrent.new")
        file(fresh, "bin/qbittorrent-nox", "new")
        file(fresh, "lib/qbittorrent/libc++_shared.so", "new")
        file(fresh, "lib/qbittorrent/python/bin/python3", "new")

        QBit.replace(fresh, prefix, "sha")

        assertEquals("new", File(prefix, "bin/qbittorrent-nox").readText())
        assertEquals("new", File(prefix, "lib/qbittorrent/libc++_shared.so").readText())
        assertEquals("sha", File(prefix, "lib/qbittorrent/build").readText())
        assertTrue(File(prefix, "lib/qbittorrent/python/bin/python3").isFile)
        assertFalse(File(prefix, "lib/qbittorrent/python/lib/old.pyc").exists())
        assertFalse(File(prefix, "lib/qbittorrent.old").exists())
        assertEquals("other", File(prefix, "bin/transmission-daemon").readText())
    }

    @Test fun anIncompleteBuildDoesNotTouchTheInstalledOne() {
        val prefix = tmp.newFolder("usr")
        file(prefix, "bin/qbittorrent-nox", "old")
        file(prefix, "lib/qbittorrent/build", "old")
        val fresh = File(prefix, "lib/qbittorrent.new")
        file(fresh, "lib/qbittorrent/libc++_shared.so", "new")
        try {
            QBit.replace(fresh, prefix, "sha")
            fail("an archive without the program was accepted")
        } catch (_: IllegalStateException) {
        }
        assertEquals("old", File(prefix, "bin/qbittorrent-nox").readText())
        assertEquals("old", File(prefix, "lib/qbittorrent/build").readText())
    }

    @Test fun theFirstInstallNeedsNoOldOne() {
        val prefix = tmp.newFolder("usr")
        val fresh = File(prefix, "lib/qbittorrent.new")
        file(fresh, "bin/qbittorrent-nox", "new")
        file(fresh, "lib/qbittorrent/libc++_shared.so", "new")
        QBit.replace(fresh, prefix, "sha")
        assertEquals("new", File(prefix, "bin/qbittorrent-nox").readText())
        assertEquals("sha", File(prefix, "lib/qbittorrent/build").readText())
    }

    @Test fun aStartWaitsForAnOldOneThatIsStillEnding() {
        val old = file(tmp.newFolder("usr"), "bin/qbittorrent-nox", "#!/bin/sh\nsleep 1\n").apply { setExecutable(true) }
        val ending = ProcessBuilder(old.path).start()
        ProcessControl.awaitOldQbit()
        assertFalse(ending.isAlive)
    }

    @Test fun itFindsItsOwnPythonCertificatesAndAnEmptyTemporaryFolder() {
        val home = tmp.newFolder("home")
        val prefix = tmp.newFolder("usr")
        val lib = File(prefix, "lib/qbittorrent")
        val left = file(home, ".cache/qBittorrent/tmp/result.torrent", "left by a search")
        val env = mutableMapOf("PATH" to "/usr/bin", "TMPDIR" to "/cache/tmp", "SSL_CERT_FILE" to "/jellyfin/cert.pem")

        QBit.environment(env, home, prefix)
        assertEquals(File(lib, "python/bin").path + ":/usr/bin", env["PATH"])
        assertEquals(lib.path, env["LD_LIBRARY_PATH"])
        assertEquals("an older build uses Jellyfin's certificates", "/jellyfin/cert.pem", env["SSL_CERT_FILE"])
        assertEquals(File(home, ".cache/qBittorrent/tmp").path, env["TMPDIR"])
        assertTrue(File(env["TMPDIR"]!!).isDirectory)
        assertFalse(left.exists())

        file(lib, "cacert.pem", "roots")
        QBit.environment(env, home, prefix)
        assertEquals(File(lib, "cacert.pem").path, env["SSL_CERT_FILE"])
    }
}
