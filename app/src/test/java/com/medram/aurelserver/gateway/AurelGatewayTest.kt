package com.medram.aurelserver.gateway

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.util.Collections

/** The gateway on real sockets, with a fake Jellyfin on 127.0.0.1:8096. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AurelGatewayTest {
    private val key = "0123456789abcdef0123456789abcdef01234567"
    private lateinit var ctx: Context
    private var upstream: ServerSocket? = null
    private val seen = Collections.synchronizedList(ArrayList<Pair<HttpHead, String>>())

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("aurel_gateway", Context.MODE_PRIVATE).edit()
            .putString("links", "[{\"key\":\"$key\",\"userId\":\"u1\",\"userName\":\"Ali\"}]")
            .putString("tok_$key", "REALTOKEN")
            .commit()
        val up = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress("127.0.0.1", 8096)) }
        } catch (_: Throwable) { null }
        assumeTrue("port 8096 is busy", up != null)
        upstream = up
        Thread {
            while (!up!!.isClosed) {
                val s = try { up.accept() } catch (_: Throwable) { break }
                Thread {
                    s.use { sock ->
                        val (head, early) = HttpHead.read(sock.getInputStream()) ?: return@Thread
                        val len = head.header("Content-Length")?.toInt() ?: 0
                        val body = java.io.ByteArrayOutputStream().apply { write(early) }
                        while (body.size() < len) {
                            val b = ByteArray(len - body.size())
                            val n = sock.getInputStream().read(b)
                            if (n < 0) break
                            body.write(b, 0, n)
                        }
                        seen += head to body.toString("UTF-8")
                        val payload = if (head.target.startsWith("/Videos/big")) ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
                        else "{\"ok\":true,\"got\":${body.size()}}".toByteArray()
                        val out = sock.getOutputStream()
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        out.write(payload)
                        out.flush()
                    }
                }.start()
            }
        }.start()
        AurelGateway.start(ctx)
        assumeTrue("port 8097 is busy", AurelGateway.isRunning)
    }

    @After
    fun tearDown() {
        AurelGateway.stop()
        upstream?.close()
    }

    private fun call(path: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): Triple<Int, ByteArray, HttpURLConnection> {
        val c = URL("http://127.0.0.1:8097$path").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 10000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val bytes = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Triple(code, bytes, c)
    }

    @Test
    fun servesThePageOnlyForAKnownLink() {
        val (code, body) = call("/k/$key/")
        assertEquals(200, code)
        assertTrue(String(body).contains("main.aurel.bundle.js"))
        assertEquals(302, call("/k/$key").first)
        assertEquals(404, call("/k/ffffffffffffffffffffffff/").first)
        assertEquals(404, call("/k/ffffffffffffffffffffffff/Items").first)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun passesCallsSignedAsTheLinkUser() {
        val (code, body) = call("/k/$key/Items?userId=u1&api_key=aurel-link", headers = mapOf("Authorization" to "MediaBrowser Client=\"x\", Token=\"aurel-link\""))
        assertEquals(200, code)
        assertTrue(String(body).contains("\"ok\":true"))
        val head = seen.single().first
        assertEquals("/Items?userId=u1", head.target)
        val auth = head.header("Authorization")!!
        assertTrue(auth, auth.contains("Token=\"REALTOKEN\""))
        assertFalse(auth.contains("aurel-link"))
    }

    @Test
    fun forwardsRequestBodies() {
        val json = "{\"ItemId\":\"abc\",\"PositionTicks\":123}"
        val (code, body) = call("/k/$key/Sessions/Playing/Progress", "POST", json)
        assertEquals(200, code)
        assertEquals(json, seen.single().second)
        assertTrue(String(body).contains("\"got\":${json.length}"))
    }

    @Test
    fun streamsLargeResponses() {
        val (code, body) = call("/k/$key/Videos/big/stream?static=true")
        assertEquals(200, code)
        assertEquals(2 * 1024 * 1024, body.size)
        assertEquals((12345 % 251).toByte(), body[12345])
    }

    @Test
    fun keepsTheLinkSessionOnLogout() {
        assertEquals(204, call("/k/$key/Sessions/Logout", "POST", "").first)
        assertEquals(403, call("/k/$key/System/Restart", "POST", "").first)
        assertTrue(seen.isEmpty())
    }
}
