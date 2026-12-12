package com.medram.aurelserver.ui.setup

import com.medram.aurelserver.Retheme
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.settings.PermissionsSettings
import com.medram.aurelserver.ui.Widgets
import com.termux.R

/**
 * The full-screen first-run screen: runtime download and unpack progress in five steps, a port pre-flight check,
 * the permission onboarding (notifications and battery first, so Android keeps the download alive), and the live
 * extraction log. Also opened from Settings to review the setup.
 */
class SetupOverlay(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController?
        fun statusBarInsetTop(): Int
        fun statusBarInsetBottom(): Int
        /** The header, banner and bottom bar are hidden while this screen is up. */
        fun setChromeForSetup(active: Boolean)
        fun renderActiveTab()
        fun triggerServerAction(action: String)
        fun showReinstallConfirmation()
    }

    private var root: ScrollView? = null
    private var container: LinearLayout? = null
    private var progressBar: ProgressBar? = null
    private var progressText: TextView? = null
    private var detailText: TextView? = null
    private var logText: TextView? = null
    private var retryBtn: Button? = null
    private var dismissBtn: Button? = null
    private var reinstallBtn: Button? = null
    private var grantAllBtn: Button? = null
    private var skipBtn: Button? = null
    private var storageBadge: TextView? = null
    private var batteryBadge: TextView? = null
    private var notifBadge: TextView? = null
    private var oemBadge: TextView? = null
    private val stepRows = HashMap<Int, TextView>()

    /** Opened from Settings: it can be dismissed even though the runtime is not (re)installed. */
    var manuallyOpened = false
        private set

    /** The user chose to start the download without the background / battery permissions. */
    private var skipPermissions = false

    val view: View? get() = root
    val isShowing: Boolean get() = root?.visibility == View.VISIBLE

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    private fun bodyText(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(act).apply {
        this.text = text
        textSize = size
        if (bold) typeface = UiKit.BOLD
        setTextColor(color)
    }

    private fun card(vPad: Int, radius: Int, border: Int = AppTheme.outline(), bg: Int = AppTheme.card()) = UiKit.column(act).apply {
        setPadding(dp(16), dp(vPad), dp(16), dp(vPad))
        background = Widgets.roundedBordered(act, bg, border, dp(1), dp(radius))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    fun build(): View {
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isSmoothScrollingEnabled = true
            isFillViewport = true
            setBackgroundColor(AppTheme.bg())
            visibility = if (JellyfinBootstrapper.isInitialized(act)) View.GONE else View.VISIBLE
        }
        root = scroll
        val c = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        container = c
        applyInsets()

        c.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_jellyarr_logo)
            Retheme.tint(this) { AppTheme.text() }
        }, LinearLayout.LayoutParams(dp(58), dp(58)).apply { bottomMargin = dp(14) })
        c.addView(bodyText("Aurel Server System Setup", 20f, AppTheme.text(), true).apply { gravity = Gravity.CENTER })
        detailText = bodyText("Preparing runtime environment...", 12.5f, AppTheme.textSecondary()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(18))
        }
        c.addView(detailText)

        // Progress card: stage label + percentage, a bar, five steps
        val progress = card(14, 12, AppTheme.outline(), AppTheme.bg())
        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(bodyText("INSTALLATION & RUNTIME SETUP", 11f, AppTheme.textSecondary(), true), LinearLayout.LayoutParams(0, -2, 1f))
        progressText = bodyText("0%", 15f, AppTheme.accent(), true)
        top.addView(progressText)
        progress.addView(top)
        progressBar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = 0
            isIndeterminate = false
        }
        progress.addView(progressBar, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10); bottomMargin = dp(14) })
        STEPS.forEachIndexed { i, label ->
            val row = bodyText("○  $label", 12f, AppTheme.textSecondary()).apply { setPadding(0, dp(4), 0, dp(4)) }
            stepRows[i] = row
            progress.addView(row)
        }
        c.addView(progress)

        c.addView(preflightCard())
        c.addView(permissionsCard())

        val log = card(12, 10)
        log.addView(bodyText("LIVE EXTRACTION LOG", 11f, AppTheme.textSecondary(), true).apply { setPadding(0, 0, 0, dp(4)) })
        logText = bodyText("Initializing unpacker engine...", 11f, AppTheme.success()).apply {
            typeface = Typeface.MONOSPACE
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
        }
        log.addView(logText)
        c.addView(log)

        c.addView(bodyText("Please keep Aurel Server open while runtime extraction completes.\nThis setup process only runs once.", 11.5f, AppTheme.textSecondary()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), dp(14))
        })

        dismissBtn = Widgets.button(act, "CONTINUE TO AUREL SERVER", AppTheme.accent(), AppTheme.onAccent()).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            visibility = View.GONE
            setOnClickListener {
                dismiss()
                host.renderActiveTab()
            }
        }
        c.addView(dismissBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(8) })

        // Retry and reinstall appear only after a failure
        retryBtn = Widgets.button(act, "RETRY SETUP", AppTheme.accent(), AppTheme.onAccent()).apply {
            visibility = View.GONE
            setOnClickListener {
                visibility = View.GONE
                host.triggerServerAction(JellyfinServerService.ACTION_START)
                host.controller()?.reinstallRuntime(act)
            }
        }
        c.addView(retryBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(8) })
        reinstallBtn = Widgets.button(act, "CLEAN REINSTALL", AppTheme.inner(), Color.WHITE).apply {
            visibility = View.GONE
            setOnClickListener { host.showReinstallConfirmation() }
        }
        c.addView(reinstallBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(8) })

        scroll.addView(c)
        return scroll
    }

    /** Called when the system bar insets change. */
    fun applyInsets() {
        val top = host.statusBarInsetTop()
        val bottom = host.statusBarInsetBottom()
        container?.setPadding(dp(24), if (top > 0) top + dp(28) else dp(48), dp(24), if (bottom > 0) bottom + dp(24) else dp(32))
    }

    private fun preflightCard(): View {
        val card = card(12, 12)
        card.addView(bodyText("SYSTEM & PORT PRE-FLIGHT CHECK", 11f, AppTheme.accent(), true))
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "arm64-v8a"
        val details = bodyText("• Architecture: $abi\n• Core Port 8096: Probing...\n• Companion Ports: Probing...", 11f, AppTheme.text())
            .apply {
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(4), 0, 0)
            }
        card.addView(details)
        Thread({
            fun free(port: Int) = try {
                java.net.ServerSocket().use {
                    it.reuseAddress = true
                    it.bind(java.net.InetSocketAddress("127.0.0.1", port))
                }
                true
            } catch (t: Throwable) {
                false
            }
            val coreFree = free(8096) || host.controller()?.isRunning == true
            val ports = intArrayOf(7878, 8989, 9696, 9117, 9091, 5055)
            val freeCount = ports.count { free(it) }
            val conflicts = ports.size - freeCount
            val core = if (coreFree) "Available" else "Port Conflict (In Use)"
            val comp = if (conflicts == 0) "All 6 Ready ($freeCount Free)" else "$conflicts Conflict, $freeCount Free"
            act.runOnUiThread {
                details.text = "• Architecture: $abi\n• Core Port 8096: $core\n• Companion Ports: $comp"
            }
        }, "setup-preflight").start()
        return card
    }

    private fun permissionRow(title: String, desc: String, badge: TextView, onClick: () -> Unit): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val col = UiKit.column(act)
        col.addView(UiKit.text(act, title, 12f, AppTheme.text(), Typeface.create("sans-serif", Typeface.BOLD)))
        col.addView(UiKit.text(act, desc, 10f, AppTheme.textMuted(), Typeface.DEFAULT))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        badge.textSize = 9f
        badge.typeface = Typeface.MONOSPACE
        badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        badge.setPadding(dp(6), dp(2), dp(6), dp(2))
        row.addView(badge, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun divider() = View(act).apply {
        setBackgroundColor(AppTheme.outline())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(10); bottomMargin = dp(10) }
    }

    private fun permissionsCard(): View {
        val card = card(12, 12)
        card.addView(bodyText("REQUIRED PERMISSIONS ONBOARDING", 11f, AppTheme.accent(), true))
        card.addView(bodyText("Allow notifications and unrestricted battery use first. The Jellyfin download starts as soon as both are granted, and keeps going with the screen off.", 10.5f, AppTheme.textMuted())
            .apply { setPadding(0, dp(2), 0, dp(8)) })

        storageBadge = TextView(act)
        card.addView(permissionRow("All Files & Media Access", "Internal & external media drives", storageBadge!!) { AppPermissionManager.requestStorage(act) })
        card.addView(divider())
        batteryBadge = TextView(act)
        card.addView(permissionRow("Battery Optimization Exemption", "Continuous playback when screen is off", batteryBadge!!) {
            AppPermissionManager.requestBatteryOptimizationExemption(act)
        })
        card.addView(divider())
        notifBadge = TextView(act)
        card.addView(permissionRow("Foreground Notifications", "System service protection & status", notifBadge!!) { AppPermissionManager.requestNotification(act) })
        card.addView(divider())
        oemBadge = TextView(act).apply {
            text = "CONFIGURE"
            setTextColor(AppTheme.warning())
            background = Widgets.rounded(act, AppTheme.warningContainer(), dp(6))
        }
        card.addView(permissionRow("OEM Autostart & Background Survival", "Power manager settings (Vivo, Xiaomi, Samsung)", oemBadge!!) {
            AppPermissionManager.openOemBackgroundSettings(act)
        })

        grantAllBtn = Widgets.button(act, "GRANT ALL PERMISSIONS", AppTheme.accent(), AppTheme.onAccent()).apply {
            textSize = 10.5f
            setOnClickListener { AppPermissionManager.grantNextUngrantedPermission(act) }
        }
        card.addView(grantAllBtn, LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(10) })
        skipBtn = Widgets.outlineButton(act, "SKIP (NOT RECOMMENDED)", AppTheme.textMuted(), AppTheme.textMuted()).apply {
            textSize = 9.5f
            setOnClickListener {
                skipPermissions = true
                ensureBootstrapStarted()
                render()
            }
        }
        card.addView(skipBtn, LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(6) })
        refreshPermissions()
        return card
    }

    /** Repaints the badges; starts the setup when the last needed permission has just been granted. */
    fun refreshPermissions() {
        if (host.controller() != null && !JellyfinBootstrapper.isInitialized(act) && permissionsReady()) ensureBootstrapStarted()
        val s = AppPermissionManager.getStatus(act)
        PermissionsSettings.paintBadge(act, storageBadge, s.storageGranted, "GRANTED", AppTheme.danger(), 6)
        PermissionsSettings.paintBadge(act, batteryBadge, s.batteryExempted, "EXEMPT", AppTheme.warning(), 6)
        PermissionsSettings.paintBadge(act, notifBadge, s.notificationGranted, "GRANTED", AppTheme.danger(), 6)
        PermissionsSettings.paintGrantAll(act, grantAllBtn, s)
    }

    /** Notifications (keeps the setup service alive) and no battery restriction, or the user chose to skip them. */
    fun permissionsReady(): Boolean =
        skipPermissions || (AppPermissionManager.isNotificationGranted(act) && AppPermissionManager.isBatteryOptimizationExempted(act))

    fun ensureBootstrapStarted() {
        val c = host.controller() ?: return
        if (JellyfinBootstrapper.isInitialized(act)) return
        val state = c.state
        val busy = state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING
        val lastErr = JellyfinBootstrapper.getLastError()
        val failed = state == JellyfinController.State.FAILED || state == JellyfinController.State.CRASHED ||
            (!lastErr.isNullOrEmpty() && !busy)
        if (failed || busy) return
        if (!permissionsReady()) {
            // The first setup downloads ~130 MB and unpacks ~430 MB: Android must not stop it in the background.
            Log.i(TAG, "ensureBootstrapStarted: waiting for background / battery permissions")
            return
        }
        Log.i(TAG, "ensureBootstrapStarted: initiating automatic Jellyfin runtime extraction & stack start")
        host.triggerServerAction(JellyfinServerService.ACTION_START)
        c.start(act.applicationContext)
    }

    fun show(allowDismiss: Boolean) {
        val r = root ?: return
        manuallyOpened = allowDismiss
        host.setChromeForSetup(true)
        dismissBtn?.let { b ->
            val showDismiss = allowDismiss || JellyfinBootstrapper.isInitialized(act)
            b.visibility = if (showDismiss) View.VISIBLE else View.GONE
            if (showDismiss) b.post { b.requestFocus() }
        }
        r.visibility = View.VISIBLE
        r.bringToFront()
        refreshPermissions()
        render()
    }

    /** Hides the screen and gives the chrome back. */
    fun dismiss() {
        manuallyOpened = false
        dismissBtn?.visibility = View.GONE
        root?.visibility = View.GONE
        host.setChromeForSetup(false)
    }

    /** Back press / "continue": closes the screen when it was opened by hand or the runtime is ready. */
    fun closeIfAllowed(): Boolean {
        if (!isShowing || !(manuallyOpened || JellyfinBootstrapper.isInitialized(act))) return false
        dismiss()
        host.renderActiveTab()
        return true
    }

    fun render() {
        val r = root ?: return
        val c = host.controller() ?: return
        val state = c.state
        val initialized = JellyfinBootstrapper.isInitialized(act)
        val initializing = state == JellyfinController.State.INITIALIZING
        val starting = state == JellyfinController.State.STARTING
        val running = state == JellyfinController.State.RUNNING
        val failedState = state == JellyfinController.State.FAILED || state == JellyfinController.State.CRASHED

        // Visible only while the runtime is not installed, or when opened from Settings
        val show = (!initialized && (initializing || !running)) || manuallyOpened
        if (!initialized && !failedState && !initializing && !starting && !running) ensureBootstrapStarted()

        if (!show) {
            r.visibility = View.GONE
            host.setChromeForSetup(false)
            dismissBtn?.visibility = View.GONE
            act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }
        r.visibility = View.VISIBLE
        host.setChromeForSetup(true)
        if (initializing || starting) act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        r.bringToFront()

        val pct = c.bootstrapProgressPercent
        val msg = c.bootstrapProgressMessage
        val lastErr = JellyfinBootstrapper.getLastError()
        val failed = failedState || (!lastErr.isNullOrEmpty() && !initializing && !starting)

        if (failed) {
            detailText?.apply {
                text = (if (!lastErr.isNullOrEmpty()) lastErr else "Installation failed or incomplete.") +
                    "\nTap RETRY SETUP or CLEAN REINSTALL to unpack fresh binaries."
                setTextColor(AppTheme.danger())
            }
            progressText?.apply {
                text = "FAILED"
                setTextColor(AppTheme.danger())
            }
            retryBtn?.apply { visibility = View.VISIBLE; isEnabled = true }
            reinstallBtn?.apply { visibility = View.VISIBLE; isEnabled = true }
            dismissBtn?.visibility = View.GONE
        } else {
            val waiting = !initialized && !initializing && !starting && !permissionsReady()
            skipBtn?.visibility = if (waiting) View.VISIBLE else View.GONE
            val shown = maxOf(if (initializing) 5 else 0, pct)
            setProgress(shown)
            progressText?.apply {
                text = if (waiting) "WAITING" else "$shown%"
                setTextColor(AppTheme.accent())
            }
            detailText?.apply {
                text = when {
                    waiting -> "Waiting for permissions: allow notifications and unrestricted battery use, then the download starts by itself."
                    !msg.isNullOrEmpty() -> msg
                    initialized -> "Runtime components fully verified & ready."
                    else -> "Configuring runtime files..."
                }
                setTextColor(if (initialized) AppTheme.success() else AppTheme.textSecondary())
            }
            retryBtn?.visibility = View.GONE
            reinstallBtn?.visibility = View.GONE
            dismissBtn?.let { b ->
                val showDismiss = initialized || manuallyOpened
                b.visibility = if (showDismiss) View.VISIBLE else View.GONE
                if (showDismiss) b.post { b.requestFocus() }
            }
            paintSteps(pct, initialized)
        }
        updateLogSummary()
    }

    private fun setProgress(pct: Int) {
        val bar = progressBar ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) bar.setProgress(pct, true) else bar.progress = pct
    }

    private fun paintSteps(pct: Int, initialized: Boolean) {
        for (i in STEPS.indices) {
            val from = STEP_START[i]
            val to = if (i + 1 < STEP_START.size) STEP_START[i + 1] else 100
            val done = if (i == STEPS.lastIndex) initialized || pct == 100 else pct >= to || initialized
            val active = if (i == STEPS.lastIndex) pct >= from && !initialized else pct >= from && pct < to && (i > 0 || pct > 0)
            paintStep(i, done, active)
        }
    }

    private fun paintStep(i: Int, done: Boolean, active: Boolean) {
        val tv = stepRows[i] ?: return
        val label = STEPS[i]
        when {
            done -> { tv.text = "✓  $label"; tv.setTextColor(AppTheme.success()) }
            active -> { tv.text = "●  $label"; tv.setTextColor(AppTheme.warning()) }
            else -> { tv.text = "○  $label"; tv.setTextColor(AppTheme.textSecondary()) }
        }
    }

    /** Progress callback from the bootstrapper (any thread: the caller posts to the UI thread). */
    fun onProgress(message: String, percent: Int) {
        val r = root ?: return
        if (r.visibility != View.VISIBLE && !JellyfinBootstrapper.isInitialized(act)) {
            r.visibility = View.VISIBLE
            host.setChromeForSetup(true)
            r.bringToFront()
        }
        setProgress(percent)
        progressText?.apply {
            text = "$percent%"
            setTextColor(AppTheme.accent())
        }
        detailText?.apply {
            text = message
            setTextColor(AppTheme.textSecondary())
        }
        logText?.text = message
        for (i in STEPS.indices) {
            val from = STEP_START[i]
            val to = if (i + 1 < STEP_START.size) STEP_START[i + 1] else 100
            paintStep(i, percent >= to, percent >= from && percent < to && (i > 0 || percent > 0))
        }
        if (percent >= 100) {
            r.postDelayed({
                if (JellyfinBootstrapper.isInitialized(act)) {
                    dismiss()
                    host.renderActiveTab()
                }
            }, 600)
        }
    }

    /** The last four lines of Jellyfin's log under "live extraction log". */
    fun updateLogSummary() {
        val tv = logText ?: return
        val logs = host.controller()?.logs
        if (logs.isNullOrEmpty()) return
        tv.text = logs.split("\n").takeLast(4).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private companion object {
        const val TAG = "SetupOverlay"
        val STEPS = listOf(
            "1. Downloading the Jellyfin runtime (about 130 MB)",
            "2. Extracting Aurel Server & Jellyfin Core 12.4.0 ARM64 runtime",
            "3. Unpacking Microsoft .NET 10 & FFmpeg 7.1.4 transcoder",
            "4. Configuring POSIX permissions & system libraries",
            "5. Verifying server binaries & service readiness",
        )
        /** Where each step starts, in percent. */
        val STEP_START = intArrayOf(0, 40, 65, 88, 95)
    }
}
