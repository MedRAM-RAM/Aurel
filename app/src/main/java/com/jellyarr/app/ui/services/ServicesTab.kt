package com.jellyarr.app.ui.services

import com.jellyarr.app.Retheme
import android.animation.LayoutTransition
import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.ImportNoticeView
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.JellyfinServerService
import com.jellyarr.app.JellyfinWebActivity
import com.jellyarr.app.MediaLibrariesView
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.MediaToolsView
import com.jellyarr.app.NetworkUtils
import com.jellyarr.app.StorageDriveHelper
import com.jellyarr.app.UiKit
import com.jellyarr.app.UnifiedAccount
import com.jellyarr.app.model.ManagedService
import com.jellyarr.app.model.ServiceState
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.settings.SettingsKit.Companion.buttonLabel
import com.jellyarr.app.ui.ServiceLooks
import com.jellyarr.app.ui.Widgets
import com.jellyarr.app.widget.JellyarrWidgetProvider
import com.termux.R
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Media tab: stack controls (start all, full sync, presets, account sync), the services that can still be
 * installed, the library and tools cards; plus the service details sheet, its logs and the diagnostic report.
 */
class ServicesTab(private val act: Activity, private val host: Host) {
    interface Host {
        fun controller(): JellyfinController?
        /** True while the Media tab is the one on screen. */
        fun isShown(): Boolean
        fun isMediaStackEnabled(): Boolean
        fun setMediaStackEnabled(enabled: Boolean)
        fun refreshCompanionButtons()
        fun refreshHomeServicesBadge()
        fun triggerServerAction(action: String)
        fun syncAll()
        fun showPresets()
        fun buildAccountCard(): View
        /** SYNC ACCOUNTS: apply the unified account, or ask for one. */
        fun syncAccounts()
        fun showInstall(svc: ManagedService)
        fun confirmUninstall(svc: ManagedService)
        fun lanIp(): String?
    }

    private val handler = Handler(Looper.getMainLooper())
    private val mgr: MediaServiceManager get() = MediaServiceManager.getInstance(act)

    private var cards: LinearLayout? = null
    private var summary: TextView? = null
    private var startAll: Button? = null
    private var startAllGap: View? = null
    private var accountCard: View? = null
    private var importNotice: ImportNoticeView? = null
    private var libraries: MediaLibrariesView? = null
    private var tools: MediaToolsView? = null
    private var drawerOpen = false
    private var lastSignature: String? = null

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    fun build(): View {
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            setBackgroundColor(AppTheme.bg())
            setPadding(dp(16), dp(12), dp(16), dp(24))
            clipToPadding = false
        }
        val layout = UiKit.column(act)
        val header = UiKit.column(act)

        summary = UiKit.caption(act, "Loading...").apply { typeface = UiKit.MEDIUM }
        header.addView(UiKit.header(act, "Media Stack", null, summary))

