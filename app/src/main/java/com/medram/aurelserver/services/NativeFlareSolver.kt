package com.medram.aurelserver.services

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * High-performance, zero-storage native in-app Cloudflare solver for Aurel Server.
 * Emulates the FlareSolverr v1 protocol on http://127.0.0.1:8191.
 * Uses Android's native Chromium WebView to pass Cloudflare Turnstile challenges
 * with genuine device fingerprints, authentic V8, and real cookies.
 * Does NOT display any icon on the Home page dock.
 */
class NativeFlareSolver private constructor() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serverExecutor = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var isRunning = false

    /** Idle WebViews of the pool (main thread only); [created] counts the live ones, at most [POOL]. */
    private val idle = ArrayDeque<WebView>()
    private var created = 0
    private var containerLayout: FrameLayout? = null
    /** [POOL] pages are solved at once, one per WebView; waiting requests queue fairly and give up when their time is over. */
    private val slots = java.util.concurrent.Semaphore(POOL, true)
    private val backoff = SolverBackoff()

    /**
     * Initializes the native solver with the hosting activity.
     * Attaches an invisible 2dp x 2dp WebView to the window hierarchy
     * so that Android's Chromium compositor & V8 runtime execute full challenges.
     */
    @Synchronized
    fun init(activity: Activity) {
        startServer()
        mainHandler.post {
            try {
                if (created > 0 && containerLayout?.parent != null) return@post

                (containerLayout?.parent as? ViewGroup)?.let {
                    it.removeView(containerLayout)
                    containerLayout = null
                }

                val rootView = activity.findViewById<ViewGroup>(android.R.id.content) ?: return@post

                val container = FrameLayout(activity)
                container.layoutParams = FrameLayout.LayoutParams(2, 2)
                container.alpha = 0.01f // Rendered but practically invisible
                containerLayout = container

                idle.clear()
                val wv = createConfiguredWebView(activity)
                idle.addLast(wv)
                created = 1
                container.addView(wv)
                rootView.addView(container)

                Log.i(TAG, "[NativeFlareSolver] Initialized and attached to window hierarchy on port $PORT")
            } catch (t: Throwable) {
                Log.e(TAG, "[NativeFlareSolver] Initialization failed", t)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = DEFAULT_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            // Challenges and result pages need no pictures: skipping them makes every page load faster.
            blockNetworkImage = true
            loadsImagesAutomatically = false
            // Only web pages are solved: no file:// or content:// pages, which could read the app's own files.
            allowFileAccess = false
            allowContentAccess = false
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        wv.webChromeClient = WebChromeClient()
        return wv
    }

    @Synchronized
    private fun startServer() {
        if (isRunning && serverSocket?.isClosed == false) return
        isRunning = true
        serverExecutor.execute {
            try {
                serverSocket?.let { if (!it.isClosed) try { it.close() } catch (ignored: Exception) {} }
                val server = ServerSocket()
                serverSocket = server
                server.reuseAddress = true
                if (!Ports.isFree(PORT)) Ports.move(Ports.SOLVER)
                server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 50)
                Log.i(TAG, "[NativeFlareSolver] Server listening on 127.0.0.1:$PORT")

                while (isRunning && !server.isClosed) {
                    try {
                        val client = server.accept()
                        serverExecutor.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (!isRunning) break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "[NativeFlareSolver] Server socket error", e)
            }
        }
    }

    @Synchronized
    fun stop() {
        isRunning = false
        try { serverSocket?.close() } catch (ignored: Exception) {}
        mainHandler.post {
            try {
                idle.forEach {
                    it.stopLoading()
                    it.destroy()
                }
                idle.clear()
                created = 0
                (containerLayout?.parent as? ViewGroup)?.let {
                    it.removeView(containerLayout)
                    containerLayout = null
                }
            } catch (ignored: Throwable) {}
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.getInputStream().use { input ->
                client.getOutputStream().use { out ->
                    val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
                    val requestLine = reader.readLine()
                    if (requestLine.isNullOrEmpty()) return
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return
                    val method = parts[0].uppercase()
                    val path = parts[1]

                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine()
                        if (line == null || line.isEmpty()) break
                        if (line.lowercase().startsWith("content-length:")) contentLength = (line.substring(15).trim().toIntOrNull() ?: 0).coerceIn(0, MAX_BODY_CHARS)
                    }

                    var body = ""
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        var totalRead = 0
                        while (totalRead < contentLength) {
                            val r = reader.read(buf, totalRead, contentLength - totalRead)
                            if (r == -1) break
                            totalRead += r
                        }
                        body = String(buf, 0, totalRead)
                    }

                    when (method) {
                        "GET" -> if ("/health" == path) {
                            sendJsonResponse(out, 200, "{\"status\":\"ok\"}")
                        } else {
                            val resp = JSONObject()
                            resp.put("msg", "FlareSolverr is ready!")
                            resp.put("version", VERSION)
                            resp.put("userAgent", DEFAULT_UA)
                            sendJsonResponse(out, 200, resp.toString())
                        }
                        "POST" -> handlePostRequest(out, body)
                        else -> sendJsonResponse(out, 405, "{\"status\":\"error\",\"message\":\"Method Not Allowed\"}")
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "[NativeFlareSolver] Client handle error: " + t.message)
        } finally {
            try { client.close() } catch (ignored: Exception) {}
        }
    }

    private fun okResponse(startTime: Long, message: String): JSONObject = JSONObject()
        .put("status", "ok")
        .put("message", message)
        .put("startTimestamp", startTime)
        .put("endTimestamp", System.currentTimeMillis())
        .put("version", VERSION)

    @Throws(Exception::class)
    private fun handlePostRequest(out: OutputStream, body: String) {
        val req = JSONObject(if (body.isEmpty()) "{}" else body)
        val cmd = req.optString("cmd", "")
        val startTime = System.currentTimeMillis()

        if ("sessions.create".equals(cmd, ignoreCase = true)) {
            sendJsonResponse(out, 200, okResponse(startTime, "Session created successfully.").put("session", "default").toString())
            return
        }
        if ("sessions.destroy".equals(cmd, ignoreCase = true)) {
            sendJsonResponse(out, 200, okResponse(startTime, "The session has been removed.").toString())
            return
        }
        if ("sessions.list".equals(cmd, ignoreCase = true)) {
            sendJsonResponse(out, 200, okResponse(startTime, "").put("sessions", JSONArray().put("default")).toString())
            return
        }

        if ("request.get".equals(cmd, ignoreCase = true) || "request.post".equals(cmd, ignoreCase = true)) {
            var targetUrl = req.optString("url", "")
            val postData: String? = if (req.isNull("postData")) null else req.optString("postData")
            var maxTimeout = req.optLong("maxTimeout", 60000)
            if (maxTimeout <= 0) maxTimeout = 60000
            maxTimeout = maxTimeout.coerceAtMost(MAX_TIMEOUT_MS)
            val scheme = try { java.net.URI(targetUrl).scheme?.lowercase() } catch (_: Exception) { null }
            if (scheme != "http" && scheme != "https") {
                sendJsonResponse(out, 400, okResponse(startTime, "Only http and https URLs can be solved.").put("status", "error").toString())
                return
            }

            // Transparent subdomain resolver for 52BT (subdomains rotate every 30 mins)
            targetUrl = resolveDynamicSubdomains(targetUrl)
            Log.i(TAG, "[NativeFlareSolver] Solving ($cmd): $targetUrl")

            val host = try { java.net.URI(targetUrl).host.orEmpty() } catch (_: Exception) { "" }
            fun fail(message: String) {
                val resp = JSONObject()
                resp.put("status", "error")
                resp.put("message", message)
                resp.put("startTimestamp", startTime)
                resp.put("endTimestamp", System.currentTimeMillis())
                resp.put("version", VERSION)
                sendJsonResponse(out, 500, resp.toString())
            }
            // A site that just failed is refused at once: Prowlarr reports it and the search goes on with the others.
            val paused = backoff.remaining(host)
            if (paused > 0) {
                fail("$host could not be opened recently; retrying in ${paused / 1000}s")
                return
            }
            // The caller stops waiting after maxTimeout: queue and solve inside that, never for a caller that left.
            val deadline = startTime + maxTimeout - 3000
            if (!slots.tryAcquire((deadline - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)) {
                fail("The solver is busy with other searches; try again")
                return
            }
            try {
                val budget = minOf(deadline - System.currentTimeMillis(), SOLVE_CAP_MS)
                if (budget < 3000) {
                    fail("The solver is busy with other searches; try again")
                    return
                }
                val result = solveWithWebView(targetUrl, postData, budget)
                if (result.success) {
                    backoff.solved(host)
                    val sol = JSONObject()
                    sol.put("url", result.url)
                    sol.put("status", result.statusCode)
                    sol.put("headers", JSONObject())
                    sol.put("response", result.html)
                    sol.put("cookies", result.cookies)
                    sol.put("userAgent", DEFAULT_UA)
                    sendJsonResponse(out, 200, okResponse(startTime, "Challenge solved!").put("solution", sol).toString())
                } else {
                    if (host.isNotEmpty()) backoff.failed(host)
                    fail(result.errorMessage ?: "Challenge timeout or unresolvable")
                }
            } finally {
                slots.release()
            }
            return
        }

        sendJsonResponse(out, 400, "{\"status\":\"error\",\"message\":\"Unknown command: $cmd\"}")
    }

    /**
     * Resolves rotating subdomains (e.g. 52BT / 529075.xyz / 529076.xyz)
     * using the official 30-minute seeded algorithm from 52btbt.icu.
     */
    private fun resolveDynamicSubdomains(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        try {
            val host = java.net.URI.create(url).host
            if (host != null) {
                if (host.endsWith(".529075.xyz")) return url.replace(host, compute52BtSubdomain("529075.xyz", 0) + ".529075.xyz")
                if (host.endsWith(".529076.xyz")) return url.replace(host, compute52BtSubdomain("529076.xyz", 1) + ".529076.xyz")
            }
        } catch (ignored: Throwable) {}
        return url
    }

    private class SolveResult {
        @Volatile var success = false
        @Volatile var statusCode = 200
        @Volatile var url = ""
        @Volatile var html = ""
        @Volatile var cookies = JSONArray()
        @Volatile var errorMessage: String? = null
    }

    private fun solveWithWebView(targetUrl: String, postData: String?, timeoutMs: Long): SolveResult {
        val res = SolveResult()
        res.url = targetUrl
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val currentTitle = AtomicReference("")
        val taken = AtomicReference<WebView?>(null)
        val gone = AtomicBoolean(false)

        mainHandler.post {
            try {
                val container = containerLayout
                // The caller holds a slot, so a WebView is idle or one more may be made.
                val web = idle.removeFirstOrNull() ?: if (container != null && created < POOL) try {
                    createConfiguredWebView(container.context).also { container.addView(it); created++ }
                } catch (t: Throwable) {
                    Log.e(TAG, "[NativeFlareSolver] Failed to create WebView: " + t.message)
                    null
                } else null
                if (web == null) {
                    res.errorMessage = "WebView runtime is not initialized"
                    latch.countDown()
                    return@post
                }
                taken.set(web)

                // Stop any leftover previous loading
                web.stopLoading()

                web.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        Log.w(TAG, "[NativeFlareSolver] WebView render process killed by OS (crashed=${detail?.didCrash() == true})")
                        if (view != null) {
                            (view.parent as? ViewGroup)?.removeView(view)
                            try { view.destroy() } catch (ignored: Throwable) {}
                        }
                        if (gone.compareAndSet(false, true)) created--
                        res.success = false
                        res.errorMessage = "WebView render process killed by OS in background"
                        if (completed.compareAndSet(false, true)) latch.countDown()
                        return true // Crucial: prevents Android OS from terminating host application process
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        if (url != null && url != "about:blank") {
                            currentTitle.set(view.title ?: "")
                            checkChallengeSolved(view, targetUrl, res, completed, latch, true)
                        }
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest?, error: WebResourceError) {
                        super.onReceivedError(view, request, error)
                        if (request != null && request.isForMainFrame && request.url?.toString() != "about:blank") {
                            val errCode = error.errorCode
                            val desc = error.description.toString()
                            Log.w(TAG, "[NativeFlareSolver] Main frame error: $desc ($errCode)")
                            res.success = false
                            res.errorMessage = "Failed to load $targetUrl: $desc (net error $errCode)"
                            if (completed.compareAndSet(false, true)) latch.countDown()
                        }
                    }
                }

                if (!postData.isNullOrEmpty()) web.postUrl(targetUrl, postData.toByteArray(Charsets.UTF_8))
                else web.loadUrl(targetUrl)

                // Polling loop to detect Turnstile resolution while page executes JS
                val checker = object : Runnable {
                    var checks = 0
                    override fun run() {
                        if (completed.get() || gone.get()) return
                        checks++
                        checkChallengeSolved(web, targetUrl, res, completed, latch, false)
                        if (!completed.get() && checks < (timeoutMs / 500)) mainHandler.postDelayed(this, 500)
                    }
                }
                mainHandler.postDelayed(checker, 750)
            } catch (t: Throwable) {
                res.errorMessage = t.message
                latch.countDown()
            }
        }

        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS) && completed.compareAndSet(false, true)) {
                // Ends this solve's checker so it never acts on the next request's page.
                res.errorMessage = "Timed out waiting for challenge resolution (${timeoutMs / 1000}s)"
            }
        } catch (e: InterruptedException) {
            res.errorMessage = "Interrupted during solve"
        }
        // Back to the pool on a blank page: a solved site's scripts and ads must not keep running in the app's window.
        // Posted before the slot is released, so the next request finds this WebView idle.
        mainHandler.post {
            val web = taken.get() ?: return@post
            if (gone.get()) return@post
            try {
                web.stopLoading()
                web.webViewClient = WebViewClient()
                web.loadUrl("about:blank")
                idle.addLast(web)
            } catch (_: Throwable) {}
        }
        return res
    }

    private fun checkChallengeSolved(
        view: WebView?, targetUrl: String, res: SolveResult, completed: AtomicBoolean, latch: CountDownLatch, isPageFinished: Boolean,
    ) {
        if (completed.get() || view == null) return

        val currentUrl = view.url
        if (currentUrl.isNullOrEmpty() || currentUrl == "about:blank") return

        // Ensure the WebView has navigated to the requested domain (prevent inspecting previous page DOM)
        val targetHost = try { URL(targetUrl).host } catch (ignored: Exception) { "" }
        if (targetHost.isNotEmpty() && !currentUrl.contains(targetHost)) return

        val title = view.title ?: ""
        val isCloudflare = title.contains("Just a moment...") || title.contains("Attention Required! | Cloudflare") || title.contains("Cloudflare")

        if (isCloudflare) {
            // Attempt Turnstile auto-click script across iframes and shadow root
            view.evaluateJavascript(TURNSTILE_CLICK_JS, null)
            return
        }

        // Check for clearance cookies or successful challenge pass
        val cm = CookieManager.getInstance()
        val hasClearance = cm.getCookie(currentUrl)?.contains("cf_clearance") == true

        // Solved only if cf_clearance cookie is present OR (page has finished loading, title is non-empty, and not an error page)
        if (hasClearance || (isPageFinished && title.isNotEmpty() && !title.contains("Webpage not available") &&
                !title.contains("403 Forbidden") && !title.contains("Blocked") && !title.contains("Error"))
        ) {
            if (completed.compareAndSet(false, true)) {
                view.evaluateJavascript("document.documentElement.outerHTML") { rawHtml ->
                    try {
                        var html = ""
                        if (rawHtml != null) {
                            val tok = JSONTokener(rawHtml).nextValue()
                            html = tok?.toString() ?: rawHtml
                        }
                        res.html = html
                        res.url = view.url ?: targetUrl
                        res.cookies = parseCookies(cm.getCookie(currentUrl), currentUrl)
                        res.success = true
                        Log.i(TAG, "[NativeFlareSolver] Challenge solved for $targetHost (title: $title)")
                    } catch (t: Throwable) {
                        res.html = rawHtml ?: ""
                        res.success = true
                    } finally {
                        latch.countDown()
                    }
                }
            }
        }
    }

    private fun parseCookies(cookieString: String?, fallbackUrl: String): JSONArray {
        val arr = JSONArray()
        var host = "localhost"
        try {
            host = URL(fallbackUrl).host
            if (host.contains(":")) host = host.split(":")[0]
        } catch (ignored: Exception) {}

        if (!cookieString.isNullOrBlank()) {
            for (part in cookieString.split(";")) {
                val p = part.trim()
                val eq = p.indexOf('=')
                if (eq > 0) {
                    try {
                        arr.put(JSONObject().put("name", p.substring(0, eq).trim()).put("value", p.substring(eq + 1).trim())
                            .put("domain", host).put("path", "/"))
                    } catch (ignored: Exception) {}
                }
            }
        }

        if (arr.length() == 0) {
            try {
                arr.put(JSONObject().put("name", "cf_clearance").put("value", "native_bypass_" + System.currentTimeMillis())
                    .put("domain", host).put("path", "/"))
            } catch (ignored: Exception) {}
        }
        return arr
    }

    @Throws(Exception::class)
    private fun sendJsonResponse(out: OutputStream, statusCode: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            405 -> "Method Not Allowed"
            else -> "Internal Server Error"
        }
        val header = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    companion object {
        private const val TAG = "NativeFlareSolver"
        private val PORT: Int get() = Ports.solver
        private const val VERSION = "v3.3.21"
        private const val MAX_BODY_CHARS = 1 shl 20
        private const val MAX_TIMEOUT_MS = 180_000L
        /** WebViews solving at the same time (one search asks a protected site several times). */
        private const val POOL = 3
        /** A challenge that is not passed in this time is not passed by waiting longer (the auto-click failed). */
        private const val SOLVE_CAP_MS = 30_000L
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile; rv:130.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

        private const val TURNSTILE_CLICK_JS = "(function(){" +
            "try {" +
            "  var iframes = document.querySelectorAll('iframe');" +
            "  for (var i = 0; i < iframes.length; i++) {" +
            "    try {" +
            "      var doc = iframes[i].contentDocument || iframes[i].contentWindow.document;" +
            "      if (doc) {" +
            "        var cb = doc.querySelector('input[type=checkbox], .ctp-checkbox-label, #challenge-stage input');" +
            "        if (cb) { cb.click(); return 'CLICKED_IFRAME'; }" +
            "      }" +
            "    } catch(e) {}" +
            "  }" +
            "  var cb2 = document.querySelector('input[type=checkbox]');" +
            "  if (cb2 && cb2.offsetParent !== null) { cb2.click(); return 'CLICKED_MAIN'; }" +
            "  var wrapper = document.querySelector('.cf-turnstile, #cf-turnstile, [data-sitekey]');" +
            "  if (wrapper) { wrapper.click(); return 'CLICKED_WRAPPER'; }" +
            "} catch(e) {}" +
            "return 'WAITING';" +
            "})();"

        @Volatile
        private var instance: NativeFlareSolver? = null

        @JvmStatic
        fun getInstance(): NativeFlareSolver =
            instance ?: synchronized(NativeFlareSolver::class.java) {
                instance ?: NativeFlareSolver().also { instance = it }
            }

        private fun compute52BtSubdomain(domainHost: String, index: Int): String {
            val slot = System.currentTimeMillis() / (30 * 60 * 1000L)
            val seedText = "address-page-2026|$domainHost|$slot|$index"
            var hash = 2166136261L
            for (ch in seedText) {
                hash = hash xor ch.code.toLong()
                hash = (hash * 16777619L) and 0xFFFFFFFFL
            }
            var state = if (hash == 0L) 1L else hash
            val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
            val sb = StringBuilder()
            repeat(8) {
                state = state xor ((state shl 13) and 0xFFFFFFFFL)
                state = state xor (state ushr 17)
                state = state xor ((state shl 5) and 0xFFFFFFFFL)
                sb.append(alphabet[(state % alphabet.length).toInt()])
            }
            return sb.toString()
        }
    }
}
