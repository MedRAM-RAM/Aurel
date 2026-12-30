package com.medram.aurelserver

import com.medram.aurelserver.services.Ports
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.home.ErrorDiagnosis
import com.medram.aurelserver.ui.setup.SetupChecks
import com.termux.BuildConfig
import com.termux.R
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.UUID

/**
 * Playback & streaming hardened Jellyfin activity.
 * Also loads the in-app web UIs of Radarr, Sonarr, Prowlarr and Transmission.
 */
class JellyfinWebActivity : AppCompatActivity(), JellyfinController.Listener {

    private var web: WebView? = null
    private lateinit var rootLayout: FrameLayout
    private lateinit var loadingView: View
    private lateinit var waitBar: ProgressBar
    private lateinit var waitTitle: TextView
    private lateinit var waitText: TextView
    private lateinit var waitButtons: LinearLayout
    private var customView: View? = null
    private lateinit var screen: FrameLayout
    private lateinit var pageColumn: LinearLayout
    private var fullLayer: FrameLayout? = null
    private var pageProgress: ProgressBar? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var controller: JellyfinController
    private var loaded = false
    private var customUrl: String? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isDestroyedFlag = false
    private var jellyfinAutoSignInAttempts = 0
    private var qbitAutoSignInAttempts = 0

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(I18n.wrap(newBase))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Another service was asked for (a notification, a widget): its name, its sign-in and its page start over.
        if (pageOf(intent) != customUrl) recreate()
    }

    /** The page that was asked for. Null is the library's own, which follows the server ([checkServerState]). */
    private fun pageOf(i: Intent?): String? = i?.getStringExtra(EXTRA_URL)?.takeUnless { it.isEmpty() || it.contains(":${Ports.jellyfin}") }

    @SuppressLint("SetJavaScriptEnabled")
    public override fun onCreate(state: Bundle?) {
        AppTheme.init(this)
        AppTheme.applyNightMode()
        super.onCreate(state)
        supportActionBar?.hide()
        controller = JellyfinController.getInstance()

        // Edge to edge: the bars take the app colour, and full-screen video can hide them completely.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.isAppearanceLightStatusBars = !AppTheme.isDark()
        bars.isAppearanceLightNavigationBars = !AppTheme.isDark()
        window.statusBarColor = AppTheme.bg()
        window.navigationBarColor = AppTheme.bg()

        customUrl = pageOf(intent)

        rootLayout = FrameLayout(this)
        rootLayout.setBackgroundColor(AppTheme.bg())

        // WebView stays invisible until the server is running
        val web = WebView(this)
        this.web = web
        web.visibility = View.GONE

        // cookies keep the session across pages
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(web, true)

        val settings = web.settings
        settings.javaScriptEnabled = true
        web.addJavascriptInterface(AurelWebBridge(), "AurelBridge")
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        settings.loadsImagesAutomatically = true
        settings.blockNetworkImage = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.offscreenPreRaster = true
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        // Responsive mobile viewport: Radarr and Sonarr then show their mobile UI on phones.
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        // The web UIs are laid out for the default text size; a large system font would overflow their fixed rows.
        settings.textZoom = 100
        // The app may run right-to-left (Arabic); the pages handle their own direction, so the WebView stays LTR.
        web.layoutDirection = View.LAYOUT_DIRECTION_LTR
        // No white flash behind the dark *arr pages while they load.
        web.setBackgroundColor(AppTheme.bg())

        val defaultUa = settings.userAgentString
        if (defaultUa != null && !defaultUa.contains("Mobile")) settings.userAgentString = "$defaultUa Mobile Safari/537.36"

        // HTML5 full-screen video and console diagnostics
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (BuildConfig.DEBUG) Log.d("JellyfinWebJS", "${message.message()} -- From line ${message.lineNumber()} of ${message.sourceId()}")
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val bar = pageProgress ?: return
                bar.progress = newProgress
                bar.visibility = if (newProgress in 0..99) View.VISIBLE else View.GONE
            }

            override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                enterFullScreen(view, callback)
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }

        // Only local / LAN pages load in the app; auth and playback diagnostics are handled here.
        web.webViewClient = object : WebViewClient() {
            private var currentAttemptId = ""
            private var lastAttemptTime = 0L
            private var authAttempts = 0
            private var connectionRetryCount = 0

            /** Transmission's web UI uses HTTP Basic auth: answer it with the unified account (once). */
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                try {
                    if (authAttempts < 2 && isThisDevice(host) && UnifiedAccount.isConfigured(this@JellyfinWebActivity)) {
                        authAttempts++
                        handler.proceed(UnifiedAccount.getUsername(this@JellyfinWebActivity), UnifiedAccount.getPassword(this@JellyfinWebActivity))
                        return
                    }
                } catch (_: Throwable) {
                }
                super.onReceivedHttpAuthRequest(view, handler, host, realm)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                if (!isLocalOrLanHost(url.host)) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url))
                    } catch (_: Exception) {
                    }
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url
                if (BuildConfig.DEBUG && uri != null) {
                    val urlPath = uri.path
                    if (urlPath != null && (urlPath.contains("/Items/") || urlPath.contains("/Videos/") || urlPath.contains("/hls/") || urlPath.contains("/Trailers"))) {
                        val now = System.currentTimeMillis()
                        if (now - lastAttemptTime > 4000 || currentAttemptId.isEmpty()) {
                            currentAttemptId = UUID.randomUUID().toString().substring(0, 8)
                        }
                        lastAttemptTime = now

                        // keys, tokens and passwords are NEVER logged
                        val clean = uri.buildUpon().clearQuery()
                        for (name in uri.queryParameterNames) {
                            val secret = name.equals("api_key", true) || name.equals("token", true) || name.equals("X-Emby-Token", true)
                            clean.appendQueryParameter(name, if (secret) "[REDACTED]" else uri.getQueryParameter(name))
                        }
                        val actionType = when {
                            urlPath.contains("/PlaybackInfo") -> "PLAYBACK_INFO"
                            urlPath.contains("/Trailers") -> "TRAILER_REQ"
                            urlPath.contains("/stream") || urlPath.contains("/master.m3u8") || urlPath.contains("/main.m3u8") -> "STREAM_REQ"
                            urlPath.contains("/hls/") -> "HLS_TRANSCODE_REQ"
                            else -> "OTHER_MEDIA_REQ"
                        }
                        Log.d(
                            "JellyfinPlaybackDiag",
                            "[PLAYBACK_DIAG] [AttemptID: $currentAttemptId] [Timestamp: $now] [Action: $actionType] [Path: ${clean.build()}] [Method: ${request.method}]",
                        )
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler?, error: SslError?) {
                Log.e(TAG, "SSL certificate validation failed: ${error ?: "unknown"}. Rejecting connection for security.")
                handler?.cancel()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                lastPageUrl = url
                // a responsive mobile viewport for any UI that has no meta tag
                view.evaluateJavascript(VIEWPORT_JS, null)
                // the authorized local bridge is only installed on verified local service origins
                if (!isLocalServiceUrl(url)) return
                maybeAutoSignInJellyfin(view, url)
                maybeAutoSignInQbit(view, url)
                view.evaluateJavascript(HOOKS_JS, null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request != null && request.isForMainFrame && connectionRetryCount < 4) {
                    connectionRetryCount++
                    Log.w(TAG, "WebView main frame error (attempt $connectionRetryCount): ${error?.description ?: "unknown"}, retrying...")
                    handler.postDelayed({
                        if (!isDestroyedFlag) view.loadUrl(customUrl ?: "http://127.0.0.1:${Ports.jellyfin}")
                    }, 1500)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                Log.w(TAG, "WebView render process killed (crashed=${detail?.didCrash() == true})")
                (view.parent as? ViewGroup)?.removeView(view)
                try {
                    view.destroy()
                } catch (_: Throwable) {
                }
                return true // keep the app process alive
            }
        }

        loadingView = createLoadingView()
        rootLayout.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootLayout.addView(loadingView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        container.setBackgroundColor(AppTheme.bg())
        container.addView(createHeaderBar(customUrl), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2))
        container.addView(rootLayout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f))
        pageColumn = container
        // With the bars showing, keep the page clear of them; in full screen the insets are zero and it fills the display.
        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        screen = FrameLayout(this)
        screen.setBackgroundColor(AppTheme.bg())
        screen.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(I18n.attach(screen))

        if (!customUrl.isNullOrEmpty()) {
            connectToCustomService()
        } else {
            showWaiting(F.tf("Opening {0}…", ServiceLooks.fullName("jellyfin")))
            controller.addListener(this)
            controller.reconcileStateAsync() // in a new process the state is not known yet
            if (controller.state == JellyfinController.State.RUNNING) checkServerState(controller.state)
            // A start that was asked for just before needs a moment to show in the state.
            else handler.postDelayed({ checkServerState(controller.state) }, 1500)
            handler.postDelayed({
                if (controller.state == JellyfinController.State.UNINITIALIZED) checkServerState(JellyfinController.State.STOPPED)
            }, 5000)
        }
    }

    /**
     * The account password goes only to the services on this phone (loopback or one of its own addresses), never to
     * another machine on the same Wi-Fi.
     */
    private fun isThisDevice(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        if (host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]") return true
        return try {
            val target = host.trim('[', ']')
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { nif ->
                nif.inetAddresses.toList().any { it.hostAddress?.substringBefore('%') == target }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isLocalOrLanHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return true
        if (host == "127.0.0.1" || host == "localhost") return true
        return try {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        } catch (_: Exception) {
            false
        }
    }

    /** What is on the screen until the page can open: a spinner and one line, or what went wrong and the buttons that help. */
    private fun createLoadingView(): View {
        val box = UiKit.column(this)
        box.gravity = Gravity.CENTER_HORIZONTAL
        waitBar = ProgressBar(this)
        waitTitle = UiKit.subtitle(this, "").apply { gravity = Gravity.CENTER }
        waitText = UiKit.body(this, "").apply { gravity = Gravity.CENTER }
        waitButtons = UiKit.column(this)
        box.addView(waitBar, LinearLayout.LayoutParams(-2, -2))
        box.addView(waitTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        box.addView(waitText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        box.addView(waitButtons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        return FrameLayout(this).apply {
            setBackgroundColor(AppTheme.bg())
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
    }

    private fun showWaiting(what: String) = showMessage(what, "", true)

    private fun showProblem(what: String, fix: String, vararg buttons: View) = showMessage(what, fix, false, *buttons)

    private fun showMessage(title: String, text: String, busy: Boolean, vararg buttons: View) {
        web?.visibility = View.GONE
        loadingView.visibility = View.VISIBLE
        waitBar.visibility = if (busy) View.VISIBLE else View.GONE
        waitTitle.text = title
        waitText.text = text
        waitText.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        waitButtons.removeAllViews()
        buttons.forEach { waitButtons.addView(it, LinearLayout.LayoutParams(-1, dp(UiKit.CONTROL)).apply { topMargin = dp(8) }) }
    }

    private fun showWeb() {
        loaded = true
        loadingView.visibility = View.GONE
        web?.visibility = View.VISIBLE
    }

    /** The service behind the page: the one the caller named, else the one that answers on this port. */
    private fun serviceIdOf(url: String?): String? = intent?.getStringExtra(EXTRA_SERVICE_ID) ?: when {
        url == null || url.contains(":${Ports.jellyfin}") -> "jellyfin"
        url.contains(":${Ports.radarr}") -> "radarr"
        url.contains(":${Ports.sonarr}") -> "sonarr"
        url.contains(":${Ports.prowlarr}") -> "prowlarr"
        url.contains(":${Ports.transmission}") || url.contains(":${Ports.qbittorrent}") -> "transmission"
        else -> null
    }

    private fun connectToCustomService() {
        val target = customUrl ?: return
        val serviceId = serviceIdOf(target)
        if (serviceId == null) {
            // direct load when no service id is mapped
            showWeb()
            web?.loadUrl(target)
            return
        }
        showWaiting(F.tf("Opening {0}…", ServiceLooks.fullName(serviceId)))
        MediaServiceManager.getInstance(this).ensureServiceReadyAndGetUrl(serviceId, 60000L, object : MediaServiceManager.ServiceReadyCallback {
            override fun onReady(url: String?) {
                if (isDestroyedFlag) return
                showWeb()
                loadWithAutoSignIn(url ?: target)
            }

            override fun onError(errorReason: String?) {
                if (isDestroyedFlag) return
                showProblem(ServiceLooks.fullName(serviceId), F.tr(SetupChecks.explainService(errorReason.orEmpty())),
                    UiKit.primary(this@JellyfinWebActivity, F.tr("Try again")) { connectToCustomService() },
                    UiKit.outline(this@JellyfinWebActivity, F.tr("Open it anyway")) {
                        showWeb()
                        loadWithAutoSignIn(target)
                    })
            }
        })
    }

    /**
     * Sonarr / Radarr / Prowlarr use Forms login: post the unified account to /login first, so the web view gets its
     * session cookie and lands on the page that was asked for instead of the login form.
     */
    private fun loadWithAutoSignIn(url: String) {
        try {
            val u = Uri.parse(url)
            val port = u.port
            if (port == Ports.qbittorrent && isThisDevice(u.host)) {
                // qBittorrent: sign in natively with the account the app gave it and hand the session cookie to
                // the web view, so its page opens signed in like the other services.
                Thread({
                    val cookie = com.medram.aurelserver.services.QBit.sessionCookie(this)
                    runOnUiThread {
                        if (isDestroyedFlag) return@runOnUiThread
                        if (cookie != null) {
                            val cm = CookieManager.getInstance()
                            cm.setCookie("${u.scheme}://${u.host}:$port", "$cookie; path=/")
                            cm.flush()
                        }
                        web?.loadUrl(url)
                    }
                }, "qbit-sign-in").start()
                return
            }
            val arr = port == Ports.sonarr || port == Ports.radarr || port == Ports.prowlarr
            if (arr && isThisDevice(u.host) && UnifiedAccount.isConfigured(this)) {
                val path = u.encodedPath.takeUnless { it.isNullOrEmpty() } ?: "/"
                val base = "${u.scheme}://${u.host}:$port"
                val form = "username=" + URLEncoder.encode(UnifiedAccount.getUsername(this), "UTF-8") +
                    "&password=" + URLEncoder.encode(UnifiedAccount.getPassword(this), "UTF-8") + "&rememberMe=true"
                web?.postUrl("$base/login?returnUrl=" + URLEncoder.encode(path, "UTF-8"), form.toByteArray(Charsets.UTF_8))
                return
            }
        } catch (t: Throwable) {
            Log.w(TAG, "auto sign-in skipped: ${t.message}")
        }
        web?.loadUrl(url)
    }

    /**
     * Jellyfin web keeps its own login: when its sign-in page shows, fill in the unified account and submit it once
     * (twice at most per screen, so a wrong password never loops). Uses the web client's own login, so the session
     * belongs to this web view like a normal sign-in.
     */
    private fun maybeAutoSignInJellyfin(view: WebView, url: String?) {
        try {
            if (url == null || !url.contains(":${Ports.jellyfin}") || jellyfinAutoSignInAttempts >= 2) return
            if (!UnifiedAccount.isConfigured(this)) return
            jellyfinAutoSignInAttempts++
            val u = JSONObject.quote(UnifiedAccount.getUsername(this))
            val p = JSONObject.quote(UnifiedAccount.getPassword(this))
            view.evaluateJavascript("$AUTO_LOGIN_JS($u,$p);", null)
        } catch (t: Throwable) {
            Log.w(TAG, "Jellyfin auto sign-in skipped: ${t.message}")
        }
    }

    /** Fallback when qBittorrent still shows its login form: fill in its account and submit once or twice. */
    private fun maybeAutoSignInQbit(view: WebView, url: String?) {
        try {
            if (url == null || !url.contains(":${Ports.qbittorrent}") || qbitAutoSignInAttempts >= 2) return
            qbitAutoSignInAttempts++
            val u = JSONObject.quote(com.medram.aurelserver.services.QBit.user(this))
            val p = JSONObject.quote(com.medram.aurelserver.services.QBit.password(this))
            view.evaluateJavascript("$QBIT_LOGIN_JS($u,$p);", null)
        } catch (t: Throwable) {
            Log.w(TAG, "qBittorrent auto sign-in skipped: ${t.message}")
        }
    }

    /** The library's own page follows the server: it opens once the server runs and says why it does not. */
    private fun checkServerState(state: JellyfinController.State?) {
        if (!customUrl.isNullOrEmpty()) return
        runOnUiThread {
            if (isDestroyedFlag) return@runOnUiThread
            when (state) {
                JellyfinController.State.RUNNING -> if (!loaded) {
                    showWeb()
                    web?.loadUrl("http://127.0.0.1:${Ports.jellyfin}/web/")
                }
                JellyfinController.State.STOPPED, JellyfinController.State.FAILED, JellyfinController.State.CRASHED,
                JellyfinController.State.CRASH_LOOP -> showLibraryOff(state)
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING, JellyfinController.State.STOPPING -> {
                    loaded = false
                    showWaiting(F.tr(if (state == JellyfinController.State.STOPPING) "Stopping" else "Starting the library…"))
                }
                else -> {} // not known yet
            }
        }
    }

    private fun showLibraryOff(state: JellyfinController.State) {
        loaded = false
        val why = if (state == JellyfinController.State.STOPPED) null
            else ErrorDiagnosis.diagnose(state, controller.lastError.orEmpty(), JellyfinController.getAvailableInternalStorageMb())
        showProblem(F.tr(why?.what ?: "The library is off"), why?.let { F.tr(it.fix) }.orEmpty(), UiKit.primary(this, F.tr("Start")) {
            showWaiting(F.tr("Starting the library…"))
            ContextCompat.startForegroundService(this,
                Intent(this, JellyfinServerService::class.java).setAction(JellyfinServerService.ACTION_START_JELLYFIN))
        })
    }

    private fun headerIcon(res: Int, description: String, pad: Int, onClick: () -> Unit): ImageView {
        val v = ImageView(this)
        v.setImageResource(res)
        v.setColorFilter(AppTheme.text())
        v.contentDescription = I18n.tr(description)
        v.setPadding(dp(pad + 2), dp(pad + 2), dp(pad + 2), dp(pad + 2))
        v.background = UiKit.rowRipple(this)
        v.isClickable = true
        v.isFocusable = true
        v.setOnClickListener { onClick() }
        return v
    }

    private fun createHeaderBar(initialUrl: String?): View {
        val wrapper = LinearLayout(this)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.setBackgroundColor(AppTheme.bg())

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(6), 0, dp(6), 0)

        val icon = { v: View -> bar.addView(v, LinearLayout.LayoutParams(dp(44), dp(44))) }
        icon(headerIcon(R.drawable.ic_back, "Back", 10) { if (web?.canGoBack() == true) web?.goBack() else finish() })

        // the service name, with its address underneath
        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.setPadding(dp(6), 0, dp(6), 0)
        titles.addView(UiKit.singleLine(UiKit.title(this, serviceIdOf(initialUrl)?.let { ServiceLooks.fullName(it) } ?: "Aurel Server")))
        val address = (initialUrl ?: "http://127.0.0.1:${Ports.jellyfin}").substringAfter("://").trimEnd('/').substringBefore('/')
        titles.addView(UiKit.singleLine(UiKit.caption(this, address)))
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))

        icon(headerIcon(R.drawable.ic_restart, "Refresh", 9) { web?.reload() })
        icon(headerIcon(R.drawable.ic_open_in_browser, "Open in Browser", 9) {
            try {
                val current = web?.url
                val target = if (!current.isNullOrEmpty()) current else (initialUrl ?: "http://127.0.0.1:${Ports.jellyfin}/web/")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
            } catch (_: Exception) {
            }
        })
        icon(headerIcon(R.drawable.ic_close, "Close", 9) { finish() })

        wrapper.addView(bar, LinearLayout.LayoutParams(-1, dp(52)))

        // page load progress sits on the bottom edge of the header (it is the hairline when idle)
        val line = FrameLayout(this)
        val rule = View(this)
        rule.setBackgroundColor(AppTheme.outline())
        line.addView(rule, FrameLayout.LayoutParams(-1, dp(1), Gravity.BOTTOM))
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.max = 100
        progress.progressDrawable = android.graphics.drawable.ClipDrawable(
            android.graphics.drawable.ColorDrawable(AppTheme.accent()), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL,
        )
        progress.visibility = View.GONE
        pageProgress = progress
        line.addView(progress, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM))
        wrapper.addView(line, LinearLayout.LayoutParams(-1, dp(2)))
        return wrapper
    }

    /**
     * HTML5 full screen (the video player's button): the video covers the whole display on its own layer, the header and
     * the system bars go away (swipe from an edge shows them for a moment), the screen stays on and turns to landscape.
     */
    private fun enterFullScreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        customView = view
        customViewCallback = callback
        val layer = FrameLayout(this)
        layer.setBackgroundColor(android.graphics.Color.BLACK)
        (view.parent as? ViewGroup)?.removeView(view)
        layer.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        screen.addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullLayer = layer
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also {
                it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        applyImmersive(true)
    }

    private fun applyImmersive(on: Boolean) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // bars can come back after a dialog or the notification shade: hide them again while the video is full screen
        if (hasFocus && customView != null) applyImmersive(true)
    }

    /** Leaves HTML5 full screen: removes the video view and restores the orientation. */
    private fun hideCustomView() {
        val view = customView ?: return
        fullLayer?.let {
            it.removeView(view)
            screen.removeView(it)
        }
        fullLayer = null
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersive(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            hideCustomView()
        } else if (web?.canGoBack() == true) {
            web?.goBack()
        } else {
            finish()
        }
    }

    override fun onServerChanged(state: JellyfinController.State) {
        if (!customUrl.isNullOrEmpty()) return
        checkServerState(state)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        isDestroyedFlag = true
        handler.removeCallbacksAndMessages(null)
        controller.removeListener(this)
        web?.let {
            it.loadUrl("about:blank")
            it.stopLoading()
            it.webChromeClient = null
            it.webViewClient = WebViewClient()
            it.destroy()
        }
        web = null
        // auto-wire the media stack (debounced) in case indexers or clients were set up in a web UI
        try {
            MediaServiceManager.getInstance(this).scheduleAutoWireDebounced(1500)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    /** Set on the UI thread; the JS bridge runs on its own thread, where WebView.getUrl() throws. */
    @Volatile
    private var lastPageUrl: String? = null

    inner class AurelWebBridge {
        @JavascriptInterface
        fun notifyPasswordChanged(username: String?, password: String?) {
            val currentUrl = lastPageUrl
            if (!isLocalServiceUrl(currentUrl)) {
                Log.w(TAG, "Rejected unauthorized AurelWebBridge call from origin: $currentUrl")
                return
            }
            if (password.isNullOrBlank()) return
            var u = username?.trim().orEmpty()
            if (u.isEmpty()) {
                u = JellyfinAccountManager.getRegisteredUsers(this@JellyfinWebActivity).firstOrNull()?.username.orEmpty()
            }
            if (u.isNotEmpty()) JellyfinAccountManager.storeKnownPassword(this@JellyfinWebActivity, u, password.trim())
        }
    }

    private fun isLocalServiceUrl(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        return try {
            val uri = Uri.parse(url)
            val host = uri.host ?: return false
            val port = uri.port
            isThisDevice(host) && port in ALLOWED_PORTS
        } catch (_: Throwable) {
            false
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "JellyfinWebActivity"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_SERVICE_ID = "extra_service_id"

        private val ALLOWED_PORTS get() = Ports.stack().map { it.first } + listOf(5055, 8686)

        private const val VIEWPORT_JS =
            "(function() {" +
                "  if (!document.querySelector('meta[name=\"viewport\"]')) {" +
                "    var meta = document.createElement('meta');" +
                "    meta.name = 'viewport';" +
                "    meta.content = 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes';" +
                "    document.getElementsByTagName('head')[0].appendChild(meta);" +
                "  }" +
                "})();"

        /** Reports a changed Jellyfin password (from the web UI's own forms) to the app. */
        private const val HOOKS_JS =
            "(function() {" +
                "  if (window._fbHooksInstalled) return;" +
                "  window._fbHooksInstalled = true;" +
                "  function parseJsonBody(b) {" +
                "    if (!b) return null;" +
                "    try { if (typeof b === 'string') return JSON.parse(b); } catch (e) {}" +
                "    return null;" +
                "  }" +
                "  function handleAuthPayload(uUrl, data) {" +
                "    if (!data || !window.AurelBridge) return;" +
                "    try {" +
                "      var pw = data.NewPw || data.newPw || data.Password || data.password || data.Pw || data.pw || '';" +
                "      var u = data.Name || data.name || data.Username || data.username || data.UserName || '';" +
                "      if (pw) { window.AurelBridge.notifyPasswordChanged(u, pw); }" +
                "    } catch (e) {}" +
                "  }" +
                "  if (window.fetch) {" +
                "    var origFetch = window.fetch;" +
                "    window.fetch = function() {" +
                "      var uArg = arguments[0];" +
                "      var init = arguments[1];" +
                "      if (init && init.body) {" +
                "        var strU = typeof uArg === 'string' ? uArg : (uArg && uArg.url ? uArg.url : '');" +
                "        var parsed = parseJsonBody(init.body);" +
                "        if (parsed) handleAuthPayload(strU, parsed);" +
                "      }" +
                "      return origFetch.apply(this, arguments);" +
                "    };" +
                "  }" +
                "  var origSend = XMLHttpRequest.prototype.send;" +
                "  XMLHttpRequest.prototype.send = function(b) {" +
                "    if (b) {" +
                "      var parsed = parseJsonBody(b);" +
                "      if (parsed) handleAuthPayload(this._fbUrl || '', parsed);" +
                "    }" +
                "    return origSend.apply(this, arguments);" +
                "  };" +
                "  var origOpen = XMLHttpRequest.prototype.open;" +
                "  XMLHttpRequest.prototype.open = function(m, u) {" +
                "    this._fbUrl = u;" +
                "    return origOpen.apply(this, arguments);" +
                "  };" +
                "})();"

        /** A function(u, p) that fills in and submits Jellyfin's manual sign-in form; called with the two quoted values. */
        private const val QBIT_LOGIN_JS =
            "(function(u,p){" +
                "var f=document.getElementById('loginform'),un=document.getElementById('username'),pw=document.getElementById('password');" +
                "if(!f||!un||!pw)return;" +
                "un.value=u;pw.value=p;" +
                "var b=document.getElementById('loginButton');" +
                "if(b)b.click();else if(f.requestSubmit)f.requestSubmit();else f.submit();" +
            "})"

        private const val AUTO_LOGIN_JS =
            "(function(u,p){" +
                "  if (window._jaAutoLogin) return; window._jaAutoLogin = true;" +
                "  var n = 0;" +
                "  function setVal(el, v){ el.value = v; el.dispatchEvent(new Event('input',{bubbles:true})); el.dispatchEvent(new Event('change',{bubbles:true})); }" +
                "  var t = setInterval(function(){" +
                "    n++; if (n > 60) { clearInterval(t); return; }" +
                "    var name = document.querySelector('#txtManualName');" +
                "    var pw = document.querySelector('#txtManualPassword');" +
                "    if (name && pw && name.offsetParent !== null) {" +
                "      clearInterval(t);" +
                "      setVal(name, u); setVal(pw, p);" +
                "      var f = name.closest('form');" +
                "      var b = f ? f.querySelector('button[type=submit]') : null;" +
                "      if (b) b.click(); else if (f && f.requestSubmit) f.requestSubmit();" +
                "      return;" +
                "    }" +
                "    var manual = document.querySelector('.btnManual');" +
                "    if (manual && manual.offsetParent !== null && !window._jaManual) { window._jaManual = true; manual.click(); }" +
                "  }, 400);" +
                "})"
    }
}
