package com.medram.aurelserver.services

import android.content.Context
import com.medram.aurelserver.AurelApplication
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController.State
import com.medram.aurelserver.ui.home.ErrorDiagnosis
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket

/** A service whose port is taken by another app gets a free one, and every address and config follows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PortsTest {
    private val other = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(0)) }
    private val taken = other.localPort

    private fun clear() {
        AurelApplication.getInstance()?.getSharedPreferences("service_ports", Context.MODE_PRIVATE)?.edit()?.clear()?.commit()
    }

    @Before fun setUp() {
        assertNotNull(AurelApplication.getInstance())
        clear()
    }

    @After fun tearDown() {
        other.close()
        clear()
    }

    @Test fun usualPortsUntilOneIsChanged() {
        assertEquals(8096, Ports.jellyfin)
        Ports.set(Ports.JELLYFIN, 18096)
        assertEquals(18096, Ports.jellyfin)
        assertEquals("jellyfin", Ports.serviceOn(18096))
        assertNull(Ports.serviceOn(8096))
        assertTrue(Ports.relink)
        assertTrue("a port the user chose is no news", Ports.moves().isEmpty())
    }

    @Test fun takenPortMovesToAFreeOneAndIsToldOnce() {
        assertFalse(Ports.isFree(taken))
        Ports.set(Ports.RADARR, taken)
        val move = Ports.move(Ports.RADARR)!!
        assertEquals(taken, move.from)
        assertEquals(move.to, Ports.radarr)
        assertTrue(Ports.isFree(move.to))
        assertEquals(listOf(Ports.RADARR), Ports.moves().map { it.key })
        Ports.told(Ports.moves())
        assertTrue(Ports.moves().isEmpty())
        assertEquals(move.to, Ports.radarr)
    }

    @Test fun jellyfinDoesNotTakeThePortOfTheWatchLinks() {
        assertTrue(Ports.next(Ports.JELLYFIN)!! > Ports.gateway)
    }

    @Test fun numbersThatCannotBeUsedAreRefused() {
        for (bad in listOf(null, 0, 80, 70000, 6667, Ports.sonarr, 7070, taken)) assertNotNull("$bad", Ports.refusal(Ports.JELLYFIN, bad))
        val free = ServerSocket(0).use { it.localPort }
        assertNull(Ports.refusal(Ports.JELLYFIN, free))
    }

    @Test fun configsGetThePort() {
        assertEquals("<Config><Port>7879</Port></Config>", ServiceConfig.withPort("<Config><Port>7878</Port></Config>", 7879))
        assertTrue("<Port>7879</Port>" in ServiceConfig.withPort("<Config></Config>", 7879))
        val xml = "<NetworkConfiguration><InternalHttpPort>8096</InternalHttpPort><InternalHttpsPort>8920</InternalHttpsPort></NetworkConfiguration>"
        val out = JellyfinBootstrapper.withPort(xml, 8098)
        assertTrue("<InternalHttpPort>8098</InternalHttpPort>" in out)
        assertTrue("<PublicHttpPort>8098</PublicHttpPort>" in out)
        assertTrue("<InternalHttpsPort>8920</InternalHttpsPort>" in out)
        val dir = File.createTempFile("ports", "").apply { delete() }
        val file = File(dir, "Radarr/config.xml").apply { parentFile!!.mkdirs(); writeText("<Config>\n  <Port>7878</Port>\n</Config>\n") }
        Ports.set(Ports.RADARR, 17878)
        ServiceConfig.sanitizeConfigXml(file)
        assertTrue("<Port>17878</Port>" in file.readText())
        dir.deleteRecursively()
    }

    @Test fun clientsAndLinksUseThePort() {
        Ports.set(Ports.TRANSMISSION, 19091)
        Ports.set(Ports.PROWLARR, 19696)
        assertTrue("\"value\":19091" in ArrApi.transmissionClientJson(true, "/x"))
        assertTrue("http://127.0.0.1:19696" in ArrApi.prowlarrAppJson("Radarr", "http://127.0.0.1:7878", "k", "RadarrSettings"))
        assertEquals("/api/v1", ArrApi.prefix(19696))
    }

    @Test fun anotherJellyfinIsNotOurs() {
        val body = """{"ProductName":"Jellyfin Server","Id":"0a1b2c3d4e5f60718293a4b5c6d7e8f9"}"""
        assertTrue(JellyfinIdentity.isOurs(body, "0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9"))
        assertFalse(JellyfinIdentity.isOurs(body, "ffffffffffffffffffffffffffffffff"))
        assertFalse("a server that never started has no id", JellyfinIdentity.isOurs(body, null))
        assertFalse(JellyfinIdentity.isOurs("not json", "ff"))
    }

    @Test fun onlyATakenPortIsCalledOne() {
        assertTrue(ErrorDiagnosis.diagnose(State.FAILED, "PORT_CONFLICT: Port 8096 is used by another app", 9000).port)
        assertFalse(ErrorDiagnosis.diagnose(State.FAILED, "STARTUP TIMEOUT (Process did not open port within 90s)", 9000).port)
    }
}