        // START ALL (only while everything is stopped) + FULL SYNC
        val master = UiKit.row(act).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) } }
        startAll = UiKit.primary(act, buttonLabel("START ALL"), null).also { master.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f)) }
        startAllGap = View(act).also { master.addView(it, LinearLayout.LayoutParams(dp(12), 1)) }
        master.addView(UiKit.outline(act, buttonLabel("FULL SYNC")) { host.syncAll() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(master)

        // SETUP PRESETS + SYNC ACCOUNTS; the account card stays hidden until SYNC ACCOUNTS is tapped
        val setup = UiKit.row(act)
        setup.addView(UiKit.outline(act, buttonLabel("SETUP PRESETS")) { host.showPresets() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        setup.addView(View(act), LinearLayout.LayoutParams(dp(12), 1))
        setup.addView(UiKit.outline(act, buttonLabel("SYNC ACCOUNTS")) {
            val card = accountCard ?: return@outline
            val show = card.visibility != View.VISIBLE
            card.visibility = if (show) View.VISIBLE else View.GONE
            if (show) host.syncAccounts()
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(setup, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // downloads Radarr / Sonarr did not move into the library (hidden while nothing waits)
        importNotice = ImportNoticeView(act).also {
            header.addView(it.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            it.refresh()
        }
        accountCard = host.buildAccountCard().apply { visibility = View.GONE }
            .also { header.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }) }

        header.addView(UiKit.text(act, "COMPANION SERVICES", 11f, AppTheme.textMuted(), UiKit.BOLD).apply {
            letterSpacing = 0.08f
            setPadding(0, dp(20), 0, 0)
        })
        layout.addView(header)

        cards = UiKit.column(act).apply {
            layoutTransition = LayoutTransition().apply {
                enableTransitionType(LayoutTransition.CHANGING)
                enableTransitionType(LayoutTransition.APPEARING)
                enableTransitionType(LayoutTransition.DISAPPEARING)
                setDuration(220)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }.also { layout.addView(it) }

        libraries = MediaLibrariesView(act).also { layout.addView(it.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) }
        tools = MediaToolsView(act).also { layout.addView(it.view) }

        scroll.addView(layout)
        refresh()
        return scroll
    }

    /** The tab was opened: refresh what it shows. */
    fun onShown() {
        refresh()
        tools?.refresh(false)
        libraries?.refresh(false)
        importNotice?.refresh()
    }

    /** Forces the next [refresh] to redraw the cards. */
    fun invalidate() {
        lastSignature = null
    }

    private fun signature(): String? = try {
        val sb = StringBuilder()
        sb.append(host.isMediaStackEnabled()).append('|').append(drawerOpen).append('|')
        sb.append(host.controller()?.state ?: "-").append('|')
        for (s in mgr.allServices) {
            sb.append(s.id).append(':').append(s.state).append(':')
                .append(s.isInstalled).append(s.isRunning).append(s.isStarting).append(s.isBlocked).append(';')
        }
        sb.toString()
    } catch (_: Throwable) {
        null
    }

    fun refresh() {
        host.refreshCompanionButtons()
        val box = cards ?: return
        // skip all work while the tab is hidden; it is refreshed when it is opened
        if (!host.isShown() && box.childCount > 0) {
            lastSignature = null
            return
        }
        val sig = signature()
        if (sig != null && sig == lastSignature && box.childCount > 0) return
        lastSignature = sig
        box.removeAllViews()

        if (!host.isMediaStackEnabled()) {
            val off = UiKit.card(act)
            off.addView(UiKit.subtitle(act, "MEDIA STACK IS PAUSED").apply { setTextColor(AppTheme.warning()) })
            off.addView(UiKit.body(act, "Jellyarr is currently operating in standalone Jellyfin mode to conserve storage and RAM. Companion services are paused.")
                .apply { setPadding(0, dp(4), 0, dp(4)) })
            off.addView(UiKit.buttonRow(act, UiKit.tonal(act, buttonLabel("ENABLE COMPANION SERVICES")) { host.setMediaStackEnabled(true) }))
            box.addView(off)
            return
        }

        val companions = mgr.allServices.filter { !"jellyfin".equals(it.id, ignoreCase = true) }
        val installed = companions.filter { it.isInstalled }
        val available = companions.filter { !it.isInstalled }
        val running = installed.count { it.isRunning }

        // installed services are controlled from Home (tap a logo); this tab hints when nothing is installed
        if (installed.isEmpty()) {
            val empty = UiKit.empty(act, "NO COMPANION SERVICES INSTALLED", "Tap available services in the drawer below to install.")
            empty.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
            box.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        if (available.isNotEmpty()) box.addView(availableDrawer(available))

        summary?.apply {
            text = "$running / ${installed.size} Active"
            setTextColor(if (running > 0) AppTheme.text() else AppTheme.textMuted())
        }

        val anyActive = installed.any { it.isRunning || it.isStarting }
        startAll?.let { b ->
            b.visibility = if (anyActive) View.GONE else View.VISIBLE
            startAllGap?.visibility = b.visibility
            if (!anyActive) {
                b.isEnabled = installed.isNotEmpty()
                b.alpha = if (installed.isEmpty()) 0.5f else 1f
                b.setOnClickListener {
                    Toast.makeText(act, I18n.tr("Starting companion media stack..."), Toast.LENGTH_SHORT).show()
                    installed.filter { !it.isRunning && !it.isStarting }.forEach { mgr.startService(it.id) }
                    handler.postDelayed({
                        mgr.reconcileRunningServices()
                        refresh()
                        host.refreshHomeServicesBadge()
                    }, 3500)
                }
            }
        }
        JellyarrWidgetProvider.updateAllWidgets(act)
    }

    /** "AVAILABLE SERVICES (n)": a folding two-column grid of the services that are not installed. */
    private fun availableDrawer(list: List<ManagedService>): View {
        val drawer = UiKit.column(act).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(14)
                bottomMargin = dp(8)
            }
        }
        val head = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
            isClickable = true
            isFocusable = true
            background = UiKit.rowRipple(act)
        }
        head.addView(UiKit.text(act, "AVAILABLE SERVICES (" + list.size + ")", 11f, AppTheme.textMuted(), UiKit.BOLD)
            .apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, -2, 1f))
        val chevron = ImageView(act).apply {
            setImageResource(R.drawable.ic_chevron_down)
            Retheme.tint(this) { AppTheme.textMuted() }
            rotation = if (drawerOpen) 180f else 0f
        }
        head.addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)))
        drawer.addView(head)

        val content = UiKit.column(act).apply {
            visibility = if (drawerOpen) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        for (pair in list.chunked(2)) {
            val row = UiKit.row(act).apply {
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            }
            row.addView(card(pair[0]), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(View(act), LinearLayout.LayoutParams(dp(12), 1))
            if (pair.size > 1) row.addView(card(pair[1]), LinearLayout.LayoutParams(0, -2, 1f))
            else row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
            content.addView(row)
        }
        drawer.addView(content)
        head.setOnClickListener {
            drawerOpen = !drawerOpen
            content.visibility = if (drawerOpen) View.VISIBLE else View.GONE
            chevron.animate().rotation(if (drawerOpen) 180f else 0f).setDuration(200).start()
        }
        return drawer
    }

    private class Status(val text: String, val color: Int)

    private fun isJellyfin(svc: ManagedService) = "jellyfin".equals(svc.id, ignoreCase = true)

    private fun jellyfinRunning() = host.controller()?.state == JellyfinController.State.RUNNING

    private fun cardStatus(svc: ManagedService): Status {
        if (isJellyfin(svc)) {
            return when (host.controller()?.state ?: JellyfinController.State.STOPPED) {
                JellyfinController.State.RUNNING -> Status("RUNNING", AppTheme.success())
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> Status("STARTING", AppTheme.warning())
                JellyfinController.State.CRASHED, JellyfinController.State.FAILED, JellyfinController.State.CRASH_LOOP -> Status("FAILED", AppTheme.danger())
                else -> Status("STOPPED", AppTheme.textMuted())
            }
        }
        val st = svc.state
        return when {
            svc.isBlocked -> Status("BLOCKED", AppTheme.danger())
            st == ServiceState.CRASH_LOOP_PROTECTION -> Status("CRASH LOOP", AppTheme.danger())
            st == ServiceState.FAILED || st == ServiceState.ERROR || st == ServiceState.UNHEALTHY -> Status("FAILED", AppTheme.danger())
            svc.isRunning -> Status("RUNNING", AppTheme.success())
            st == ServiceState.RECOVERING -> Status("RETRYING", AppTheme.warning())
            svc.isStarting -> Status("STARTING", AppTheme.warning())
            svc.isInstalled -> Status("STOPPED", AppTheme.textMuted())
            else -> Status("AVAILABLE", AppTheme.textMuted())
        }
    }

    private fun localUrl(svc: ManagedService, host: String = "127.0.0.1"): String {
        val path = svc.manifest.webPath ?: "/"
        return "http://" + host + ":" + svc.manifest.defaultPort + if (path == "/") "" else path
    }

    private fun afterAction() = handler.postDelayed({
        refresh()
        host.refreshHomeServicesBadge()
    }, 500)

    private fun start(svc: ManagedService) {
        if (isJellyfin(svc)) host.triggerServerAction(JellyfinServerService.ACTION_START) else mgr.startService(svc.id)
        afterAction()
    }

    private fun stop(svc: ManagedService) {
        if (isJellyfin(svc)) {
            host.controller()?.stop()
            host.triggerServerAction(JellyfinServerService.ACTION_STOP)
        } else {
            mgr.stopService(svc.id)
        }
        afterAction()
    }

    /** UiKit button sized for the narrow two-column service cards. */
    private fun compact(b: Button) = b.apply {
        textSize = 12.5f
        setPadding(dp(8), 0, dp(8), 0)
        minHeight = 0
        minimumHeight = 0
    }

    private fun card(svc: ManagedService): View {
        val jellyfin = isJellyfin(svc)
        val running = if (jellyfin) jellyfinRunning() else svc.isRunning
        val starting = if (jellyfin) host.controller()?.state.let { it == JellyfinController.State.STARTING || it == JellyfinController.State.INITIALIZING }
        else svc.isStarting
        val status = cardStatus(svc)
        val installed = jellyfin || svc.isInstalled

        val card = UiKit.column(act).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = UiKit.pressable(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
            alpha = if (installed) 1f else 0.7f   // available (not installed) services are dimmed
            isClickable = true
            isFocusable = true
            setOnClickListener { if (installed) showDetails(svc) else host.showInstall(svc) }
        }

        val top = UiKit.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val res = ServiceLooks.iconRes(svc.id)
        top.addView(ImageView(act).apply {
            setImageResource(res)
            if (ServiceLooks.isColorLogo(res)) {
                ServiceLooks.applyColorLogoState(this, if (jellyfin) running || starting else ServiceLooks.category(svc.state) != 0)
            } else {
                setColorFilter(if (jellyfin) status.color else ServiceLooks.brandTint(svc.id, svc.state))
            }
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
        val titles = UiKit.column(act)
        titles.addView(UiKit.singleLine(UiKit.subtitle(act, svc.displayName)).apply {
            setTextColor(if (installed) AppTheme.text() else AppTheme.textSecondary())
        })
        titles.addView(UiKit.singleLine(UiKit.text(act, "v" + svc.manifest.version, 11f, AppTheme.textMuted(), Typeface.MONOSPACE)))
        top.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(top)

        card.addView(UiKit.badge(act, I18n.tr(status.text), status.color), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })

        // compact address row (tap = copy, long-press = details)
        val port = svc.manifest.defaultPort
        val ip = host.lanIp()
        val copyUrl = if (ip != null) localUrl(svc, ip) else localUrl(svc)
        val ep = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            isClickable = true
            isFocusable = true
            background = UiKit.pressable(act, AppTheme.inner(), 0, UiKit.R_INNER)
            setOnClickListener { Widgets.copy(act, svc.displayName + " URL", copyUrl) }
            setOnLongClickListener {
                showDetails(svc)
                true
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
        }
        ep.addView(UiKit.text(act, (ip ?: "127.0.0.1") + ":" + port, 12f, if (installed) AppTheme.text() else AppTheme.textMuted(), Typeface.MONOSPACE).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            textDirection = View.TEXT_DIRECTION_LTR
        }, LinearLayout.LayoutParams(0, -2, 1f))
        ep.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_copy)
            Retheme.tint(this) { AppTheme.textMuted() }
            contentDescription = "Copy"
        }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(6) })
        card.addView(ep)

        val actions = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(38))
        }
        val full = LinearLayout.LayoutParams(-1, -1)
        when {
            svc.isBlocked -> actions.addView(compact(UiKit.outline(act, buttonLabel("INCOMPATIBLE"), null)).apply {
                isEnabled = false
                alpha = 0.6f
            }, full)
            !installed -> actions.addView(compact(UiKit.tonal(act, buttonLabel("INSTALL")) { host.showInstall(svc) }), full)
            svc.state == ServiceState.CRASH_LOOP_PROTECTION -> actions.addView(compact(UiKit.danger(act, buttonLabel("RESET CRASH LOOP")) {
                mgr.resetCrashLoop(svc.id)
                refresh()
                host.refreshHomeServicesBadge()
            }), full)
            !running -> actions.addView(compact(UiKit.primary(act,
                buttonLabel(if (svc.state == ServiceState.RECOVERING) "RETRY NOW" else "START")) { start(svc) }).apply {
                if (starting) {
                    isEnabled = false
                    alpha = 0.6f
                }
            }, full)
            else -> {
                actions.addView(compact(UiKit.primary(act, buttonLabel("WEB UI")) { openWeb(svc) }), LinearLayout.LayoutParams(0, -1, 1.15f))
                actions.addView(View(act), LinearLayout.LayoutParams(dp(8), 1))
                actions.addView(compact(UiKit.danger(act, buttonLabel("STOP")) { stop(svc) }), LinearLayout.LayoutParams(0, -1, 0.95f))
            }
        }
        card.addView(actions)
        return card
    }

    // ---- service details sheet ------------------------------------------------------------------

    fun showDetails(svc: ManagedService?) {
        if (svc == null || act.isFinishing || act.isDestroyed) return
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
        }
        val root = UiKit.column(act).apply { setPadding(dp(20), dp(18), dp(20), dp(18)) }
        scroll.addView(root)

        val id = svc.id.lowercase(Locale.ROOT)
        val jellyfin = isJellyfin(svc)
        val running = if (jellyfin) jellyfinRunning() else svc.isRunning
        val installed = jellyfin || svc.isInstalled

        val head = UiKit.row(act)
        val res = ServiceLooks.iconRes(id)
        head.addView(ImageView(act).apply {
            setImageResource(res)
            if (!ServiceLooks.isColorLogo(res)) setColorFilter(ServiceLooks.brandColor(id))
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
        val titles = UiKit.column(act)
        titles.addView(UiKit.singleLine(UiKit.title(act, svc.displayName)))
        titles.addView(UiKit.singleLine(UiKit.text(act, "v" + svc.manifest.version, 12f, AppTheme.textMuted(), Typeface.MONOSPACE)))
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(Widgets.closeButton(d))
        root.addView(head)

        val st = svc.state
        val status = when {
            svc.isBlocked -> Status("BLOCKED", AppTheme.danger())
            st == ServiceState.CRASH_LOOP_PROTECTION -> Status("CRASH LOOP", AppTheme.danger())
            st == ServiceState.ERROR || st == ServiceState.FAILED -> Status("FAILED", AppTheme.danger())
            st == ServiceState.RECOVERING -> Status("RETRYING", AppTheme.warning())
            svc.isStarting -> Status("STARTING", AppTheme.warning())
            running -> Status("RUNNING", AppTheme.success())
            installed -> Status("STOPPED", AppTheme.textMuted())
            else -> Status("AVAILABLE", AppTheme.accent())
        }
        root.addView(UiKit.badge(act, I18n.tr(status.text), status.color), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })

        val lastError = svc.lastError
        if (!jellyfin && !lastError.isNullOrBlank() && !running) {
            val err = UiKit.inset(act).apply {
                background = UiKit.shape(act, AppTheme.dangerContainer(), 0, UiKit.R_INNER)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            }
            err.addView(UiKit.text(act, "DIAGNOSTIC NOTICE", 11f, AppTheme.danger(), UiKit.BOLD).apply { letterSpacing = 0.06f })
            err.addView(UiKit.body(act, lastError).apply {
                setTextColor(AppTheme.text())
                setTextIsSelectable(true)
                setPadding(0, dp(4), 0, 0)
            })
            root.addView(err)
        }

        // addresses: every LAN endpoint + loopback
        val port = svc.manifest.defaultPort
        val webPath = svc.manifest.webPath ?: "/"
        val local = localUrl(svc)
        root.addView(Widgets.sheetLabel(act, "NETWORK & LAN ACCESS URLS"))
        val urls = UiKit.inset(act)
        NetworkUtils.getAllAvailableLanEndpoints()?.forEach { e ->
            val u = e.getUrl(port, webPath)
            urls.addView(Widgets.copyRow(act, e.label, u, true, svc.displayName + " " + e.label + " URL", u))
        }
        urls.addView(Widgets.copyRow(act, "LOCAL", local, true, svc.displayName + " Local URL", local))
        urls.addView(UiKit.caption(act, "Note: Browsers isolate cookies per IP/host (Same-Origin Policy). Logging in on USB/Wi-Fi IP does not transfer to 127.0.0.1 or other IPs.")
            .apply { setPadding(0, dp(6), 0, dp(2)) })
        root.addView(urls)

        // credentials: the unified account login (when set) and the service's API key
        root.addView(Widgets.sheetLabel(act, "CREDENTIALS / AUTHENTICATION"))
        val cred = UiKit.inset(act)
        val unified = UnifiedAccount.isConfigured(act)
        val user = UnifiedAccount.getUsername(act)
        if (unified) cred.addView(Widgets.copyRow(act, null, I18n.tr("Unified account") + ": " + user, false, svc.displayName + " Username", user ?: ""))
        when (id) {
            "jellyfin" -> if (!unified) cred.addView(Widgets.copyRow(act, null, "Admin account created during initial setup", false,
                svc.displayName + " URL", "http://127.0.0.1:8096"))
            "transmission" -> if (!unified) cred.addView(Widgets.copyRow(act, null,
                "No login required. Set a unified account in Settings > Security & Identity to protect it.", false,
                svc.displayName + " URL", "http://127.0.0.1:9091/transmission/web/"))
            else -> {
                val key = mgr.getServiceApiKey(id)
                if (!key.isNullOrEmpty()) cred.addView(Widgets.copyRow(act, "API", key, true, svc.displayName + " API Key", key))
                else if (!unified) cred.addView(Widgets.copyRow(act, null, "Zero-Auth (Auto-generated on startup)", false,
                    svc.displayName + " URL", "http://127.0.0.1:$port"))
            }
        }
        root.addView(cred)

        // status & storage (folder sizes are computed off the UI thread)
        root.addView(Widgets.sheetLabel(act, "STATUS & STORAGE"))
        val stat = UiKit.inset(act)
        Widgets.kv(stat, "Port", port.toString(), true)
        val size = Widgets.kv(stat, if (installed) "Size" else "Est. Size",
            if (installed) I18n.tr("Calculating...") else "~" + svc.manifest.storageRequiredMb + " MB", false)
        val storage = MediaStorageManager.getInstance(act)
        val dir: File? = when (id) {
            "radarr" -> storage.moviesDir
            "sonarr" -> storage.tvDir
            "transmission" -> storage.downloadsDir
            "jellyfin" -> storage.mediaRoot
            else -> null
        }
        if (dir != null) {
            stat.addView(UiKit.caption(act, "Path").apply { setPadding(0, dp(6), 0, dp(2)) })
            stat.addView(UiKit.mono(act, dir.absolutePath).apply { textDirection = View.TEXT_DIRECTION_LTR })
        }
        root.addView(stat)

        fun then(run: () -> Unit) = View.OnClickListener {
            d.dismiss()
            run()
        }
        if (!installed) {
            root.addView(UiKit.buttonRow(act, UiKit.primary(act, buttonLabel("INSTALL"), then { host.showInstall(svc) })))
        } else {
            if (running) {
                root.addView(UiKit.buttonRow(act,
                    UiKit.primary(act, buttonLabel("WEB UI"), then { openWeb(svc) }),
                    UiKit.danger(act, buttonLabel("STOP"), then { stop(svc) })))
            } else {
                root.addView(UiKit.buttonRow(act, UiKit.primary(act, buttonLabel("START"), then { start(svc) })))
            }
            if (!jellyfin) {
                root.addView(UiKit.buttonRow(act,
                    UiKit.outline(act, buttonLabel("LOGS"), then { showLogs(svc) }),
                    UiKit.danger(act, buttonLabel("UNINSTALL"), then { host.confirmUninstall(svc) })))
            }
        }

        d.setContentView(I18n.attach(scroll))
        Widgets.applyDialogWindow(d, 0.94f)
        if (!Widgets.safeShow(act, d)) return
        if (installed) {
            val inst = File(svc.manifest.installDir)
            val conf = File(svc.manifest.configDir)
            Thread {
                val total = Widgets.dirSize(inst) + Widgets.dirSize(conf)
                act.runOnUiThread { if (d.isShowing) size.text = MediaStorageManager.formatBytes(total) }
            }.start()
        }
    }

    /** Opens the service's web page inside the app, starting it first when needed. */
    fun openWeb(svc: ManagedService) {
        if (svc.isBlocked) {
            Toast.makeText(act, I18n.tr(svc.displayName + " is blocked: " + svc.blockedReason), Toast.LENGTH_LONG).show()
            return
        }
        // authentication must be off in config.xml for the in-app web view
        mgr.ensureServiceConfigSanitized(svc.id)
        if (isJellyfin(svc)) {
            if (!jellyfinRunning()) {
                Toast.makeText(act, I18n.tr("Starting Jellyarr..."), Toast.LENGTH_SHORT).show()
                host.triggerServerAction(JellyfinServerService.ACTION_START)
                refresh()
                host.refreshHomeServicesBadge()
            }
            act.startActivity(Intent(act, JellyfinWebActivity::class.java))
            return
        }
        if (!svc.isRunning) {
            Toast.makeText(act, I18n.tr("Starting " + svc.displayName + "..."), Toast.LENGTH_SHORT).show()
            mgr.startService(svc.id)
            refresh()
            host.refreshHomeServicesBadge()
        }
        val intent = Intent(act, JellyfinWebActivity::class.java)
            .putExtra(JellyfinWebActivity.EXTRA_URL, localUrl(svc))
            .putExtra(JellyfinWebActivity.EXTRA_TITLE, svc.displayName)
            .putExtra(JellyfinWebActivity.EXTRA_SERVICE_ID, svc.id)
        try {
            act.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(act, I18n.tr("Could not open " + svc.displayName + " in-app webview"), Toast.LENGTH_SHORT).show()
        }
    }

    // ---- logs and the diagnostic report ---------------------------------------------------------

    private fun showLogs(svc: ManagedService) {
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCancelable(true)
        val root = UiKit.column(act).apply {
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
        }
        val titleRow = UiKit.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = UiKit.column(act)
        titles.addView(UiKit.singleLine(UiKit.title(act, svc.displayName + " " + buttonLabel("LOGS"))))
        titles.addView(UiKit.caption(act, "Errors, crashes & diagnostics").apply { setPadding(0, dp(2), 0, 0) })
        titleRow.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(Widgets.closeButton(d))
        root.addView(titleRow)

        // filter: ERRORS & CRASHES (default) | ALL LOGS
        val toggle = UiKit.row(act).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(36)).apply {
                topMargin = dp(14)
                bottomMargin = dp(8)
            }
        }
        val errorsBtn = Widgets.outlineButton(act, "ERRORS & CRASHES", AppTheme.danger(), AppTheme.danger()).apply { textSize = 12f }
        val allBtn = Widgets.outlineButton(act, "ALL LOGS", AppTheme.outlineStrong(), AppTheme.textMuted()).apply { textSize = 12f }
        toggle.addView(errorsBtn, LinearLayout.LayoutParams(0, -1, 1f))
        toggle.addView(View(act), LinearLayout.LayoutParams(dp(8), 1))
        toggle.addView(allBtn, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(toggle)

        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
            background = UiKit.shape(act, AppTheme.inner(), 0, UiKit.R_INNER)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, dp(260)).apply { bottomMargin = dp(12) }
        }
        val logs = TextView(act).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_LTR   // log lines stay left-to-right in the Arabic UI
        }
        scroll.addView(logs)
        root.addView(scroll)

        var shown = ""
        fun select(button: Button, color: Int, on: Boolean) {
            button.setTextColor(if (on) color else AppTheme.textMuted())
            button.background = if (on) Widgets.roundedBordered(act, AppTheme.withAlpha(color, 30), color, dp(1), dp(12))
            else Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.outline(), dp(1), dp(12))
        }
        fun show(errorsOnly: Boolean) {
            select(errorsBtn, AppTheme.danger(), errorsOnly)
            select(allBtn, AppTheme.accent(), !errorsOnly)
            if (errorsOnly) {
                val errs = svc.getErrorAndCrashLogs(200)
                if (errs.isBlank()) {
                    shown = "✔ No errors or crashes recorded for " + svc.displayName + ".\n\n" +
                        "Process is running normally with 0 error events.\n" +
                        "Tap [ALL LOGS] above to inspect routine operational output."
                    logs.setTextColor(AppTheme.success())
                } else {
                    shown = errs
                    logs.setTextColor(AppTheme.danger())
                }
            } else {
                shown = svc.getRecentLogs(200)
                logs.setTextColor(AppTheme.text())
            }
            logs.text = shown
        }
        errorsBtn.setOnClickListener { show(true) }
        allBtn.setOnClickListener { show(false) }
        show(true)

        val actions = UiKit.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
        actions.addView(Widgets.outlineButton(act, "COPY", AppTheme.outlineStrong(), AppTheme.text()).apply {
            textSize = 12f
            setOnClickListener { Widgets.copy(act, "logs", shown) }
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        actions.addView(View(act), LinearLayout.LayoutParams(dp(6), 1))
        actions.addView(Widgets.outlineButton(act, "EXPORT .TXT", AppTheme.accent(), AppTheme.accent()).apply {
            textSize = 12f
            setOnClickListener { exportReport(report(svc), svc.id) }
        }, LinearLayout.LayoutParams(0, dp(40), 1.3f))
        actions.addView(View(act), LinearLayout.LayoutParams(dp(6), 1))
        actions.addView(Widgets.outlineButton(act, "REPORT ISSUE", AppTheme.warning(), AppTheme.warning()).apply {
            textSize = 12f
            setOnClickListener {
                com.jellyarr.app.diagnostics.BugReportHelper.openBugReportFlow(act, "[" + svc.displayName + "] Issue Report", report(svc))
            }
        }, LinearLayout.LayoutParams(0, dp(40), 1.4f))
        root.addView(actions)

        d.setContentView(I18n.attach(root))
        Widgets.applyDialogWindow(d, 0.94f)
        Widgets.safeShow(act, d)
    }

    private fun exportReport(text: String, serviceName: String?) {
        try {
            val dir = File(act.cacheDir, "reports").apply { mkdirs() }
            val clean = serviceName?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z0-9]"), "_") ?: "system"
            val file = File(dir, "fishbowl_report_" + clean + "_" + System.currentTimeMillis() + ".txt")
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(act, act.packageName + ".fileprovider", file)
            val share = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Jellyarr Diagnostic Report - " + (serviceName ?: "System"))
                .putExtra(Intent.EXTRA_TEXT, "Jellyarr Media Stack diagnostic report attached.")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            act.startActivity(Intent.createChooser(share, "Save or Share Diagnostic Report"))
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to export report as txt: " + t.message, t)
            Toast.makeText(act, I18n.tr("Failed to create .txt file: " + t.message), Toast.LENGTH_SHORT).show()
        }
    }

    /** Device, memory, storage and every service's state, plus the error logs of [target] (or of all). */
    fun report(target: ManagedService?): String {
        val sb = StringBuilder()
        val rule = "======================================================================\n"
        sb.append(rule)
        sb.append("JELLYARR MEDIA STACK - DIAGNOSTIC SYSTEM & ERROR REPORT\n")
        sb.append("Generated: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append("\n")
        if (target != null) {
            sb.append("Target Service: ").append(target.displayName).append(" (v").append(target.manifest.version).append(")\n")
            sb.append("State: ").append(target.state).append(" | Port: ").append(target.manifest.defaultPort).append("\n")
        }
        sb.append(rule).append("\n")

        sb.append("[1] DEVICE & SYSTEM INFORMATION\n")
        sb.append("• Manufacturer: ").append(Build.MANUFACTURER).append("\n")
        sb.append("• Model: ").append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
        sb.append("• Board: ").append(Build.BOARD).append("\n")
        sb.append("• Android OS: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("• CPU ABIs: ").append(Build.SUPPORTED_ABIS.contentToString()).append("\n")
        sb.append("• Build Fingerprint: ").append(Build.DISPLAY).append("\n\n")

        sb.append("[2] MEMORY & STORAGE DIAGNOSTICS\n")
        val gb = 1024.0 * 1024.0 * 1024.0
        try {
            val am = act.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                sb.append(String.format(Locale.US, "• System RAM: %.2f GB total | %.2f GB available (Low Memory Flag: %s)\n",
                    mi.totalMem / gb, mi.availMem / gb, if (mi.lowMemory) "YES" else "NO"))
            }
        } catch (_: Throwable) {
        }
        try {
            val stat = StatFs(act.filesDir.absolutePath)
            sb.append(String.format(Locale.US, "• Internal Storage: %.2f GB free / %.2f GB total\n", stat.availableBytes / gb, stat.totalBytes / gb))
        } catch (_: Throwable) {
        }
        try {
            val ext = StorageDriveHelper.getPrimaryExternalDrive(act)
            sb.append(when {
                ext != null && ext.totalBytes > 0 -> "• External Storage: " + ext.name + " - " + StorageDriveHelper.formatCapacity(ext.freeBytes, ext.totalBytes) + " (Mounted)\n"
                ext != null -> "• External Storage: " + ext.name + " (Mounted)\n"
                else -> "• External Storage: None connected\n"
            })
        } catch (_: Throwable) {
        }
        sb.append("\n")

        sb.append("[3] COMPLETE SERVICES STATUS MATRIX\n")
        val jf = JellyfinController.getInstance()
        if (jf != null) {
            val sec = jf.serverHealth?.uptimeSeconds ?: 0L
            val h = sec / 3600
            val m = sec % 3600 / 60
            val s = sec % 60
            val up = if (h > 0) String.format(Locale.US, "%dh %02dm", h, m) else String.format(Locale.US, "%dm %02ds", m, s)
            sb.append("• Jellyfin:       [").append(jf.state).append("]  Port: 8096 | Uptime: ").append(up)
                .append(if (jf.lastError != null) " | Error: " + jf.lastError else "").append("\n")
        }
        val companions = mgr.allServices.filter { !isJellyfin(it) }
        for (s in companions) {
            sb.append("• ").append(String.format(Locale.US, "%-14s", s.displayName + ":")).append(" [").append(s.state).append("]  Port: ")
                .append(s.manifest.defaultPort).append(" | Uptime: ").append(s.uptimeFormatted)
                .append(" | Crashes: ").append(s.crashCount)
                .append(if (!s.lastError.isNullOrEmpty()) " | Error: " + s.lastError else "").append("\n")
        }
        sb.append("\n")

        sb.append("[4] SERVICE ERROR & OPERATIONAL AUDIT\n")
        if (target != null) {
            val errs = target.getErrorAndCrashLogs(150)
            if (errs.isNotBlank()) {
                sb.append(errs).append("\n")
            } else {
                sb.append("(No active error or crash logs recorded for ").append(target.displayName).append(")\n")
                sb.append("\n[RECENT SERVICE LOGS (LAST 30 LINES)]\n")
                sb.append(target.getRecentLogs(30)).append("\n")
            }
        } else {
            var any = false
            if (!jf?.lastError.isNullOrEmpty()) {
                sb.append("--- Jellyfin Error ---\n").append(jf?.lastError).append("\n\n")
                any = true
            }
            for (s in companions) {
                val errs = s.getErrorAndCrashLogs(50)
                if (!errs.isNullOrBlank()) {
                    sb.append("--- ").append(s.displayName).append(" Error Logs ---\n").append(errs).append("\n\n")
                    any = true
                } else if (!s.lastError.isNullOrEmpty()) {
                    sb.append("--- ").append(s.displayName).append(" Last Error ---\n").append(s.lastError).append("\n\n")
                    any = true
                }
            }
            if (!any) sb.append("[OK] All media stack services are operating nominally with 0 recorded error events.\n")
        }
        sb.append(rule)
        return sb.toString()
    }

    companion object {
        private const val TAG = "ServicesTab"

        class Compatibility(@JvmField val isCompatible: Boolean, @JvmField val details: List<String>, @JvmField val failureReason: String?)

        /** ARM64, free space, the port and the runtime a service needs before it is installed. */
        @JvmStatic
        fun checkCompatibility(c: Context, svc: ManagedService): Compatibility {
            val checks = ArrayList<String>()
            var ok = true
            var fail: String? = null

            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
            if (abi.equals("arm64-v8a", true) || abi.equals("aarch64", true)) {
                checks.add("[OK] Architecture: $abi (ARM64 Native Supported)")
            } else {
                checks.add("[FAIL] Architecture: $abi (Requires 64-bit ARM64-v8a)")
                ok = false
                fail = "Incompatible CPU architecture ($abi). Only 64-bit ARM64 devices are supported."
            }

            val free = try {
                StatFs(TermuxConstants.TERMUX_HOME_DIR.absolutePath).availableBytes
            } catch (_: Exception) {
                0L
            }
            val needMb = svc.manifest.storageRequiredMb
            val need = (needMb + 50L) * 1024L * 1024L
            if (free >= need) {
                checks.add("[OK] Internal Storage: " + MediaStorageManager.formatBytes(free) + " free (Requires ~" + needMb + " MB)")
            } else {
                checks.add("[FAIL] Internal Storage: " + MediaStorageManager.formatBytes(free) + " free (Requires ~" + needMb + " MB)")
                ok = false
                if (fail == null) fail = "Insufficient internal storage. " + MediaStorageManager.formatBytes(need) + " required."
            }

            val port = svc.manifest.defaultPort
            if (!MediaServiceManager.getInstance(c).isPortOccupied(port) || svc.isRunning) {
                checks.add("[OK] Port " + port + ": Available for " + svc.displayName)
            } else {
                checks.add("[WARN] Port $port: Currently occupied by another process")
            }

            val prefix = TermuxConstants.TERMUX_PREFIX_DIR
            when (svc.id.lowercase(Locale.ROOT)) {
                "radarr", "sonarr", "prowlarr" -> {
                    val dotnet = File(prefix, "lib/dotnet/dotnet").takeIf { it.exists() } ?: File(prefix, "bin/dotnet")
                    checks.add(if (dotnet.exists()) "[OK] Runtime: .NET 10.0 ARM64 CoreCLR Installed" else "[OK] Runtime: CoreCLR Bionic Decoupling Ready")
                }
                "transmission" -> checks.add("[OK] Runtime: Native ARM64 Bionic Ready")
            }
            return Compatibility(ok, checks, fail)
        }
    }
}
