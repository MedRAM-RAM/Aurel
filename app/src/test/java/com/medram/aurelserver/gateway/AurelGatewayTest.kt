package com.medram.aurelserver.gateway

import android.content.Context
import com.medram.aurelserver.services.JellyfinLibraryClient
import com.medram.aurelserver.services.LibraryPrefs
import org.json.JSONObject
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The gateway on real sockets, with a fake Jellyfin on 127.0.0.1:8096 that signs apps in and out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AurelGatewayTest {
    private val key = "0123456789abcdef0123456789abcdef01234567"
    private lateinit var ctx: Context
    private var upstream: ServerSocket? = null
    private val seen = Collections.synchronizedList(ArrayList<Pair<HttpHead, String>>())
    /** Tokens the fake Jellyfin gave out and still takes, with the device each belongs to. */
    private val valid = ConcurrentHashMap<String, String>()
    private val gone = Collections.synchronizedList(ArrayList<String>())
    private val given = AtomicInteger()
    @Volatile private var signsIn = true

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("aurel_gateway", Context.MODE_PRIVATE).edit()
            .putString("links", "[{\"key\":\"$key\",\"userId\":\"u1\",\"userName\":\"Ali\"}]")
            .putString("tok_$key", "REALTOKEN")
            .commit()
        valid["REALTOKEN"] = "aurel-web-" + key.take(10)
        LibraryPrefs.setToken(ctx, "ADMIN")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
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
                        val (status, text) = answer(head, body.toString("UTF-8"))
                        val payload = if (head.target.startsWith("/Videos/big")) ByteArray(2 * 1024 * 1024) { (it % 251).toByte() } else text.toByteArray()
                        val out = sock.getOutputStream()
                        out.write(("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray())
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
        // These objects outlive a test.
        for (name in listOf("token", "adminKey")) JellyfinLibraryClient::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
        GatewayLinks::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(null, null)
        (GatewayLinks::class.java.getDeclaredField("tokens").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        GatewayCallers.forget()
    }

    private fun field(head: HttpHead, name: String) = Regex("$name=\"([^\"]*)\"").find(head.header("Authorization").orEmpty())?.groupValues?.get(1).orEmpty()

    /** A small Jellyfin: Quick Connect sign-in, one token per device, and 401 for a token it does not know. */
    private fun answer(head: HttpHead, body: String): Pair<Int, String> {
        val token = field(head, "Token")
        return when (head.target.substringBefore('?')) {
            "/QuickConnect/Enabled" -> 200 to "true"
            "/QuickConnect/Initiate" -> if (signsIn) 200 to "{\"Secret\":\"s\",\"Code\":\"123456\"}" else 401 to "{}"
            "/QuickConnect/Authorize" -> 200 to (token == "ADMIN").toString()
            "/Users/AuthenticateWithQuickConnect" -> {
                val t = "T" + given.incrementAndGet()
                valid[t] = field(head, "DeviceId")
                200 to "{\"AccessToken\":\"$t\"}"
            }
            "/Sessions/Logout" -> 204 to "".also { gone += token; valid -= token }
            "/System/Info/Public" -> 200 to "{\"Id\":\"srv\",\"ServerName\":\"Home\"}"
            "/Devices" -> 200 to devices
            "/Users" -> if (token == "ADMIN") 200 to users.toString() else 401 to "{}"
            "/Users/New" -> {
                val id = "%032x".format(users.length() + 160)
                users.put(JSONObject(body).put("Id", id).put("Policy", JSONObject()))
                200 to JSONObject().put("Id", id).toString()
            }
            "/Users/Me" -> if (token == "ADMIN" || valid.containsKey(token)) 200 to me else 401 to "{}"
            else -> if (token == "ADMIN" || valid.containsKey(token)) 200 to "{\"ok\":true,\"got\":${body.toByteArray().size}}" else 401 to "{}"
        }
    }

    private var devices = "{}"
    private val users = org.json.JSONArray("""[{"Id":"u1","Name":"Ali","Policy":{"IsAdministrator":true,"EnableAllFolders":false,"EnabledFolders":["f1"],"EnableContentDeletion":true}}]""")
    private var me = "{\"ok\":true}"

    /** The header an app signs its requests with, the way Jellyfin's own SDK writes it. */
    private fun app(id: String, device: String = "Phone") =
        mapOf("Authorization" to "MediaBrowser Client=\"Aurel%20Player\", Version=\"2.5.0\", DeviceId=\"$id\", Device=\"$device\", Token=\"aurel-link\"")

    /** What reached the library itself, without the sign-in calls. */
    private fun reached(path: String = "/Items") = seen.map { it.first }.filter { it.target.substringBefore('?') == path }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!ok()) {
            assertTrue(what, System.nanoTime() < end)
            Thread.sleep(20)
        }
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

    /** An app waits a few seconds for this answer, and a phone can need longer to sign somebody in. */
    @Test
    fun saysWhoItIsWithoutSigningAnyoneIn() {
        GatewayLinks.invalidate(ctx, GatewayLinks.byKey(ctx, key)!!, GatewayLinks.byKey(ctx, key)!!.own, "REALTOKEN")
        val (code, body) = call("/k/$key/System/Info/Public", headers = app("tv"))
        assertEquals(200, code)
        assertTrue(String(body).contains("\"Id\":\"srv\""))
        assertEquals(listOf("/System/Info/Public"), seen.map { it.first.target })
    }

    @Test
    fun aGuestGetsAProfileOfTheirOwnWithTheSameLibrariesAndNoPower() {
        val (code, body) = call("/k/$key/aurel/api/person", "POST", "{\"name\":\" Sara \"}", app("tv"))
        assertEquals(200, code)
        val answer = JSONObject(String(body))
        assertEquals("Sara", answer.getString("user"))
        val link = GatewayLinks.byKey(ctx, answer.getString("key"))!!
        assertFalse(link.userId == "u1")
        val policy = JSONObject(seen.single { it.first.target == "/Users/${link.userId}/Policy" }.second)
        assertFalse(policy.getBoolean("IsAdministrator"))
        assertFalse(policy.getBoolean("EnableContentDeletion"))
        assertEquals("[\"f1\"]", policy.getJSONArray("EnabledFolders").toString())
        // The same name again is another person.
        assertEquals("Sara 2", JSONObject(String(call("/k/$key/aurel/api/person", "POST", "{\"name\":\"sara\"}", app("tv")).second)).getString("user").replaceFirstChar { it.uppercase() })
    }

    @Test
    fun theOwnerCanKeepGuestsFromAddingThemselves() {
        GatewayPeople.setOpen(ctx, false)
        assertEquals(403, call("/k/$key/aurel/api/person", "POST", "{\"name\":\"Sara\"}", app("tv")).first)
        GatewayPeople.setOpen(ctx, true)
        assertEquals(400, call("/k/$key/aurel/api/person", "POST", "{\"name\":\" /\"}", app("tv")).first)
        assertTrue(seen.none { it.first.target == "/Users/New" })
    }

    @Test
    fun onlyAPersonMadeHereCanBeRemovedHere() {
        assertFalse(GatewayPeople.remove(ctx, "u1"))
        val link = GatewayPeople.add(ctx, "سارة", "u1")
        assertEquals("سارة", link.userName)
        assertTrue(GatewayPeople.remove(ctx, link.userId))
        assertEquals(null, GatewayLinks.byKey(ctx, link.key))
        assertTrue(seen.any { it.first.method == "DELETE" && it.first.target == "/Users/${link.userId}" })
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

    @Test
    fun everyAppOnALinkIsADeviceOfItsOwn() {
        assertEquals(200, call("/k/$key/Items", headers = app("phone", "%D9%87%D8%A7%D8%AA%D9%81")).first)
        assertEquals(200, call("/k/$key/Items", headers = app("tv", "Living room")).first)
        assertEquals(200, call("/k/$key/Items").first)
        val (phone, tv, page) = reached()
        assertEquals("phone", field(phone, "DeviceId"))
        assertEquals("%D9%87%D8%A7%D8%AA%D9%81", field(phone, "Device"))
        assertEquals("Aurel%20Player", field(phone, "Client"))
        assertEquals("tv", field(tv, "DeviceId"))
        assertEquals("aurel-web-0123456789", field(page, "DeviceId"))
        assertEquals("phone", valid[field(phone, "Token")])
        assertEquals("tv", valid[field(tv, "Token")])
        assertEquals("REALTOKEN", field(page, "Token"))
        assertTrue(seen.none { it.first.encode().toString(Charsets.UTF_8).contains("aurel-link") })
    }

    @Test
    fun anAppSignsInOnlyOnce() {
        repeat(3) { call("/k/$key/Items", headers = app("phone")) }
        assertEquals(1, given.get())
        assertEquals(1, reached().map { field(it, "Token") }.distinct().size)
        // Its token is still known after the app was closed and opened again.
        val saved = ctx.getSharedPreferences("aurel_gateway", Context.MODE_PRIVATE).getString("apps_$key", "")
        assertEquals("{\"phone\":\"T1\"}", saved)
    }

    @Test
    fun anAppThatIsTurnedAwaySharesTheLinksDevice() {
        signsIn = false
        repeat(2) { assertEquals(200, call("/k/$key/Items", headers = app("phone")).first) }
        assertEquals(listOf("aurel-web-0123456789"), reached().map { field(it, "DeviceId") }.distinct())
        assertEquals(1, reached("/QuickConnect/Initiate").size)

        signsIn = true
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        call("/k/$key/Items", headers = app("phone"))
        assertEquals("phone", field(reached().last(), "DeviceId"))
    }

    @Test
    fun aTokenJellyfinDroppedIsRenewedForItsAppOnly() {
        call("/k/$key/Items", headers = app("phone"))
        call("/k/$key/Items", headers = app("tv"))
        valid -= "T1"
        assertEquals(200, call("/k/$key/Items", headers = app("phone")).first)
        assertEquals("T3", field(reached().last(), "Token"))
        call("/k/$key/Items", headers = app("tv"))
        assertEquals("T2", field(reached().last(), "Token"))
        assertEquals(3, given.get())
    }

    @Test
    fun aNewLinkSignsOutEveryAppOfTheOldOne() {
        call("/k/$key/Items", headers = app("phone"))
        call("/k/$key/Items", headers = app("tv"))
        val fresh = GatewayLinks.ensure(ctx, "u1", "Ali", renew = true)
        until("signed out: $gone") { gone.size == 3 }
        assertEquals(setOf("REALTOKEN", "T1", "T2"), gone.toSet())
        assertEquals(404, call("/k/$key/Items", headers = app("phone")).first)
        assertEquals(200, call("/k/${fresh.key}/Items", headers = app("phone")).first)
        assertEquals("T3", field(reached().last(), "Token"))
    }

    @Test
    fun theAppUnusedForLongestMakesWay() {
        for (i in 1..24) call("/k/$key/Items", headers = app("app$i"))
        call("/k/$key/Items", headers = app("app1"))
        call("/k/$key/Items", headers = app("app25"))
        until("signed out: $gone") { gone.isNotEmpty() }
        assertEquals(listOf("T2"), gone.toList())
        call("/k/$key/Items")
        assertEquals("REALTOKEN", field(reached().last(), "Token"))
    }

    @Test
    fun theLiveConnectionBelongsToItsDevice() {
        Socket("127.0.0.1", 8097).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write(("GET /k/$key/socket HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Authorization: ${app("tv").values.single()}\r\n\r\n").toByteArray())
            assertEquals(200, HttpHead.read(s.getInputStream())!!.first.status)
        }
        val head = reached("/socket").single()
        assertEquals("tv", field(head, "DeviceId"))
        assertEquals("websocket", head.header("Upgrade"))
    }

    @Test
    fun signInThroughALinkNamesTheAppThatAsked() {
        assertTrue(String(call("/aurel/hello").second).contains("\"Devices\":true"))
        val (code, body) = call("/k/$key/QuickConnect/Initiate", "POST", "", app("tv"))
        assertEquals(200, code)
        assertEquals("tv", JSONObject(String(body)).getString("DeviceId"))
        assertEquals(200, call("/k/$key/Users/AuthenticateWithQuickConnect", "POST", "{\"Secret\":\"x\"}", app("tv")).first)
        assertEquals("tv", field(reached("/Users/Me").single(), "DeviceId"))
    }

    private fun account(token: String) = mapOf("Authorization" to "MediaBrowser Client=\"Aurel%20Player\", Version=\"2.7.0\", DeviceId=\"tv\", Device=\"TV\", Token=\"$token\"")

    @Test
    fun anAccountUsesTheApiWithItsOwnToken() {
        me = "{\"Id\":\"u9\",\"Name\":\"Sara\",\"Policy\":{\"IsAdministrator\":true}}"
        valid["ACCOUNT"] = "tv"
        val (code, body) = call("/aurel/api/info", headers = account("ACCOUNT"))
        assertEquals(200, code)
        val info = JSONObject(String(body))
        assertEquals("Sara", info.getString("userName"))
        assertTrue(info.getBoolean("manage"))
        assertEquals("ACCOUNT", field(reached("/Users/Me").single(), "Token"))
        // Jellyfin is asked again only after some minutes.
        call("/aurel/api/info", headers = account("ACCOUNT"))
        assertEquals(1, reached("/Users/Me").size)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        valid -= "ACCOUNT"
        assertEquals(401, call("/aurel/api/info", headers = account("ACCOUNT")).first)
    }

    @Test
    fun nobodyElseUsesTheApi() {
        assertEquals(401, call("/aurel/api/info").first)
        assertEquals(401, call("/aurel/api/info", headers = account("WRONG")).first)
        assertEquals(401, call("/aurel/api/downloads", headers = account("aurel-link")).first)
        assertEquals(404, call("/k/ffffffffffffffffffffffff/aurel/api/info").first)
    }

    @Test
    fun theRightToAskBelongsToThePerson() {
        me = "{\"Id\":\"u1\",\"Name\":\"Ali\"}"
        fun info() = JSONObject(String(call("/k/$key/aurel/api/info", headers = app("phone")).second))
        assertTrue(info().getBoolean("request"))
        assertFalse(info().getBoolean("manage"))
        GatewayLinks.setMayAsk(ctx, "U-1", false)
        assertFalse(info().getBoolean("request"))
        assertEquals(403, call("/k/$key/aurel/api/discover?type=movie").first)
        GatewayLinks.setMayAsk(ctx, "u1", true)
        assertTrue(info().getBoolean("request"))
    }

    @Test
    fun aPlayerAsksForItsSignInOnThisPhone() {
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val shown = shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java))
        fun ask(body: String) = String(call("/aurel/pair", "POST", body).second)
        assertEquals("{\"shown\":false}", ask("{\"code\":\"12345\",\"device\":\"TV\"}"))
        assertEquals("{\"shown\":false}", String(call("/aurel/pair").second))
        assertEquals(0, shown.allNotifications.size)
        assertEquals("{\"shown\":true}", ask("{\"code\":\"123456\",\"device\":\"Living room\"}"))
        val note = shown.allNotifications.single()
        assertEquals("Living room wants to sign in", note.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        assertTrue(note.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("123 456"))
        val open = shadowOf(note.contentIntent).savedIntent
        assertEquals("aurel://pair/123456?server=srv", open.dataString)
        assertEquals(PairCodeActivity::class.java.name, open.component!!.className)
        // The same number once more is no second notification; a flood of others is turned away.
        assertEquals("{\"shown\":true}", ask("{\"code\":\"123456\",\"device\":\"Living room\"}"))
        assertEquals("{\"shown\":false}", ask("{\"code\":\"654321\",\"device\":\"Other\"}"))
        assertEquals(1, shown.allNotifications.size)
    }

    @Test
    fun playersOnALinkAreNotListedAsSignedInAccounts() {
        call("/k/$key/Items", headers = app("phone"))
        devices = "{\"Items\":[{\"Id\":\"phone\",\"AppName\":\"Aurel Player\",\"Name\":\"A\",\"LastUserName\":\"Ali\"}," +
            "{\"Id\":\"other1\",\"AppName\":\"Aurel Player\",\"Name\":\"B\",\"LastUserName\":\"Ali\"}," +
            "{\"Id\":\"web\",\"AppName\":\"Jellyfin Web\",\"Name\":\"C\",\"LastUserName\":\"Ali\"}]}"
        assertEquals(listOf("other1"), GatewayLinks.playerDevices(ctx)!!.map { it.id })
    }
}
