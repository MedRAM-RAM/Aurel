package com.medram.aurelserver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.medram.aurelserver.install.InstallDialogs
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.install.ServiceInstaller
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.NativeFlareSolver
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.account.UnifiedAccountUi
import com.medram.aurelserver.ui.home.ConnectCard
import com.medram.aurelserver.ui.home.ErrorDiagnosis
import com.medram.aurelserver.ui.home.HomeTab
import com.medram.aurelserver.ui.home.PasswordResetBanner
import com.medram.aurelserver.ui.home.ServerStatus
import com.medram.aurelserver.ui.logs.ConsoleTab
import com.medram.aurelserver.ui.media.MediaTab
import com.medram.aurelserver.ui.services.ServicesTab
import com.medram.aurelserver.ui.settings.SettingsTab
import com.medram.aurelserver.ui.setup.SetupOverlay
import com.medram.aurelserver.ui.setup.SetupState
import com.medram.aurelserver.notifications.NotificationCenter
import com.medram.aurelserver.ui.shell.BottomNav
import com.medram.aurelserver.ui.shell.ServiceScreens
import com.medram.aurelserver.ui.shell.RadialMenu
import com.medram.aurelserver.update.UpdateUi
import com.medram.aurelserver.widget.AurelWidgetProvider
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The main screen: header, the floating bottom bar, the side drawer and the cached tabs. Each tab and card
 * lives in its own class under `ui/`; this activity wires them together and owns the tab state.
 */
