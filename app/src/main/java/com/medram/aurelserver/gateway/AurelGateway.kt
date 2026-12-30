package com.medram.aurelserver.gateway

import com.medram.aurelserver.services.Ports
import android.content.Context
import android.util.Log
import com.termux.BuildConfig
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The watch-link server (port 8097). A Jellyfin app pointed at `http://<phone>:8097/k/<key>` sees a normal Jellyfin
 * server: every API call goes on to Jellyfin (127.0.0.1:8096) signed as the link's user, while the page itself is
 * Aurel's own interface (assets/aurel-web) instead of Jellyfin's web client. Home network only.
 */
object AurelGateway {
    private const val TAG = "AurelGateway"
    val PORT: Int get() = Ports.gateway
    private val UPSTREAM_PORT: Int get() = Ports.jellyfin
    val VERSION: String = BuildConfig.VERSION_NAME

    @Volatile private var server: ServerSocket? = null
    @Volatile private var pool: ThreadPoolExecutor? = null
    private lateinit var app: Context
    private val api by lazy { GatewayApi(app) }

    val isRunning: Boolean get() = server?.isClosed == false

    @Synchronized
    fun start(ctx: Context) {
        app = ctx.applicationContext
        if (!GatewayLinks.enabled(app) || isRunning) return
        try {
            val ss = try {
                listen()
            } catch (e: java.net.BindException) {
                val moved = Ports.move(Ports.GATEWAY) ?: throw e
                Log.w(TAG, "port ${moved.from} is taken, using ${moved.to}")
                listen()
            }
            val p = ThreadPoolExecutor(0, 96, 60, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { r ->
                Thread(r, "aurel-gateway").apply { isDaemon = true }
            }
            server = ss
            pool = p
            Thread({ acceptLoop(ss, p) }, "aurel-gateway-accept").apply { isDaemon = true }.start()
            Log.i(TAG, "listening on $PORT")
            GatewayDiscovery.register(app)
        } catch (t: Throwable) {
            Log.w(TAG, "could not listen on $PORT: ${t.message}")
        }
    }

    private fun listen() = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(PORT), 64)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /** Once Jellyfin answers: remembers its name and id for `/aurel/hello` and keeps Quick Connect on for every app. */
    fun warmUp(ctx: Context) {
        val ss = server ?: return
        Thread({
            for (i in 0 until 60) {
                if (server !== ss) return@Thread
                if (GatewayInfo.publicInfo(refresh = true) != null) {
                    GatewayLinks.ensureQuickConnect(ctx.applicationContext)
                    return@Thread
                }
                try { Thread.sleep(10_000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "aurel-gateway-warmup").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        if (::app.isInitialized) GatewayDiscovery.unregister(app)
        try { server?.close() } catch (_: Throwable) {}
        server = null
        pool?.shutdownNow()
        pool = null
    }

    private fun acceptLoop(ss: ServerSocket, p: ThreadPoolExecutor) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (_: Throwable) { break }
            try {
                p.execute { handle(s) }
            } catch (_: Throwable) {
                // every worker busy: refuse this one rather than queue a video stream behind others
                closeQuietly(s)
            }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 30_000
            client.tcpNoDelay = true
            val input = client.getInputStream()
            val out = client.getOutputStream()
            val (head, rest) = HttpHead.read(input) ?: return
            when (val r = GatewayHttp.route(head.target)) {
                is GatewayHttp.Route.Bare -> plain(out, 404, BARE_PAGE, "text/html; charset=utf-8")
                is GatewayHttp.Route.Hello -> plain(out, 200, GatewayInfo.hello(), "application/json; charset=utf-8")
                is GatewayHttp.Route.AddSlash -> redirect(out, "/k/${r.key}/")
                is GatewayHttp.Route.Asset -> {
                    if (GatewayLinks.byKey(app, r.key) == null) return plain(out, 404, BARE_PAGE, "text/html; charset=utf-8")
                    asset(out, r.file, head.method)
                }
                is GatewayHttp.Route.Api -> {
                    val link = r.key?.let { GatewayLinks.byKey(app, it) ?: return plain(out, 404, "{}", "application/json") }
                    val body = readBody(head, rest, input)
                    val who = if (link != null) GatewayCallers.ofLink(app, link, GatewayHttp.who(head)) else GatewayCallers.ofAccount(app, head)
                        ?: return plain(out, 401, "{\"reason\":\"signed_out\"}", "application/json")
                    val res = api.handle(who, head.method, r.name, r.query, body)
                    plain(out, res.first, res.second, "application/json; charset=utf-8")
                }
                is GatewayHttp.Route.Pair -> {
                    val near = client.inetAddress.let { it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress }
                    // JSON only: a web page opened on the network cannot send that here without being asked for leave first.
                    val json = head.header("Content-Type").orEmpty().startsWith("application/json")
                    val shown = head.method == "POST" && near && json && SignInAsk.show(app, readBody(head, rest, input))
                    plain(out, 200, "{\"shown\":$shown}", "application/json")
                }
                is GatewayHttp.Route.Proxy -> {
                    val link = GatewayLinks.byKey(app, r.key) ?: return plain(out, 404, BARE_PAGE, "text/html; charset=utf-8")
                    val local = GatewayHttp.localCall(head.method, r.pathAndQuery)
                    if (local != GatewayHttp.Local.NONE) {
                        readBody(head, rest, input)
                        val res = GatewayInfo.answer(app, link, GatewayHttp.who(head) ?: link.own, local, r.pathAndQuery)
                        return plain(out, res.first, res.second, "application/json; charset=utf-8")
                    }
                    when (GatewayHttp.guard(head.method, r.pathAndQuery)) {
                        GatewayHttp.Guard.FAKE_OK -> plain(out, 204, "", "text/plain")
                        GatewayHttp.Guard.FORBID -> plain(out, 403, "{\"error\":\"Not allowed from a watch link\"}", "application/json")
                        GatewayHttp.Guard.PASS -> proxy(client, head, rest, link, r.pathAndQuery)
                    }
                }
            }
        } catch (_: SocketException) {
        } catch (t: Throwable) {
            Log.w(TAG, "request failed: ${t.javaClass.simpleName}")
        } finally {
            closeQuietly(client)
        }
    }

    // ------------------------------------------------------------------ Jellyfin pass-through

    private fun proxy(client: Socket, head: HttpHead, early: ByteArray, link: GatewayLinks.Link, pathAndQuery: String) {
        val cOut = client.getOutputStream()
        val publicCall = pathAndQuery.substringBefore('?').let { it.equals("/System/Info/Public", true) || it.equals("/System/Ping", true) }
        val who = GatewayHttp.who(head)
        // The first look at a server needs nobody signed in. Signing in can take a phone longer than an app waits for that answer.
        val (device, token) = if (publicCall) (who ?: link.own) to null else GatewayLinks.enter(app, link, who)
        if (token == null && !publicCall) {
            return plain(cOut, 503, "{\"error\":\"Jellyfin is not running, or this user could not be signed in.\"}", "application/json")
        }
        val up = Socket()
        try {
            up.connect(InetSocketAddress("127.0.0.1", UPSTREAM_PORT), 3000)
        } catch (_: Throwable) {
            closeQuietly(up)
            return plain(cOut, 503, "{\"error\":\"Jellyfin is not running.\"}", "application/json")
        }
        try {
            up.tcpNoDelay = true
            up.soTimeout = 120_000 // a first transcode can take a while to answer
            val req = GatewayHttp.upstreamRequest(head, pathAndQuery, GatewayHttp.authHeader(device, token), "127.0.0.1:$UPSTREAM_PORT")
            val uOut = up.getOutputStream()
            uOut.write(req.encode())
            if (head.isUpgrade) {
                // WebSocket: frames flow both ways until one side closes
                client.soTimeout = 0
                if (early.isNotEmpty()) uOut.write(early)
                uOut.flush()
                val pump = Thread({ pipe(client.getInputStream(), uOut) { closeQuietly(up) } }, "aurel-gateway-ws")
                pump.isDaemon = true
                pump.start()
            } else {
                // a plain request: send exactly its body, then wait for the answer (the client keeps its side open)
                copyBody(head, early, client.getInputStream(), uOut)
                uOut.flush()
            }

            val uIn = up.getInputStream()
            val (resHead, resRest) = HttpHead.read(uIn) ?: return
            if (resHead.status == 401 && token != null) {
                GatewayLinks.invalidate(app, link, device, token)
                // Jellyfin dropped this user's token: sign in again and replay the request, so the player never sees
                // the 401 (it would show the link as expired and ask for it again). Only requests without a body.
                val bodiless = !head.isUpgrade && early.isEmpty() && (head.header("Content-Length")?.toLongOrNull() ?: 0L) == 0L &&
                    head.header("Transfer-Encoding") == null
                val (again, fresh) = if (bodiless) GatewayLinks.enter(app, link, who) else device to null
                if (fresh != null && fresh != token) {
                    val up2 = Socket()
                    try {
                        up2.connect(InetSocketAddress("127.0.0.1", UPSTREAM_PORT), 3000)
                        up2.tcpNoDelay = true
                        up2.soTimeout = 120_000
                        val req2 = GatewayHttp.upstreamRequest(head, pathAndQuery, GatewayHttp.authHeader(again, fresh), "127.0.0.1:$UPSTREAM_PORT")
                        up2.getOutputStream().apply { write(req2.encode()); flush() }
                        HttpHead.read(up2.getInputStream())?.let { (answer, rest) ->
                            closeQuietly(up)
                            return finish(client, up2, answer, rest, link)
                        }
                    } catch (_: Throwable) {
                    }
                    closeQuietly(up2)
                }
            }
            // long downloads and paused players: no read timeout once the response has started
            client.soTimeout = 0
            up.soTimeout = 0
            cOut.write(GatewayHttp.downstreamResponse(resHead, link.key).encode())
            if (resRest.isNotEmpty()) cOut.write(resRest)
            cOut.flush()
            pipe(uIn, cOut) {}
        } finally {
            closeQuietly(up)
        }
    }

    /** Sends an upstream answer that is already read (head and first bytes) and streams the rest. */
    private fun finish(client: Socket, up: Socket, head: HttpHead, rest: ByteArray, link: GatewayLinks.Link) {
        try {
            val cOut = client.getOutputStream()
            client.soTimeout = 0
            up.soTimeout = 0
            cOut.write(GatewayHttp.downstreamResponse(head, link.key).encode())
            if (rest.isNotEmpty()) cOut.write(rest)
            cOut.flush()
            pipe(up.getInputStream(), cOut) {}
        } finally {
            closeQuietly(up)
        }
    }

    /** Copies a request body: Content-Length bytes, or chunks up to the final empty chunk. */
    private fun copyBody(head: HttpHead, early: ByteArray, input: InputStream, to: OutputStream) {
        val len = head.header("Content-Length")?.toLongOrNull()
        if (len != null) {
            var left = len
            val first = minOf(early.size.toLong(), left).toInt()
            if (first > 0) to.write(early, 0, first)
            left -= first
            val buf = ByteArray(64 * 1024)
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                to.write(buf, 0, n)
                left -= n
            }
            return
        }
        if (head.header("Transfer-Encoding")?.contains("chunked", true) != true) return
        // chunked: pass bytes on until the terminating "0\r\n\r\n" has gone through
        val tail = java.io.ByteArrayOutputStream()
        fun feed(b: ByteArray, n: Int): Boolean {
            to.write(b, 0, n)
            tail.write(b, 0, n)
            val t = tail.toByteArray()
            if (t.size > 16) { tail.reset(); tail.write(t, t.size - 16, 16) }
            return String(tail.toByteArray(), Charsets.ISO_8859_1).let { it.endsWith("\r\n0\r\n\r\n") || it == "0\r\n\r\n" }
        }
        if (early.isNotEmpty() && feed(early, early.size)) return
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0 || feed(buf, n)) break
        }
    }

    private fun pipe(from: InputStream, to: OutputStream, onEnd: () -> Unit) {
        val buf = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
                if (from.available() == 0) to.flush()
            }
        } catch (_: Throwable) {
        } finally {
            onEnd()
        }
    }

    // ------------------------------------------------------------------ the gateway's own answers

    private fun readBody(head: HttpHead, early: ByteArray, input: InputStream): String {
        val len = head.header("Content-Length")?.toIntOrNull() ?: return String(early, Charsets.UTF_8)
        if (len <= 0) return ""
        val max = minOf(len, 256 * 1024)
        val buf = ByteArray(max)
        val first = minOf(early.size, max)
        System.arraycopy(early, 0, buf, 0, first)
        var got = first
        while (got < max) {
            val n = input.read(buf, got, max - got)
            if (n < 0) break
            got += n
        }
        return String(buf, 0, got, Charsets.UTF_8)
    }

    private fun asset(out: OutputStream, file: String, method: String) {
        val bytes = try {
            app.assets.open("aurel-web/$file").use { it.readBytes() }
        } catch (_: Throwable) {
            return plain(out, 404, "Not found", "text/plain")
        }
        val h = HttpHead("HTTP/1.1 200 OK", arrayListOf(
            "Content-Type" to GatewayHttp.contentType(file),
            "Content-Length" to bytes.size.toString(),
            "Cache-Control" to if (file == "index.html") "no-cache" else "max-age=300",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Connection" to "close",
        ))
        out.write(h.encode())
        if (method != "HEAD") out.write(bytes)
        out.flush()
    }

    private fun plain(out: OutputStream, code: Int, body: String, type: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val h = HttpHead("HTTP/1.1 $code ${reason(code)}", arrayListOf(
            "Content-Type" to type,
            "Content-Length" to bytes.size.toString(),
            "Cache-Control" to "no-store",
            "Connection" to "close",
        ))
        out.write(h.encode())
        out.write(bytes)
        out.flush()
    }

    private fun redirect(out: OutputStream, to: String) {
        val h = HttpHead("HTTP/1.1 302 Found", arrayListOf("Location" to to, "Content-Length" to "0", "Connection" to "close"))
        out.write(h.encode())
        out.flush()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"
        502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "Error"
    }

    private fun closeQuietly(s: Socket, output: Boolean = false) {
        try { if (output) s.shutdownOutput() else s.close() } catch (_: Throwable) {}
    }

    private const val BARE_PAGE = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>" +
        "<title>Aurel Server</title><body style='font:16px system-ui;background:#07081a;color:#eceefc;padding:32px'>" +
        "<h1 style='font-size:20px'>Aurel Server</h1><p>Open your personal watch link from the Aurel Server app " +
        "(Settings &gt; Watch in other apps &gt; Links).</p><p dir=rtl>افتح رابط المشاهدة الخاص بك من تطبيق Aurel Server " +
        "(الإعدادات &gt; المشاهدة في تطبيقات أخرى &gt; الروابط).</p></body>"
}
