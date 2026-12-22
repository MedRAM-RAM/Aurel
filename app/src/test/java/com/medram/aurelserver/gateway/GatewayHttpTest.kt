package com.medram.aurelserver.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class GatewayHttpTest {
    private val key = "abcdef0123456789abcd"

    @Test
    fun routesByLink() {
        assertEquals(GatewayHttp.Route.Bare, GatewayHttp.route("/"))
        assertEquals(GatewayHttp.Route.Bare, GatewayHttp.route("/System/Info/Public"))
        assertEquals(GatewayHttp.Route.Bare, GatewayHttp.route("/k/short/"))
        assertEquals(GatewayHttp.Route.AddSlash(key), GatewayHttp.route("/k/$key"))
        assertEquals(GatewayHttp.Route.Asset(key, "index.html"), GatewayHttp.route("/k/$key/"))
        assertEquals(GatewayHttp.Route.Asset(key, "index.html"), GatewayHttp.route("/k/$key/web/"))
        assertEquals(GatewayHttp.Route.Asset(key, "index.html"), GatewayHttp.route("/k/$key/web/index.html"))
        // the Jellyfin app asks for the bundle again with "?deferred=true"
        assertEquals(GatewayHttp.Route.Asset(key, "main.aurel.bundle.js"), GatewayHttp.route("/k/$key/main.aurel.bundle.js?deferred=true&ts=1"))
        assertEquals(GatewayHttp.Route.Asset(key, "hls.min.js"), GatewayHttp.route("/k/$key/hls.min.js"))
        assertEquals(GatewayHttp.Route.Api(key, "discover", "type=movie"), GatewayHttp.route("/k/$key/aurel/api/discover?type=movie"))
        assertEquals(GatewayHttp.Route.Proxy(key, "/Items?userId=1"), GatewayHttp.route("/k/$key/Items?userId=1"))
        assertEquals(GatewayHttp.Route.Proxy(key, "/System/Info/Public"), GatewayHttp.route("/k/$key/System/Info/Public"))
        // no path tricks into other assets
        assertEquals(GatewayHttp.Route.Proxy(key, "/../secret"), GatewayHttp.route("/k/$key/../secret"))
    }

    @Test
    fun dropsTokensFromQuery() {
        assertEquals("/Videos/1/stream?static=true", GatewayHttp.stripTokenParams("/Videos/1/stream?static=true&api_key=SECRET"))
        assertEquals("/Videos/1/master.m3u8?a=1&b=2", GatewayHttp.stripTokenParams("/Videos/1/master.m3u8?ApiKey=x&a=1&b=2"))
        assertEquals("/socket", GatewayHttp.stripTokenParams("/socket?api_key=x"))
        assertEquals("/Items", GatewayHttp.stripTokenParams("/Items"))
    }

    @Test
    fun signsAsTheLinkUser() {
        val client = HttpHead.parse(
            "GET /Items?api_key=placeholder HTTP/1.1\r\nHost: 192.168.1.5:8097\r\n" +
                "Authorization: MediaBrowser Client=\"Jellyfin Android\", Token=\"aurel-link\"\r\n" +
                "X-Emby-Token: aurel-link\r\nConnection: keep-alive\r\nAccept: application/json",
        )!!
        val auth = GatewayHttp.authHeader(GatewayHttp.Who("aurel-web-1", "Aurel Web (Ali)", "Aurel Web", "5.1.1"), "REAL")
        val up = GatewayHttp.upstreamRequest(client, "/Items?api_key=placeholder", auth, "127.0.0.1:8096")
        assertEquals("GET /Items HTTP/1.1", up.startLine)
        assertEquals("127.0.0.1:8096", up.header("Host"))
        assertEquals(auth, up.header("Authorization"))
        assertTrue(auth.endsWith("Token=\"REAL\""))
        assertNull(up.header("X-Emby-Token"))
        assertEquals("close", up.header("Connection"))
        assertEquals("application/json", up.header("Accept"))
    }

    @Test
    fun keepsWebSocketUpgrade() {
        val client = HttpHead.parse("GET /socket?deviceId=x HTTP/1.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: abc")!!
        val up = GatewayHttp.upstreamRequest(client, "/socket?deviceId=x", "MediaBrowser Token=\"t\"", "127.0.0.1:8096")
        assertEquals("Upgrade", up.header("Connection"))
        assertEquals("websocket", up.header("Upgrade"))
        assertEquals("abc", up.header("Sec-WebSocket-Key"))
    }

    @Test
    fun redirectsStayUnderTheLink() {
        val res = HttpHead.parse("HTTP/1.1 302 Found\r\nLocation: /web/index.html\r\nKeep-Alive: timeout=5")!!
        val out = GatewayHttp.downstreamResponse(res, key)
        assertEquals("/k/$key/web/index.html", out.header("Location"))
        assertEquals("close", out.header("Connection"))
        assertNull(out.header("Keep-Alive"))
        val ws = GatewayHttp.downstreamResponse(HttpHead.parse("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade")!!, key)
        assertEquals("Upgrade", ws.header("Connection"))
    }

    @Test
    fun helloNeedsNoLink() {
        assertEquals(GatewayHttp.Route.Hello, GatewayHttp.route("/aurel/hello"))
        assertEquals(GatewayHttp.Route.Hello, GatewayHttp.route("/aurel/hello?x=1"))
    }

    @Test
    fun signInThroughALinkIsAnsweredByTheGateway() {
        assertEquals(GatewayHttp.Local.SIGN_IN, GatewayHttp.localCall("POST", "/Users/AuthenticateByName"))
        assertEquals(GatewayHttp.Local.SIGN_IN, GatewayHttp.localCall("POST", "/Users/AuthenticateWithQuickConnect"))
        assertEquals(GatewayHttp.Local.QC_ENABLED, GatewayHttp.localCall("GET", "/QuickConnect/Enabled"))
        assertEquals(GatewayHttp.Local.QC_INITIATE, GatewayHttp.localCall("POST", "/QuickConnect/Initiate"))
        assertEquals(GatewayHttp.Local.QC_STATE, GatewayHttp.localCall("GET", "/QuickConnect/Connect?secret=abc"))
        assertEquals(GatewayHttp.Local.NONE, GatewayHttp.localCall("POST", "/QuickConnect/Authorize?code=1"))
        assertEquals(GatewayHttp.Local.NONE, GatewayHttp.localCall("GET", "/Users/Me"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/QuickConnect/Authorize?code=1"))
    }

    @Test
    fun guardsAdministration() {
        assertEquals(GatewayHttp.Guard.FAKE_OK, GatewayHttp.guard("POST", "/Sessions/Logout"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/System/Restart"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/Users/abc/Password"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/Users/AuthenticateByName"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("DELETE", "/Items/abc"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/Auth/Keys?app=x"))
        assertEquals(GatewayHttp.Guard.FORBID, GatewayHttp.guard("POST", "/System/Configuration"))
        assertEquals(GatewayHttp.Guard.PASS, GatewayHttp.guard("GET", "/System/Configuration"))
        assertEquals(GatewayHttp.Guard.PASS, GatewayHttp.guard("POST", "/Sessions/Playing/Progress"))
        assertEquals(GatewayHttp.Guard.PASS, GatewayHttp.guard("POST", "/UserPlayedItems/abc?userId=1"))
        assertEquals(GatewayHttp.Guard.PASS, GatewayHttp.guard("POST", "/Items/abc/PlaybackInfo"))
        assertEquals(GatewayHttp.Guard.PASS, GatewayHttp.guard("GET", "/Users/Me"))
    }

    @Test
    fun readsHeadAndKeepsBodyStart() {
        val raw = "POST /x HTTP/1.1\r\nContent-Length: 4\r\n\r\nbody".toByteArray()
        val (head, rest) = HttpHead.read(ByteArrayInputStream(raw))!!
        assertEquals("POST", head.method)
        assertEquals("/x", head.target)
        assertEquals("body", String(rest))
        assertNull(HttpHead.read(ByteArrayInputStream("GET / HTTP/1.1\r\n".toByteArray())))
        assertFalse(head.isUpgrade)
    }

    @Test
    fun cleansHeaderValues() {
        val a = GatewayHttp.authHeader(GatewayHttp.Who("id\"\r\nX: y", "هاتف", "app", "1"), null)
        assertFalse(a.contains("\r") || a.contains("\n"))
        assertFalse(a.contains("Token="))
        assertEquals("MediaBrowser Client=\"app\", Device=\"%D9%87%D8%A7%D8%AA%D9%81\", DeviceId=\"idX: y\", Version=\"1\"", a)
    }

    private fun who(vararg header: String) = GatewayHttp.who(HttpHead.parse("GET /Items HTTP/1.1\r\n" + header.joinToString("\r\n"))!!)

    @Test
    fun readsWhichAppAsks() {
        assertEquals(
            GatewayHttp.Who("ab%2Bc", "Ram%27s%20TV", "Aurel%20Player", "2.5.0"),
            who("Authorization: MediaBrowser Client=\"Aurel%20Player\", Version=\"2.5.0\", DeviceId=\"ab%2Bc\", Device=\"Ram%27s%20TV\", Token=\"aurel-link\""),
        )
        // Older apps: another header, another scheme name, no quotation marks, a comma inside a value.
        assertEquals(
            GatewayHttp.Who("tv", "TV, upstairs", "Kodi", "1.0"),
            who("X-Emby-Authorization: Emby client=Kodi, device=\"TV, upstairs\", deviceid=tv"),
        )
        assertEquals("Player", who("Authorization: MediaBrowser DeviceId=\"x\", Device=\"\"")!!.device)
    }

    @Test
    fun withoutADeviceIdNobodyIsNamed() {
        assertNull(who("Accept: */*"))
        assertNull(who("Authorization: MediaBrowser Client=\"x\", Token=\"aurel-link\""))
        assertNull(who("Authorization: Basic abc"))
        assertNull(who("Authorization: MediaBrowser DeviceId=\"${"x".repeat(600)}\""))
    }

    @Test
    fun aDeviceNameInArabicIsRead() {
        val raw = "GET /Items HTTP/1.1\r\nAuthorization: MediaBrowser DeviceId=\"x\", Device=\"هاتف\"\r\n\r\n".toByteArray()
        assertEquals("هاتف", GatewayHttp.who(HttpHead.read(ByteArrayInputStream(raw))!!.first)!!.device)
    }
}