class AurelActivity : AppCompatActivity(), JellyfinController.Listener, JellyfinController.LogListener {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(I18n.wrap(newBase))
    }

    private lateinit var controller: JellyfinController
    private lateinit var settingsPrefs: SharedPreferences

    // Active tab (0 Home, 1 Media, 2 Activity, 3 Settings, 7 Discover, ...)
    private var activeTab = 0

    // Containers
    private var rootLayout: LinearLayout? = null
    private var headerBar: View? = null
    private var contentContainer: FrameLayout? = null
    private var bottomNavLayout: LinearLayout? = null
    private var navDivider: View? = null
    private var statusBarInsetTop = 0
    private var statusBarInsetBottom = 0

    // Slim header loading bar and status banner
    private var headerProgressBar: ProgressBar? = null
    private var headerStatusBanner: TextView? = null

    private var restoreFilePickerLauncher: ActivityResultLauncher<Intent>? = null

    // Cached tab views: no recreation on tab click
    private var cachedHomeView: View? = null
    private var cachedServicesView: View? = null
    private var cachedActivityView: View? = null
    private var cachedSettingsView: View? = null
    private var cachedLogsView: View? = null

    /** Background pool for smooth asynchronous operations. */
    private val bgExecutor: ExecutorService = Executors.newFixedThreadPool(3, object : java.util.concurrent.ThreadFactory {
        private val count = AtomicInteger(1)
        override fun newThread(r: Runnable): Thread = Thread(r, "fishbowl-opt-" + count.getAndIncrement()).also {
            it.priority = Thread.NORM_PRIORITY - 1
            it.isDaemon = true
        }
    })

    /** Runs [r] on the background pool; ignored once the pool is shut down in onDestroy. */
    private fun runBg(r: Runnable) {
        try {
            bgExecutor.execute(r)
        } catch (_: RejectedExecutionException) {
            // activity is being destroyed
        }
    }

    /** True while it is safe to show dialogs and touch the view tree. */
    private fun isUiAlive(): Boolean = !isFinishing && !isDestroyed

    /** True between onStart and onStop (pollers only run while the activity is visible). */
    private var uiStarted = false

    private var setupOverlayView: View? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val logUpdateHandler = Handler(Looper.getMainLooper())
    private var logUpdatePending = false
    private val healthHandler = Handler(Looper.getMainLooper())
    private val serviceUiThrottleHandler = Handler(Looper.getMainLooper())
    private var serviceUiThrottleRunnable: Runnable? = null

    // Home health poller
    private val healthPollRunnable = object : Runnable {
        override fun run() {
            // Only polls while Home is the visible tab; renderActiveTab() restarts it when Home is shown again.
            if (activeTab != 0 || !uiStarted) return
            serverStatus().refreshHealth()
            healthHandler.postDelayed(this, 4000)
        }
    }

    /** Restarts the Home health poller (no-op unless Home is visible and the activity is started). */
    private fun restartHealthPolling() {
        healthHandler.removeCallbacks(healthPollRunnable)
        if (activeTab == 0 && uiStarted) healthHandler.post(healthPollRunnable)
    }

    private val firstRunFlowRunnable = Runnable { maybeRunFirstRunFlow() }

    // USB-OTG receiver for live hot-plug detection
    private var usbReceiver: BroadcastReceiver? = null

    private fun registerUsbReceiver() {
        if (usbReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                mainHandler.postDelayed({ serverStatus().refreshHealth() }, 1000)
            }
        }
        usbReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        registerExported(receiver, filter, retryPlain = true)
        try {
            val usbFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            registerExported(receiver, usbFilter, retryPlain = false)
        } catch (_: Throwable) {
        }
    }

    private fun registerExported(receiver: BroadcastReceiver, filter: IntentFilter, retryPlain: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
        } catch (_: Throwable) {
            if (retryPlain) {
                try { registerReceiver(receiver, filter) } catch (_: Throwable) {}
            }
        }
    }

    private fun unregisterUsbReceiver() {
        usbReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Throwable) {}
        }
        usbReceiver = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        settingsPrefs = getSharedPreferences("fishbowl_settings", MODE_PRIVATE)
        applySavedThemeMode()

        super.onCreate(savedInstanceState)
        controller = JellyfinController.getInstance()
        controller.setContext(applicationContext)

        restoreFilePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == RESULT_OK && uri != null) confirmAndRestoreFromUri(uri)
        }

        try {
            android.system.Os.chmod(applicationInfo.dataDir, 448) // 0700
        } catch (_: Throwable) {
        }

        // The setup asks for permissions one by one; only a phone that finished it is asked here.
        if (SetupState.isDone(this)) {
            requestNotificationPermissionIfNeeded()
            requestStoragePermissionIfNeeded()
        }
        Thread({
            MediaStorageManager.getInstance(applicationContext).initializeOnLaunch(applicationContext)
        }, "AurelStorageInit").start()

        // Watch for Jellyfin password reset token files and notify the user
        PasswordResetManager.getInstance(applicationContext).startMonitoring()
        resetBanner().start()

        setContentView(I18n.attach(buildMainPixelShell()))
        ThemeSwitch.reveal(this)
        screens().schedulePrebuild()
        // Native in-app Cloudflare solver (headless WebView on port 8191)
        NativeFlareSolver.getInstance().init(this)
        setupSystemBarsAndInsets()
        connectCard().startMonitor()
        registerUsbReceiver()

        if (savedInstanceState == null && isMediaStackEnabled()) {
            activeTab = TAB_DISCOVER
            updateBottomNavSelection()
            renderActiveTab()
        }
        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt("activeTab", 0)
            updateBottomNavSelection()
            renderActiveTab()
            savedInstanceState.getString("settingsSection")?.let {
                openSettingsSectionByName(it)
                settingsTab?.detailScrollY = savedInstanceState.getInt("settingsScroll", 0)
            }
        }

        // First run: the welcome screen, then the automatic setup behind the app (ui/setup).
        // Otherwise auto-start the server on app launch if enabled in preferences.
        if (!SetupState.isDone(this)) {
            Log.i(TAG, "First-run setup not finished: showing the setup")
            showSetupOverlay(false)
            ensureBootstrapStartedIfNeeded()
        } else if (!JellyfinBootstrapper.isInitialized(this)) {
            setupOverlay().showRuntimeRepair()
            ensureBootstrapStartedIfNeeded()
        } else if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN) {
            triggerAutoStartOnAppLaunchIfEnabled()
        }
    }

    // One owner for stack commands, regardless of whether they came from Home or a widget.
    private fun startFullServer() {
        triggerServerAction(JellyfinServerService.ACTION_START_ALL)
        refreshHomeServicesBadge()
    }

    private fun stopFullServer() {
        triggerServerAction(JellyfinServerService.ACTION_STOP_ALL)
        refreshHomeServicesBadge()
    }

    private fun triggerAutoStartOnAppLaunchIfEnabled() {
        if (!JellyfinBootstrapper.isInitialized(this)) return
        val launchPrefs = getAppPrefs()
        val startOnAppLaunch = launchPrefs.getBoolean("auto_start_app", launchPrefs.getBoolean("auto_start", false))
        if (startOnAppLaunch) {
            val state = controller.state
            if (state == JellyfinController.State.STOPPED || state == JellyfinController.State.UNINITIALIZED) {
                Log.i(TAG, "Auto-start on app launch triggered: launching full server (current state=$state)")
                if (isMediaStackEnabled() && MediaServiceManager.getInstance(this).isCompanionAutoStartEnabled) {
                    startFullServer()
                } else {
                    triggerServerAction(JellyfinServerService.ACTION_START_JELLYFIN)
                }
                renderCurrentState()
            }
        }
    }

    private fun getAppPrefs(): SharedPreferences = getSharedPreferences("fishbowl", MODE_PRIVATE)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUpdateIntent(intent)
        if (Intent.ACTION_MAIN == intent.action && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            triggerAutoStartOnAppLaunchIfEnabled()
        }
    }

    private fun requestThrottledServicesTabRefresh() {
        serviceUiThrottleRunnable?.let { serviceUiThrottleHandler.removeCallbacks(it) }
        val r = Runnable {
            refreshServicesTabUI()
            refreshHomeServicesBadge()
            if (activeTab == 2) consoleTab?.onServicesChanged()
        }
        serviceUiThrottleRunnable = r
        serviceUiThrottleHandler.postDelayed(r, 120)
    }

    private val serviceListener = MediaServiceManager.ServiceListener { _, _ ->
        runOnUiThread {
            requestThrottledServicesTabRefresh()
            if (activeTab == 0) serverStatus().pollSoon(150) // companion startup rows follow service states
        }
    }

    override fun onStart() {
        super.onStart()
        uiStarted = true
        homeTab?.dashboard?.resume()
        controller.addListener(this)
        controller.addLogListener(this)
        MediaServiceManager.getInstance(this).addListener(serviceListener)
        UpdateManager.getInstance(this).addListener(updateUi().listener)
        refreshUpdateBanner()
        UpdateManager.getInstance(this).checkForUpdates(this, false)
        refreshLanAddress()
        renderCurrentState()
        // reconcile*, refreshHomeServicesBadge() and refreshUpdateUI() run in onResume(), which always follows.
    }

    override fun onResume() {
        super.onResume()
        PasswordResetManager.getInstance(applicationContext).checkOnce()
        if (settingsTab != null) {
            mainHandler.postDelayed({ if (isUiAlive()) settingsTab?.refreshTrakt() }, 600)
        }
        mainHandler.removeCallbacks(firstRunFlowRunnable)
        mainHandler.postDelayed(firstRunFlowRunnable, 1500)
        controller.reconcileStateAsync()
        MediaServiceManager.getInstance(this).reconcileRunningServices()
        MediaServiceManager.getInstance(this).scheduleAutoWireDebounced(4000)
        refreshUpdateUI()
        UpdateNotifier.schedule(this)
        UpdateManager.getInstance(this).restoreSavedState(this)
        UpdateManager.getInstance(this).resumeInstallAfterPermission(this)
        refreshUpdateBanner()
        // Nothing pops up over the first-run setup: release notes, messages and update prompts wait for its end.
        if (SetupState.isDone(this)) showStartupPrompts() else updateUi().markWhatsNewSeen()
        handleUpdateIntent(intent)
        refreshHomeServicesBadge()
        restartHealthPolling()
        refreshPermissionsUI()
        resetBanner().update(PasswordResetManager.getActiveResetInfo())
        refreshHomeAccountsUI()

        if (!SetupState.isDone(this)) {
            showSetupOverlay(false)
            ensureBootstrapStartedIfNeeded()
            setupOverlay().refreshPermissions()
        } else if (!JellyfinBootstrapper.isInitialized(this)) {
            setupOverlay().showRuntimeRepair()
            ensureBootstrapStartedIfNeeded()
        }
    }

    /** What's new, announcements and update prompts: only once the first-run setup is behind. */
    private fun showStartupPrompts() {
        updateUi().maybeShowWhatsNew()
        com.medram.aurelserver.services.Announcements.check(this)
        updateUi().startupCheck()
        updateUi().scheduleInstallPrompt()
    }

    override fun onStop() {
        uiStarted = false
        homeTab?.dashboard?.pause()
        mainHandler.removeCallbacks(firstRunFlowRunnable)
        controller.removeListener(this)
        controller.removeLogListener(this)
        MediaServiceManager.getInstance(this).removeListener(serviceListener)
        UpdateManager.getInstance(this).removeListener(updateUi().listener)
        logUpdateHandler.removeCallbacksAndMessages(null)
        logUpdatePending = false
        healthHandler.removeCallbacks(healthPollRunnable)
        serverStatus().stopPolling()
        // the reset-PIN countdown is restarted by the banner's update() in onResume()
        resetBanner().stop()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterUsbReceiver()
        NotificationCenter.removeListener(bellListener)
        connectCard().stopMonitor()
        controller.removeLogListener(this)
        controller.removeListener(this)
        logUpdateHandler.removeCallbacksAndMessages(null)
        // Nothing scheduled on the UI handlers may run against a destroyed activity.
        mainHandler.removeCallbacksAndMessages(null)
        healthHandler.removeCallbacksAndMessages(null)
        serviceUiThrottleHandler.removeCallbacksAndMessages(null)
        homeTab?.dashboard?.dispose()
        updateUi().dispose()
        resetBanner().destroy()
        NativeFlareSolver.getInstance().stop()
        bgExecutor.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("activeTab", activeTab)
        settingsTab?.openName?.let { outState.putString("settingsSection", it) }
        settingsTab?.let { outState.putInt("settingsScroll", it.detailScrollY) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Handled without restarting, except when the app follows the system light/dark setting and that
        // setting just flipped: colours are baked into views.
        if (AppTheme.getMode(this) == AppTheme.MODE_SYSTEM) {
            val nightNow = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            if (nightNow != AppTheme.isDark() && !themeRestarting) recreate()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (radialMenu().isOpen) {
            radialMenu().close()
            return
        }
        // A Radarr / Sonarr page opened from Discover: Back closes it and returns to Discover.
        if (returnToDiscover && (activeTab == 6 || activeTab == TAB_RADARR)) {
            returnToDiscover = false
            screens().onBack(activeTab)
            activeTab = TAB_DISCOVER
            updateBottomNavSelection()
            renderActiveTab()
            return
        }
        // A Transmission page opened from Downloads: Back returns to Downloads.
        if (returnTab >= 0 && activeTab == TAB_TRANSMISSION) {
            val to = returnTab
            returnTab = -1
            screens().onBack(activeTab)
            activeTab = to
            updateBottomNavSelection()
            renderActiveTab()
            return
        }
        if (activeTab == TAB_NOTIFICATIONS && notificationsFrom >= 0) {
            val to = notificationsFrom
            notificationsFrom = -1
            activeTab = to
            updateBottomNavSelection()
            renderActiveTab()
            return
        }
        if (screens().onBack(activeTab)) return
        if (activeTab == 3 && closeSettingsSection()) return
        if (activeTab != 0) {
            activeTab = 0
            updateBottomNavSelection()
            renderActiveTab()
            return
        }
        if (isSetupShowing()) {
            if (setupOverlay().closeIfAllowed()) return
            Toast.makeText(this, I18n.tr("Setup in progress. Please keep Aurel Server open."), Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
            return
        }
        moveTaskToBack(true)
    }

    // -- System bar and inset management ---------------------------------------

    private fun setupSystemBarsAndInsets() {
        val window = window
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.isAppearanceLightStatusBars = !AppTheme.isDark()
        bars.isAppearanceLightNavigationBars = !AppTheme.isDark()

        window.statusBarColor = AppTheme.bg()
        // Floating / Island: the strip under the bar is clear so the content shows through; Line keeps its own strip.
        window.navigationBarColor = if (AppTheme.getNavStyle(this) == AppTheme.NAV_LINE) AppTheme.bg() else android.graphics.Color.TRANSPARENT

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout!!) { _, insets ->
            val statusBarInset = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBarInset = insets.getInsets(WindowInsetsCompat.Type.navigationBars())

            statusBarInsetTop = statusBarInset.top
            statusBarInsetBottom = navBarInset.bottom
            applyTopInsets()
            if (bottomNavLayout != null) bottomNav().applyInsets(navBarInset.bottom)
            setupOverlay?.applyInsets()
            updateContentInsetsForTab()
            insets
        }
    }

    private fun isUpdateBannerShown(): Boolean = updateUi().isBannerShown

    /** The update bar sits at the very top, so while it is visible IT owns the status-bar inset. */
    private fun applyTopInsets() {
        val banner = isUpdateBannerShown()
        updateUi().banner?.setPadding(0, if (banner) statusBarInsetTop else 0, 0, 0)
        headerBar?.setPadding(dp(20), (if (banner) 0 else statusBarInsetTop) + dp(10), dp(20), dp(10))
        updateContentInsetsForTab()
    }

    /** Height the floating bottom bar takes from the content area (0 while it is hidden). */
    private fun floatingNavInset(): Int {
        val nav = bottomNavLayout
        if (nav == null || nav.visibility != View.VISIBLE) return 0
        return bottomNav().takenHeight()
    }

    private var reserveWatcher: android.view.ViewTreeObserver.OnGlobalLayoutListener? = null

    private fun updateContentInsetsForTab() {
        val content = contentContainer ?: return
        val bottom = floatingNavInset()
        // Floating / Island bars overlay the content: it scrolls under them and the lists get the space themselves.
        val overlay = bottom > 0 && bottomNav().overlaysContent
        val pad = if (overlay) 0 else bottom
        com.medram.aurelserver.ui.shell.NavReserve.px = if (overlay) bottom else 0
        if (headerBar?.visibility == View.VISIBLE || isUpdateBannerShown()) {
            content.setPadding(0, 0, 0, pad)
        } else {
            content.setPadding(0, if (statusBarInsetTop > 0) statusBarInsetTop else dp(24), 0, pad)
        }
        if (reserveWatcher == null) {
            reserveWatcher = android.view.ViewTreeObserver.OnGlobalLayoutListener {
                com.medram.aurelserver.ui.shell.NavReserve.applyToViews(content, com.medram.aurelserver.ui.shell.NavReserve.px)
            }
            content.viewTreeObserver.addOnGlobalLayoutListener(reserveWatcher)
        }
        com.medram.aurelserver.ui.shell.NavReserve.applyToViews(content, com.medram.aurelserver.ui.shell.NavReserve.px)
    }

    // -- Theme -------------------------------------------------------------------

    private fun applySavedThemeMode() {
        AppTheme.init(this)
        AppTheme.applyNightMode()
    }

    // -- Root UI shell -------------------------------------------------------------

    private fun buildMainPixelShell(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(AppTheme.bg())
        Retheme.markShown()
        rootLayout = root

        // Persistent update bar (download progress / install): stays until the user closes it
        root.addView(updateUi().buildBanner())

        val header = BottomNav.buildHeader(this) { toggleNotifications() }
        headerBar = header
        NotificationCenter.addListener(bellListener)
        refreshBell()
        root.addView(header)

        // Slim loading indicator right under the header
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.isIndeterminate = false
        progress.max = 100
        progress.progress = 0
        progress.visibility = View.GONE
        headerProgressBar = progress
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))

        // Slim status banner right below it
        val banner = TextView(this)
        banner.textSize = 12f
        banner.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        banner.setPadding(dp(16), dp(6), dp(16), dp(6))
        banner.setBackgroundColor(AppTheme.card())
        banner.setTextColor(AppTheme.textSecondary())
        banner.visibility = View.GONE
        headerStatusBanner = banner
        root.addView(banner)
        serverStatus().bindHeader(progress, banner)

        // First-run setup progress (runs behind the app after the welcome screen); empty the rest of the time
        root.addView(setupOverlay().buildStrip(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Content area
        val content = FrameLayout(this)
        contentContainer = content
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f))

        // Pre-build and cache the tab views: instant tab switching
        fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        val home = buildHomeTab()
        cachedHomeView = home
        content.addView(home, matchParent())

        val services = buildServicesTab()
        cachedServicesView = services
        services.visibility = View.GONE
        content.addView(services, matchParent())

        val activity = consoleTab().build()
        cachedActivityView = activity
        activity.visibility = View.GONE
        content.addView(activity, matchParent())

        val settings = buildSettingsTab()
        cachedSettingsView = settings
        settings.visibility = View.GONE
        content.addView(settings, matchParent())

        val logs = View(this) // legacy logs tab stub
        cachedLogsView = logs
        logs.visibility = View.GONE
        content.addView(logs, matchParent())

        // Library / Sonarr / Radarr / Transmission / Prowlarr screens are built on demand (ServiceScreens).

        // Full-screen setup / loading overlay on top of the tabs
        val overlay = setupOverlay().build()
        setupOverlayView = overlay
        content.addView(overlay, matchParent())

        // Floating bottom navigation bar: an overlay above the content
        val nav = bottomNav().build()
        bottomNavLayout = nav
        nav.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (b - t != ob - ot) {
                updateContentInsetsForTab()
            }
        }

        renderActiveTab()

        val shell = FrameLayout(this)
        shell.addView(root, FrameLayout.LayoutParams(-1, -1))
        shell.addView(nav, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bottomNav().applyInsets(statusBarInsetBottom)
        radialMenu().build(shell)
        return shell
    }

    /**
     * Tapping the item of the screen you are on: inside a Settings section the first tap scrolls to the top and the
     * next one goes back to the Settings list; on the list itself it scrolls to the top.
     */
    private fun onNavTabReselected(tabIndex: Int) {
        if (tabIndex != 3) return
        settingsTab().backOrScrollTop()
    }

    private var bottomNav: BottomNav? = null

    private fun bottomNav(): BottomNav = bottomNav ?: BottomNav(this, object : BottomNav.Host {
        override fun activeTab(): Int = this@AurelActivity.activeTab
        override fun isMediaStackEnabled(): Boolean = this@AurelActivity.isMediaStackEnabled()
        override fun isDrawerTab(tab: Int): Boolean = this@AurelActivity.isDrawerTab(tab)
        override fun toggleDrawer() = radialMenu().toggle()
        override fun switchTo(tab: Int) {
            returnToDiscover = false
            returnTab = -1
            notificationsFrom = -1
            this@AurelActivity.activeTab = tab
            updateBottomNavSelection()
            renderActiveTab()
        }
        override fun reselected(tab: Int) = onNavTabReselected(tab)
    }).also { bottomNav = it }

    private fun updateBottomNavSelection() {
        radialMenu().updateSelection()
        if (bottomNavLayout != null) bottomNav().updateSelection()
    }

    /** True while a Radarr / Sonarr page opened from Discover is shown: Back then returns to Discover. */
    private var returnToDiscover = false

    /** Tab to return to on Back (a Transmission page opened from Downloads), or -1. */
    private var returnTab = -1

    /** The tab that was showing when the bell opened the notification list, or -1. */
    private var notificationsFrom = -1

    // -- Header: screen title and the notification bell ----------------------------

    private val bellListener: () -> Unit = { refreshBell() }

    private fun headerTitleFor(tab: Int): String = when (tab) {
        0 -> "Dashboard"
        TAB_DISCOVER -> "Discover"
        TAB_DOWNLOADS -> "Downloads"
        TAB_NOTIFICATIONS -> "Notifications"
        TAB_TRANSMISSION -> com.medram.aurelserver.services.QBit.name(this)
        5 -> "Library"
        6 -> "Sonarr"
        TAB_RADARR -> "Radarr"
        TAB_PROWLARR -> "Prowlarr"
        1 -> "Media"
        2 -> "Activity"
        3 -> "Settings"
        else -> "Services"
    }

    private fun updateHeaderActions() {
        val actions = if (activeTab == 1) mediaTab?.headerActions().orEmpty() else screens().headerActionsFor(activeTab)
        BottomNav.setActions(headerBar, this, actions)
    }

    private fun updateHeaderTitle() {
        headerBar?.findViewWithTag<TextView>(BottomNav.TAG_TITLE)?.text = I18n.tr(headerTitleFor(activeTab))
    }

    private fun refreshBell() {
        val badge = headerBar?.findViewWithTag<TextView>(BottomNav.TAG_BADGE) ?: return
        val n = NotificationCenter.unread(this)
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        badge.text = if (n > 99) "99+" else n.toString()
    }

    /** The bell: opens the notification list, and closes it again when it is already open. */
    private fun toggleNotifications() {
        radialMenu().close()
        if (activeTab == TAB_NOTIFICATIONS) {
            val to = if (notificationsFrom >= 0) notificationsFrom else 0
            notificationsFrom = -1
            activeTab = to
        } else {
            val from = activeTab
            returnToDiscover = false
            returnTab = -1
            activeTab = TAB_NOTIFICATIONS
            notificationsFrom = from
        }
        updateBottomNavSelection()
        renderActiveTab()
    }

    /** A notification was tapped: show the screen it is about. */
    private fun openFromNotice(kind: String) {
        val stack = isMediaStackEnabled()
        notificationsFrom = -1
        when (kind) {
            NotificationCenter.DOWNLOAD -> selectTab(if (stack) TAB_DOWNLOADS else 0)
            NotificationCenter.IMPORT -> selectTab(if (stack) 1 else 0)
            NotificationCenter.UPDATE -> { selectTab(3); openSettingsSectionByName("Software Updates") }
            else -> selectTab(0)
        }
    }

    fun openTraktSettings() {
        selectTab(3)
        openSettingsSectionByName("Trakt")
    }

    /**
     * Opens the page of a title just added from Discover (or already in the library): the Radarr movie or the
     * Sonarr series page, with its seasons and episodes, the same page as for titles added earlier.
     */
    fun openFromDiscover(movie: Boolean, id: Int) {
        if (id <= 0) return
        val tab = if (movie) TAB_RADARR else 6
        screens().showTitle(movie, id)
        returnToDiscover = true
        activeTab = tab
        updateBottomNavSelection()
        renderActiveTab()
    }

    // -- Service screens and the "not running" gate: ui/shell/ServiceScreens.kt ----------------

    private var screens: ServiceScreens? = null

    private fun screens(): ServiceScreens = screens ?: ServiceScreens(this, object : ServiceScreens.Host {
        override fun content(): FrameLayout? = contentContainer
        override fun setupOverlay(): View? = setupOverlayView
        override fun isSetupShowing(): Boolean = this@AurelActivity.isSetupShowing()
        override fun bottomInset(): Int = floatingNavInset()
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun openFrom(tab: Int, returnTo: Int) {
            selectTab(tab)
            returnTab = returnTo
        }
        override fun openNotice(kind: String) = openFromNotice(kind)
        override fun openDiscover() = selectTab(TAB_DISCOVER)
        override fun showInstall(svc: ManagedService) = showServiceInstallCompatibilityDialog(svc)
        override fun startJellyfin() = triggerServerAction(JellyfinServerService.ACTION_START)
        override fun openImport() = openMediaImport()
    }).also { screens = it }

    private fun renderActiveTab() {
        screens().ensure(activeTab)
        updateBottomNavSelection()

        if (isSetupShowing()) {
            setChromeVisibilityForSetup(true)
        } else {
            headerBar?.visibility = View.VISIBLE
            bottomNavLayout?.visibility = View.VISIBLE
            navDivider?.visibility = View.VISIBLE
        }
        updateHeaderTitle()
        updateHeaderActions()
        updateContentInsetsForTab()

        cachedHomeView?.visibility = if (activeTab == 0) View.VISIBLE else View.GONE
        cachedServicesView?.visibility = if (activeTab == 1) View.VISIBLE else View.GONE
        cachedActivityView?.visibility = if (activeTab == 2) View.VISIBLE else View.GONE
        cachedSettingsView?.visibility = if (activeTab == 3) View.VISIBLE else View.GONE
        cachedLogsView?.visibility = if (activeTab == 4) View.VISIBLE else View.GONE
        screens().applyVisibility(activeTab)

        if (activeTab == 0) {
            homeTab?.dashboard?.refresh()
            refreshLanAddress()
            refreshHomeServicesBadge()
            refreshHomeAccountsUI()
            restartHealthPolling()
        } else if (activeTab == 1) {
            mediaTab?.onShown()
        } else if (activeTab == 2) {
            consoleTab?.onShown()
        } else if (activeTab == 3) {
            updateStorageInfoText()
            refreshRuntimeStatusUI()
            refreshPermissionsUI()
            val uMgr = UpdateManager.getInstance(this)
            if (uMgr.currentState == UpdateManager.State.IDLE) uMgr.checkForUpdates(this, false)
            refreshUpdateUI()
        } else if (activeTab == 5 || activeTab == 6 || activeTab == TAB_RADARR || activeTab == TAB_PROWLARR) {
            screens().onShown(activeTab)
        } else if (activeTab == TAB_DOWNLOADS || activeTab == TAB_NOTIFICATIONS) {
            screens().onShown(activeTab)
        } else if (activeTab == TAB_TRANSMISSION) {
            screens().onShown(activeTab)
            // the download-center poller is (re)scheduled once, below
        } else if (activeTab == 4) {
            consoleTab?.onShown()
        }

        if (activeTab == 2 || activeTab == 4 || isSetupShowing()) {
            controller.addLogListener(this)
        } else {
            controller.removeLogListener(this)
            logUpdateHandler.removeCallbacksAndMessages(null)
            logUpdatePending = false
        }

        renderCurrentState()
    }

    // -- Full-screen setup and extraction screen --------------------------------

    private fun setChromeVisibilityForSetup(setupActive: Boolean) {
        if (setupActive) {
            headerBar?.visibility = View.GONE
            headerProgressBar?.visibility = View.GONE
            headerStatusBanner?.visibility = View.GONE
            bottomNavLayout?.visibility = View.GONE
            navDivider?.visibility = View.GONE
        } else {
            bottomNavLayout?.visibility = View.VISIBLE
            navDivider?.visibility = View.VISIBLE
            headerBar?.visibility = View.VISIBLE
            updateContentInsetsForTab()
        }
    }

    // -- Server status on Home: ui/home/ServerStatus.kt ------------------------------------------

    private var serverStatus: ServerStatus? = null

    private fun serverStatus(): ServerStatus = serverStatus ?: ServerStatus(this, object : ServerStatus.Host {
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun isSetupShowing(): Boolean = this@AurelActivity.isSetupShowing()
        override fun setChromeForSetup(active: Boolean) = setChromeVisibilityForSetup(active)
        override fun renderCurrentState() = this@AurelActivity.renderCurrentState()
    }).also { serverStatus = it }

    // -- First-run setup screen: ui/setup/SetupOverlay.kt ----------------------------------------

    private var setupOverlay: SetupOverlay? = null

    private fun setupOverlay(): SetupOverlay = setupOverlay ?: SetupOverlay(this, object : SetupOverlay.Host {
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun statusBarInsetTop(): Int = this@AurelActivity.statusBarInsetTop
        override fun statusBarInsetBottom(): Int = this@AurelActivity.statusBarInsetBottom
        override fun setChromeForSetup(active: Boolean) = setChromeVisibilityForSetup(active)
        override fun renderActiveTab() = this@AurelActivity.renderActiveTab()
        override fun triggerServerAction(action: String) = this@AurelActivity.triggerServerAction(action)
        override fun showReinstallConfirmation() = this@AurelActivity.showReinstallConfirmation()
        override fun restoreBackup(file: File) = confirmAndRestoreFromFile(file)
        override fun pickBackupFile() = launchFilePickerForRestore()
        override fun openSettings(section: String) = openSettingsSectionByName(section)
        override fun onSetupFinished() {
            refreshServicesTabUI()
            refreshHomeServicesBadge()
            refreshHomeAccountsUI()
            triggerAutoStartOnAppLaunchIfEnabled()
            showStartupPrompts()
        }
    }).also { setupOverlay = it }

    private fun isSetupShowing(): Boolean = setupOverlay?.isShowing == true

    private fun ensureBootstrapStartedIfNeeded() = setupOverlay().ensureBootstrapStarted()

    fun showSetupOverlay(allowDismiss: Boolean) = setupOverlay().show(allowDismiss)

    private fun renderSetupOverlayState() = setupOverlay().render()

    // -- Home tab ------------------------------------------------------------------------------

    private var homeTab: HomeTab? = null

    private fun homeTab(): HomeTab = homeTab ?: HomeTab(this, object : HomeTab.Host {
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun isMediaStackEnabled(): Boolean = this@AurelActivity.isMediaStackEnabled()
        override fun selectTab(tab: Int) = this@AurelActivity.selectTab(tab)
        override fun openImport() = openMediaImport()
        override fun serviceAction(id: String, action: String) {
            // logs and details are sheets of Settings > Companion services: open that page first
            if (action == com.medram.aurelserver.ui.home.QuickAction.LOGS || action == com.medram.aurelserver.ui.home.QuickAction.DETAILS) {
                openSettingsSectionByName("Companion services")
            }
            servicesTab().quickAction(id, action)
        }
        override fun openAddons() = openSettingsSectionByName("Addons & Subtitles")
        override fun startServer() = startFullServer()
        override fun stopServer() = stopFullServer()
        override fun restartServer() = triggerServerAction(JellyfinServerService.ACTION_RESTART_ALL)
        override fun showReinstall() = showReinstallConfirmation()
        override fun runBg(r: Runnable) = this@AurelActivity.runBg(r)
        override fun resetBannerView(): View = resetBanner().build()
        override fun heroView(): View = serverStatus().buildHero()
        override fun errorView(): View = errorDiagnosis().build()
        override fun startupView(): View = serverStatus().buildStartupCard()
        override fun connectView(): View = connectCard().build()
        override fun clearErrorDismissed() { errorDiagnosis().dismissed = false }
    }).also { homeTab = it }

    private fun buildHomeTab(): View = homeTab().build()

    /** Shows one tab (drawer, dashboard tiles). */
    private fun selectTab(tab: Int) {
        radialMenu().close()
        if (activeTab == tab) return
        returnToDiscover = false
        returnTab = -1
        notificationsFrom = -1
        activeTab = tab
        updateBottomNavSelection()
        renderActiveTab()
    }

    private fun triggerServerAction(action: String) {
        if (JellyfinServerService.ACTION_STOP_JELLYFIN == action || JellyfinServerService.ACTION_STOP_ALL == action) {
            serverStatus().resetStartup()
        }
        val svc = Intent(this, JellyfinServerService::class.java)
        svc.action = action
        if (JellyfinServerService.ACTION_START == action ||
            JellyfinServerService.ACTION_START_JELLYFIN == action ||
            JellyfinServerService.ACTION_RESTART_ALL == action ||
            JellyfinServerService.ACTION_START_ALL == action
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
        } else {
            startService(svc)
        }
    }

    /** The Home dashboard follows the service states by itself; this makes it re-read them now. */
    private fun refreshHomeServicesBadge() {
        runOnUiThread { homeTab?.dashboard?.refresh() }
    }

    // -- System console and download center ---------------------------------------------------------

    private var consoleTab: ConsoleTab? = null

    private fun consoleTab(): ConsoleTab = consoleTab ?: ConsoleTab(this).also { consoleTab = it }

    fun isMediaStackEnabled(): Boolean = getAppPrefs().getBoolean("media_stack_enabled", true)

    /** What turning the Media Stack off removed and is not back yet: radarr, sonarr, prowlarr, client-... ids. */
    private fun removedStackIds(): MutableSet<String> =
        HashSet(getAppPrefs().getStringSet("media_stack_removed", null) ?: emptySet())

    private fun saveRemovedStackIds(ids: Set<String>) {
        getAppPrefs().edit().putStringSet("media_stack_removed", HashSet(ids)).apply()
    }

    fun setMediaStackEnabled(enabled: Boolean) {
        val mgr = MediaServiceManager.getInstance(this)
        if (!enabled) {
            // Remember what is installed now, so turning the stack back on puts exactly that back.
            val removed = removedStackIds()
            for (id in listOf("radarr", "sonarr", "prowlarr")) if (mgr.getService(id)?.isInstalled == true) removed.add(id)
            if (com.medram.aurelserver.services.QBit.transmissionInstalled()) removed.add(ServiceInstaller.CLIENT_TRANSMISSION)
            if (com.medram.aurelserver.services.QBit.installed()) removed.add(ServiceInstaller.CLIENT_QBITTORRENT)
            saveRemovedStackIds(removed)
        }
        getAppPrefs().edit().putBoolean("media_stack_enabled", enabled).apply()
        if (enabled) {
            // The services that were removed come back, in the background (the card can be hidden).
            val order = listOf("prowlarr", "radarr", "sonarr", ServiceInstaller.CLIENT_TRANSMISSION, ServiceInstaller.CLIENT_QBITTORRENT)
            val pending = removedStackIds()
            val todo = order.filter { it in pending }
            if (todo.isNotEmpty()) {
                ServiceInstaller.restoreWithDialog(this, todo, pending,
                    { saveRemovedStackIds(pending) },
                    { runOnUiThread { if (isUiAlive()) { servicesTab?.invalidate(); refreshHomeServicesBadge(); refreshServicesTabUI() } } })
            }
        }
        if (!enabled) {
            // Stopping services and deleting their folders (hundreds of MB) must not block the UI thread.
            val app = applicationContext
            runBg {
                try {
                    MediaServiceManager.getInstance(app).uninstallAllCompanionServices()
                } catch (_: Throwable) {
                }
                runOnUiThread {
                    if (!isUiAlive()) return@runOnUiThread
                    servicesTab?.invalidate()
                    refreshHomeServicesBadge()
                    refreshServicesTabUI()
                }
            }
            if (activeTab == 1 || activeTab == TAB_DISCOVER || activeTab == TAB_DOWNLOADS) activeTab = 0
        }
        refreshBottomNavBar()
        renderActiveTab()
    }

    private fun refreshBottomNavBar() {
        if (bottomNavLayout == null) return
        bottomNav().rebuild()
        radialMenu().rebuildItems()
        radialMenu().updateSelection()
    }

    // -- Radial menu behind the Menu item: ui/shell/RadialMenu.kt -----------------------------------------

    private var radialMenu: RadialMenu? = null

    private fun radialMenu(): RadialMenu = radialMenu ?: RadialMenu(this, object : RadialMenu.Host {
        override fun selectTab(tab: Int) = this@AurelActivity.selectTab(tab)
        override fun activeTab(): Int = this@AurelActivity.activeTab
        override fun isMediaStackEnabled(): Boolean = this@AurelActivity.isMediaStackEnabled()
        override fun menuAnchor(): View? = if (bottomNavLayout == null) null else bottomNav().menuItem()
        override fun onMenuOpenChanged(open: Boolean) {
            if (bottomNavLayout != null) bottomNav().setMenuOpen(open)
        }
    }).also { radialMenu = it }

    /** Screens reached from the menu (the Menu item of the bottom bar is highlighted for them). */
    private fun isDrawerTab(tab: Int): Boolean =
        tab == 5 || tab == 6 || (tab in 10..12) || ((tab == 1 || tab == 2) && isMediaStackEnabled())

    private fun isRtlLayout(): Boolean = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    // -- Media tab (Radarr / Sonarr import, libraries, tools): ui/media/MediaTab.kt ----------------------

    private var mediaTab: MediaTab? = null

    private fun mediaTab(): MediaTab = mediaTab ?: MediaTab(this, object : MediaTab.Host {
        override fun isShown(): Boolean = activeTab == 1
        override fun openCompanionServices() = openSettingsSectionByName("Companion services")
    }).also { mediaTab = it }

    /** Downloads > Import to library and the Home card: the Import section of the Media tab. */
    private fun openMediaImport() {
        if (!isMediaStackEnabled()) return
        selectTab(1)
        mediaTab().openImport()
    }

    /** Settings > Download quality: the Download quality section of the Media tab. */
    private fun openMediaQuality() {
        if (!isMediaStackEnabled()) {
            Toast.makeText(this, I18n.tr("Turn the media stack on to set the download quality."), Toast.LENGTH_LONG).show()
            return
        }
        selectTab(1)
        mediaTab().openQuality()
    }

    // -- Companion services (Settings > Companion services): ui/services/ServicesTab.kt ----------------

    private var servicesTab: ServicesTab? = null

    private fun servicesTab(): ServicesTab = servicesTab ?: ServicesTab(this, object : ServicesTab.Host {
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun isShown(): Boolean = activeTab == 3 && settingsTab().openName == "Companion services"
        override fun isMediaStackEnabled(): Boolean = this@AurelActivity.isMediaStackEnabled()
        override fun setMediaStackEnabled(enabled: Boolean) = this@AurelActivity.setMediaStackEnabled(enabled)
        override fun showInstallServices() = showSelectiveInstallDialog()
        override fun showUninstallServices() = showSelectiveUninstallDialog()
        override fun refreshHomeServicesBadge() = this@AurelActivity.refreshHomeServicesBadge()
        override fun triggerServerAction(action: String) = this@AurelActivity.triggerServerAction(action)
        override fun showInstall(svc: ManagedService) = showServiceInstallCompatibilityDialog(svc)
        override fun confirmUninstall(svc: ManagedService) = confirmUninstallService(svc)
        override fun lanIp(): String? = this@AurelActivity.lanIp()
    }).also { servicesTab = it }

    private fun buildServicesTab(): View = mediaTab().build()

    private fun refreshServicesTabUI() {
        servicesTab?.refresh()
    }

    private fun openServiceWeb(svc: ManagedService) = servicesTab().openWeb(svc)

    // -- Unified account and first run: ui/account/UnifiedAccountUi.kt -----------------------------------

    private var unifiedAccount: UnifiedAccountUi? = null

    private fun unifiedAccount(): UnifiedAccountUi = unifiedAccount ?: UnifiedAccountUi(this, object : UnifiedAccountUi.Host {
        override fun openWeb(svc: ManagedService) = openServiceWeb(svc)
        override fun refreshSecurity() = refreshSecurityUsersUI()
    }).also { unifiedAccount = it }

    private fun maybeRunFirstRunFlow() = unifiedAccount().maybeRunFirstRunFlow()

    private var installDialogs: InstallDialogs? = null

    private fun installDialogs(): InstallDialogs = installDialogs ?: InstallDialogs(this) {
        refreshServicesTabUI()
        refreshHomeServicesBadge()
    }.also { installDialogs = it }

    private fun showServiceInstallCompatibilityDialog(svc: ManagedService) = installDialogs().showInstall(svc)
    private fun confirmUninstallService(svc: ManagedService) = installDialogs().confirmUninstall(svc)
    private fun showSelectiveInstallDialog(firstRun: Boolean = false) = installDialogs().showSelectiveInstall(firstRun)
    private fun showSelectiveUninstallDialog() = installDialogs().showSelectiveUninstall()

    // -- Logs --------------------------------------------------------------------------------------------

    override fun onLogAppended() {
        scheduleThrottledLogUpdate()
    }

    private fun scheduleThrottledLogUpdate() {
        if (logUpdatePending) return
        logUpdatePending = true
        logUpdateHandler.postDelayed({
            logUpdatePending = false
            if (isFinishing || isDestroyed) return@postDelayed
            if (isSetupShowing()) setupOverlay().updateLogSummary()
            if (activeTab == 2 || activeTab == 4) consoleTab?.onLogAppended()
        }, 150)
    }

    // -- Settings tab: ui/settings/SettingsTab.kt ---------------------------------------------------------

    private var settingsTab: SettingsTab? = null

    private fun settingsTab(): SettingsTab = settingsTab ?: SettingsTab(this, object : SettingsTab.Host {
        override fun controller(): JellyfinController = this@AurelActivity.controller
        override fun autoStartIfEnabled() = triggerAutoStartOnAppLaunchIfEnabled()
        override fun isMediaStackEnabled(): Boolean = this@AurelActivity.isMediaStackEnabled()
        override fun setMediaStackEnabled(enabled: Boolean) = this@AurelActivity.setMediaStackEnabled(enabled)
        override fun restartForTheme() = this@AurelActivity.restartForTheme()
        override fun companionServicesView(): View = servicesTab().build()
        override fun onCompanionServicesShown() { servicesTab().onShown() }
        override fun accountCard(): Block = unifiedAccount().block
        override fun pickBackupFile() = launchFilePickerForRestore()
        override fun requestBatteryExemption() = requestIgnoreBatteryOptimizationsIfNeeded()
        override fun applyUnifiedAccount() = unifiedAccount().applyNow()
        override fun refreshHomeAccounts() = refreshHomeAccountsUI()
        override fun updatesSection(kit: SettingsKit): View = updateUi().buildSettingsSection(kit)
        override fun showSetupOverlay() = this@AurelActivity.showSetupOverlay(true)
        override fun refreshSetupPermissions() = setupOverlay().refreshPermissions()
        override fun showSettingsTab() {
            activeTab = 3
            updateBottomNavSelection()
            renderActiveTab()
        }
        override fun openDownloadQuality() = openMediaQuality()
        override fun isRtl(): Boolean = isRtlLayout()
    }).also { settingsTab = it }

    private fun buildSettingsTab(): View = settingsTab().build()
    private fun openSettingsSectionByName(name: String) = settingsTab().openByName(name)
    private fun closeSettingsSection(): Boolean = settingsTab().closeSection()
    private fun updateStorageInfoText() = settingsTab().updateStorageInfo()
    private fun showClearCacheConfirmation() = settingsTab().showClearCache()
    private fun refreshSecurityUsersUI() = settingsTab().refreshSecurity()
    private fun refreshPermissionsUI() = settingsTab().refreshPermissions()
    private fun refreshRuntimeStatusUI() = settingsTab().refreshRuntimeStatus()
    private fun showReinstallConfirmation() = settingsTab().showReinstallConfirmation()
    private fun confirmAndRestoreFromFile(file: File) = settingsTab().restoreFromFile(file)
    private fun confirmAndRestoreFromUri(uri: Uri) = settingsTab().restoreFromUri(uri)

    /**
     * Theme change: the colours of the views on screen are swapped in place (instant). The activity is rebuilt only
     * when that cannot be done safely (two colours that were equal now differ).
     */
    private fun restartForTheme() {
        themeRestarting = true
        ThemeSwitch.restart(this)
    }

    private var themeRestarting = false

    private fun launchFilePickerForRestore() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT)
            intent.type = "*/*"
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            restoreFilePickerLauncher?.launch(Intent.createChooser(intent, "Select Aurel Server Backup (.zip)"))
        } catch (t: Throwable) {
            Toast.makeText(this, I18n.tr("Cannot open file picker: " + t.message), Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        refreshPermissionsUI()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionsUI()
    }

    // -- Error diagnosis card and popup: ui/home/ErrorDiagnosis.kt -----------------------------------------

    private var errorDiagnosis: ErrorDiagnosis? = null

    private fun errorDiagnosis(): ErrorDiagnosis = errorDiagnosis ?: ErrorDiagnosis(this, object : ErrorDiagnosis.Host {
        override fun controller(): JellyfinController? = this@AurelActivity.controller
        override fun showClearCache() = showClearCacheConfirmation()
        override fun openLogs() {
            activeTab = 2 // the Activity / console tab
            updateBottomNavSelection()
            renderActiveTab()
        }
    }).also { errorDiagnosis = it }

    // -- State rendering -------------------------------------------------------------------------------------

    override fun onServerChanged(state: JellyfinController.State) {
        runOnUiThread { renderCurrentState() }
    }

    override fun onBootstrapProgress(message: String?, percent: Int) {
        runOnUiThread {
            setupOverlay().onProgress(message ?: "", percent)
            if (percent >= 100) mainHandler.postDelayed({ renderCurrentState() }, 700)
        }
    }

    private fun renderCurrentState() {
        renderSetupOverlayState()
        serverStatus().render(controller)
        val state = controller.state

        // Real-time server error diagnosis card
        errorDiagnosis().update(state)
        if (!isSetupShowing()) errorDiagnosis().maybePopup(state, controller.lastError)

        // Power / restart circles and emergency buttons on Home
        homeTab().render(state)

        // Refresh the Settings runtime status if visible
        refreshRuntimeStatusUI()

        // Home-screen widgets and the Quick Settings tile (only on a real change, not every 500 ms poll)
        val widgetKey = state.name + "/" + controller.startupStage
        if (widgetKey != lastWidgetBroadcastKey) {
            lastWidgetBroadcastKey = widgetKey
            AurelWidgetProvider.updateAllWidgets(this)
            AurelQuickSettingsTileService.requestTileUpdate(this)
        }
    }

    private var lastWidgetBroadcastKey: String? = null

    // -- Network and addresses: ui/home/ConnectCard.kt -----------------------------------------------------------

    private var connectCard: ConnectCard? = null
    private var resetBanner: PasswordResetBanner? = null

    private fun connectCard(): ConnectCard = connectCard ?: ConnectCard(this).also { connectCard = it }

    private fun resetBanner(): PasswordResetBanner = resetBanner ?: PasswordResetBanner(this).also { resetBanner = it }

    private fun lanIp(): String? = connectCard?.rawLanIp

    private fun refreshLanAddress() = connectCard().refreshLan()

    private fun refreshHomeAccountsUI() = connectCard().refreshAccounts()

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
        }
    }

    private fun requestStoragePermissionIfNeeded() {
        val sm = MediaStorageManager.getInstance(this)
        if (!sm.hasStoragePermission()) sm.requestStoragePermission(this)
    }

    private fun requestIgnoreBatteryOptimizationsIfNeeded() {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // -- App updates: update/UpdateUi.kt -----------------------------------------------------------------------------

    private var updateUi: UpdateUi? = null

    private fun updateUi(): UpdateUi = updateUi ?: UpdateUi(this, object : UpdateUi.Host {
        override fun openUpdatesSection() = openSettingsSectionByName("Software Updates")
        override fun onBannerChanged() = applyTopInsets()
    }).also { updateUi = it }

    private fun refreshUpdateUI() = updateUi().refreshStatus()

    private fun refreshUpdateBanner() = updateUi().refreshBanner()

    private fun handleUpdateIntent(intent: Intent?) = updateUi().handleIntent(intent)

    private companion object {
        const val TAG = "AurelActivity"
        const val TAB_RADARR = 10
        const val TAB_TRANSMISSION = 12
        const val TAB_DOWNLOADS = 13
        const val TAB_NOTIFICATIONS = 14
        const val TAB_PROWLARR = 11

        /** Discover (movies and series to add): the main screen when the media stack is on. */
        const val TAB_DISCOVER = 7
    }
}
