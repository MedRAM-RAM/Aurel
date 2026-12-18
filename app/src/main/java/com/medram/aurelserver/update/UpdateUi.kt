package com.medram.aurelserver.update

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.install.InstallTracker
import com.medram.aurelserver.UpdateManager
import com.medram.aurelserver.UpdateManager.State
import com.medram.aurelserver.UpdateNotifier
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.ui.Widgets

/**
 * Everything the user sees of app updates: the bar pinned at the top while an update downloads or waits to be
 * installed, the "what's new" / "update available" / "ready to install" dialogs, the startup check and the
 * Settings > Software Updates section. The downloading itself is UpdateManager's.
 */
class UpdateUi(private val act: Activity, private val host: Host) {
    interface Host {
        /** Opens Settings > Software Updates. */
        fun openUpdatesSection()

        /** The bar was shown or hidden: the top insets must be recomputed. */
        fun onBannerChanged()
    }

    private val mgr: UpdateManager get() = UpdateManager.getInstance(act)
    private val handler = Handler(Looper.getMainLooper())

    private var autoDownload = false
    private var startupCheckDone = false
    private var installPromptHandled = false

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    // ---- the update bar -------------------------------------------------------------------------

    /** The bar itself (null until [buildBanner]); its top padding is set by the activity's insets. */
    var banner: LinearLayout? = null
        private set
    private var bannerText: TextView? = null
    private var bannerProgress: ProgressBar? = null
    private var bannerInstall: Button? = null
    private var bannerCancel: Button? = null
    private var bannerLastPct = -1
    private var updateRow: View? = null
    private var svcRow: View? = null
    private var svcText: TextView? = null
    private var svcProgress: ProgressBar? = null
    private val trackerListener = Runnable { refreshBanner() }

    val isBannerShown: Boolean get() = banner?.visibility == View.VISIBLE

    fun buildBanner(): View {
        val bar = UiKit.column(act).apply {
            setBackgroundColor(AppTheme.card())
            visibility = View.GONE
        }
        val row = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(6), dp(8), dp(6))
        }
        updateRow = row
        bannerText = UiKit.text(act, "", 12.5f, AppTheme.text(), Typeface.create("sans-serif-medium", Typeface.NORMAL))
            .also { row.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }

        bannerInstall = Widgets.button(act, I18n.tr("Install Update"), AppTheme.accent(), AppTheme.onAccent()).apply {
            textSize = 11f
            visibility = View.GONE
            setOnClickListener { mgr.installUpdate(act) }
        }.also { row.addView(it, LinearLayout.LayoutParams(-2, dp(34))) }

        // while downloading: cancel (the part already saved is kept, the next download resumes)
        bannerCancel = Widgets.button(act, I18n.tr("Cancel"), AppTheme.card(), AppTheme.text()).apply {
            textSize = 11f
            visibility = View.GONE
            setOnClickListener {
                mgr.cancelDownload()
                toast("Download cancelled. It resumes from where it stopped next time.")
            }
        }.also { row.addView(it, LinearLayout.LayoutParams(-2, dp(34))) }

        // "!": always there, opens the update details
        row.addView(TextView(act).apply {
            text = "!"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(AppTheme.accent())
            background = UiKit.shape(act, AppTheme.accentContainer(), 0, UiKit.R_PILL)
            contentDescription = I18n.tr("Update details")
            setOnClickListener { showDetails() }
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(8) })
        bar.addView(row)

        bannerProgress = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }.also { bar.addView(it, LinearLayout.LayoutParams(-1, dp(3))) }
        // A service install that goes on in the background (the card was hidden): same place, own row.
        val sRow = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(6), dp(8), dp(6))
            visibility = View.GONE
        }
        svcText = UiKit.text(act, "", 12.5f, AppTheme.text(), Typeface.create("sans-serif-medium", Typeface.NORMAL))
            .also { sRow.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        sRow.addView(Widgets.button(act, I18n.tr("Cancel"), AppTheme.card(), AppTheme.text()).apply {
            textSize = 11f
            setOnClickListener { InstallTracker.cancel() }
        }, LinearLayout.LayoutParams(-2, dp(34)))
        svcRow = sRow
        bar.addView(sRow)
        svcProgress = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }.also { bar.addView(it, LinearLayout.LayoutParams(-1, dp(3))) }
        InstallTracker.addListener(trackerListener)
        banner = bar
        return bar
    }

    /** Draws the install row; true when it is showing. */
    private fun drawInstallRow(): Boolean {
        val snap = InstallTracker.current
        val row = svcRow ?: return false
        if (snap == null) {
            row.visibility = View.GONE
            svcProgress?.visibility = View.GONE
            return false
        }
        row.visibility = View.VISIBLE
        svcProgress?.visibility = View.VISIBLE
        svcProgress?.progress = snap.percent
        val title = snap.title.lowercase().replaceFirstChar { it.uppercase() }
        svcText?.text = title + (if (snap.percent > 0) " — " + snap.percent + "%" else "")
        return true
    }

    /**
     * The bar is pinned by the download (UpdateManager.pinBanner) and survives leaving and re-opening the app; it
     * cannot be closed (stable updates are mandatory) and goes away only when updates are stopped or the version
     * is installed. It shows the download percent, then an install button.
     */
    fun refreshBanner() {
        drawBanner()
        host.onBannerChanged()
    }

    private fun drawBanner() {
        val bar = banner ?: return
        val text = bannerText ?: return
        val progress = bannerProgress ?: return
        val install = bannerInstall ?: return
        val pinned = mgr.bannerCode
        val installing = drawInstallRow()
        if (mgr.isUpdatesStopped || pinned <= 0 || pinned <= mgr.getCurrentVersionCode(act)) {
            bannerLastPct = -1
            updateRow?.visibility = View.GONE
            bannerProgress?.visibility = View.GONE
            bar.visibility = if (installing) View.VISIBLE else View.GONE
            return
        }
        updateRow?.visibility = View.VISIBLE
        val st = mgr.currentState
        val verifying = st == State.VERIFYING
        // the running download is the truth, whatever state a parallel update check left behind
        val downloading = !verifying && (st == State.DOWNLOADING || mgr.isDownloadInProgress)
        val ready = mgr.isReadyToInstall(pinned) || st == State.DOWNLOAD_COMPLETE || st == State.VERIFICATION_SUCCESSFUL
        val permissionNeeded = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !act.packageManager.canRequestPackageInstalls()
        install.text = I18n.tr(if (permissionNeeded) "Open settings" else "Install Update")
        install.setOnClickListener { if (permissionNeeded) mgr.openInstallPermissionSettings(act) else mgr.installUpdate(act) }
        val ver = mgr.latestVersionName
        val v = if (ver.isNullOrEmpty()) "" else " v$ver"
        bannerCancel?.visibility = if (downloading) View.VISIBLE else View.GONE
        progress.visibility = if (downloading) View.VISIBLE else View.GONE
        install.visibility = if (!downloading && !verifying && ready) View.VISIBLE else View.GONE
        install.alpha = if (installing) 0.4f else 1f
        when {
            downloading -> {
                val total = mgr.totalApkSize
                val pct = if (total > 0) minOf(100L, mgr.downloadedBytes * 100 / total).toInt() else 0
                if (pct == bannerLastPct && bar.visibility == View.VISIBLE && !installing) return
                bannerLastPct = pct
                text.text = I18n.tr("Downloading update") + v + " — " + pct + "%"
                progress.progress = pct
            }
            verifying -> text.text = I18n.tr("Verifying update") + v + "..."
            ready -> text.text = I18n.tr("Update") + v + " " + I18n.tr("ready to install") + " — 100%" +
                (if (installing) " · " + I18n.tr("waits for the service install") else "")
            else -> text.text = I18n.tr("Update") + v + " " +
                I18n.tr(if (mgr.getPartialBytes(act) > 0) "download paused" else "available")
        }
        bar.visibility = View.VISIBLE
    }

    // ---- dialogs ----------------------------------------------------------------------------------

    private fun toast(text: String) = android.widget.Toast.makeText(act, I18n.tr(text), android.widget.Toast.LENGTH_SHORT).show()

    private fun notesView(text: String): View = ScrollView(act).apply {
        addView(TextView(act).apply {
            this.text = text
            textSize = 12f
            setTextColor(AppTheme.text())
            setLineSpacing(dp(2).toFloat(), 1.1f)
        })
        layoutParams = LinearLayout.LayoutParams(-1, dp(260))
    }

    private fun notesOrDefault(n: String?) = if (n.isNullOrBlank()) "No release notes." else n

    /** Bundled release notes (single source, also used as the GitHub release text). */
    private fun bundledNotes(): String = try {
        act.assets.open("release_notes.txt").use { it.readBytes().toString(Charsets.UTF_8).trim() }
    } catch (_: Throwable) {
        "No release notes available."
    }

    /** [thenContact]: the once-only qBittorrent message, then the once-only invitation to send suggestions or report problems, follow this dialog. */
    fun showWhatsNew(thenContact: Boolean = false) {
        val d = Widgets.dialog(act, "What's new", "Aurel Server v" + mgr.getCurrentVersionName(act),
            notesView(bundledNotes()), "OK", AppTheme.accent(), null, null, null)
        if (thenContact) d.setOnDismissListener { QbitIntro.showOnce(act) { ContactPrompt.showOnce(act, 300) } }
    }

    /** Once after each update: show the summary of the new version. */
    /** First run: this version's notes describe nothing the user has seen before, so they are never shown. */
    fun markWhatsNewSeen() {
        try {
            UpdateNotifier.setLastSeenVersion(act, mgr.getCurrentVersionCode(act))
        } catch (_: Throwable) {
        }
    }

    fun maybeShowWhatsNew() {
        try {
            val cur = mgr.getCurrentVersionCode(act)
            if (UpdateNotifier.lastSeenVersion(act) == cur) {
                // No release notes this time (first start after setup, or already read): the invitation still comes once.
                ContactPrompt.showOnce(act, 900)
                return
            }
            UpdateNotifier.setLastSeenVersion(act, cur)
            handler.postDelayed({ if (!act.isFinishing) showWhatsNew(thenContact = true) }, 600)
        } catch (_: Throwable) {
        }
    }

    private fun showNotice(l: UpdateNotifier.Latest) {
        Widgets.dialog(act, "Update available", "Aurel Server v" + l.name, notesView(notesOrDefault(l.notes)),
            I18n.tr(if (mgr.isReadyToInstall(l.code)) "Install Update" else "Download Update"),
            AppTheme.accent(), { beginInAppUpdate(l.code) }, null, null)
    }

    /** Details of the pending update from the "!" in the bar. */
    private fun showDetails() {
        val code = if (mgr.bannerCode > 0) mgr.bannerCode else mgr.latestVersionCode
        val ready = mgr.isReadyToInstall(code)
        Widgets.dialog(act, "Update available", "Aurel Server v" + (mgr.latestVersionName ?: ""),
            notesView(notesOrDefault(mgr.latestReleaseNotes)), if (ready) I18n.tr("Install Update") else null, AppTheme.accent(),
            if (ready) Runnable { mgr.installUpdate(act) } else null, "CLOSE", null)
    }

    /**
     * Asks to install a finished download, but only while the update bar is closed (an open bar already has the
     * install button). Asked again on every app start until the update is installed.
     */
    fun scheduleInstallPrompt() {
        handler.postDelayed({ maybeShowInstallPrompt() }, 1800)
    }

    private fun maybeShowInstallPrompt() {
        if (installPromptHandled || act.isFinishing) return
        val ready = mgr.readyCode
        if (ready <= mgr.getCurrentVersionCode(act) || !mgr.isReadyToInstall(ready)) return
        if (mgr.bannerCode == ready) return   // bar still open: no popup
        installPromptHandled = true
        Widgets.dialog(act, "Update ready to install", "Aurel Server v" + (mgr.latestVersionName ?: ""),
            notesView(notesOrDefault(mgr.latestReleaseNotes)), I18n.tr("Install Update"), AppTheme.accent(),
            { mgr.installUpdate(act) }, null, null)
    }

    /** Download, verify and open the installer from inside the app. */
    private fun beginInAppUpdate(code: Int) {
        host.openUpdatesSection()
        if (mgr.isReadyToInstall(code)) {
            mgr.restoreSavedState(act)
            mgr.installUpdate(act)
            return
        }
        autoDownload = true   // download once the check finds the update (installing is a separate tap)
        mgr.checkForUpdates(act, true)
    }

    // ---- checks -----------------------------------------------------------------------------------

    private fun fetchAndDownload(sel: UpdateNotifier.Latest, cur: Int) {
        if (sel.found() && sel.code > cur && sel.apkUrl.isNotEmpty() && !mgr.isReadyToInstall(sel.code) && mgr.isNetworkAllowedForAuto(act)) {
            mgr.downloadBlocking(act, sel.code, sel.name, sel.apkUrl, sel.shaUrl)
        }
    }

    /** Background lookup on app start; shows the in-app notice for a newer version. */
    fun startupCheck() {
        if (startupCheckDone || mgr.isUpdatesStopped) return
        startupCheckDone = true
        Thread({
            try {
                val r = UpdateNotifier.fetchLatest()
                val cur = mgr.getCurrentVersionCode(act)
                act.runOnUiThread {
                    val latest = UpdateNotifier.pick(act, r)
                    latestStatus?.text = if (latest.found())
                        "Latest: v" + latest.name + if (latest.code > cur) "  (newer than installed)" else "  (up to date)"
                    else "Latest: none published"
                    Thread({ fetchAndDownload(latest, cur) }, "fishbowl-auto-dl").start()
                    if (act.isFinishing) return@runOnUiThread
                    // "Update available" popup only when automatic download is off (otherwise the bar shows the
                    // download); a finished download is handled by the install prompt
                    if (mgr.isAutoDownloadEnabled) return@runOnUiThread
                    if (latest.found() && latest.code > cur && !mgr.isReadyToInstall(latest.code)) showNotice(latest)
                }
            } catch (_: Throwable) {
            }
        }, "fishbowl-update-startup").start()
    }

    /** The update notification was tapped. */
    fun handleIntent(intent: Intent?) {
        if (intent == null || !intent.getBooleanExtra(UpdateNotifier.EXTRA_OPEN_UPDATE, false)) return
        intent.removeExtra(UpdateNotifier.EXTRA_OPEN_UPDATE)
        if (mgr.isUpdatesStopped) return
        Thread({
            try {
                val l = UpdateNotifier.pick(act, UpdateNotifier.fetchLatest())
                val cur = mgr.getCurrentVersionCode(act)
                act.runOnUiThread { if (l.found() && l.code > cur && !act.isFinishing) showNotice(l) }
            } catch (_: Throwable) {
            }
        }, "fishbowl-update-intent").start()
    }

    fun dispose() {
        handler.removeCallbacksAndMessages(null)
        InstallTracker.removeListener(trackerListener)
    }

    val listener: UpdateManager.UpdateListener = object : UpdateManager.UpdateListener {
        override fun onUpdateStateChanged(state: State) {
            refreshStatus()
            refreshBanner()
            if (!autoDownload) return
            when (state) {
                State.UPDATE_AVAILABLE -> mgr.startDownload(act)
                State.VERIFICATION_SUCCESSFUL, State.UP_TO_DATE, State.DOWNLOAD_FAILED, State.VERIFICATION_FAILED,
                State.PERMISSION_REQUIRED, State.NETWORK_UNAVAILABLE, State.RELEASE_UNAVAILABLE -> autoDownload = false
                else -> {}
            }
        }

        override fun onDownloadProgress(bytesDownloaded: Long, totalBytes: Long) {
            showProgress(bytesDownloaded, totalBytes)
            refreshBanner()
        }
    }

    // ---- Settings > Software Updates --------------------------------------------------------------

    private var statusText: TextView? = null
    private var actionBtn: Button? = null
    private var forceBtn: Button? = null
    private var latestStatus: TextView? = null

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
    }

    fun buildSettingsSection(kit: SettingsKit): View {
        val content = UiKit.column(act)

        val row = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        val texts = UiKit.column(act)
        texts.addView(UiKit.text(act, "Software Version", 13.5f, AppTheme.text(), UiKit.BOLD))
        statusText = UiKit.text(act, "v" + com.termux.BuildConfig.VERSION_NAME + " (Installed)", 11f, AppTheme.textMuted(), null)
            .apply { setPadding(0, dp(2), 0, 0) }.also { texts.addView(it) }
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        actionBtn = Widgets.button(act, "CHECK FOR UPDATES", AppTheme.accent(), AppTheme.onAccent()).apply { textSize = 10f }
            .also { row.addView(it, LinearLayout.LayoutParams(-2, dp(34))) }
        content.addView(row)

        forceBtn = Widgets.button(act, "Force Re-download / Test OTA", AppTheme.card(), AppTheme.success()).apply { visibility = View.GONE }
            .also { content.addView(it, LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(6) }) }
        content.addView(kit.divider())

        // stable updates are mandatory: the only switch is the one that stops them
        content.addView(kit.sectionHeader("STABLE RELEASES").apply { setPaddingRelative(0, 0, 0, 0) })
        content.addView(UiKit.text(act, "Aurel Server updates itself from the official stable releases. You get a notification and a notice in the app for every new version.",
            11f, AppTheme.textMuted(), null).apply { setPadding(0, dp(2), 0, dp(4)) })
        latestStatus = UiKit.text(act, "Latest: not checked yet", 11f, AppTheme.textSecondary(), null)
            .apply { setPadding(0, dp(4), 0, dp(6)) }.also { content.addView(it) }
        content.addView(kit.switchRow("Stop over-the-air updates",
            "Turns off update checks, notifications, downloads and the update bar. Off by default; turn it back off to receive updates again.",
            mgr.isUpdatesStopped) { _, checked ->
            mgr.isUpdatesStopped = checked
            UpdateNotifier.schedule(act)
            if (!checked) {
                askNotificationPermission()
                mgr.checkForUpdates(act, true)
            }
            refreshStatus()
            refreshBanner()
        })
        content.addView(kit.divider())

        content.addView(UiKit.text(act, "Background check interval", 13.5f, AppTheme.text(), UiKit.BOLD))
        content.addView(intervalChips())
        content.addView(kit.divider())

        content.addView(UiKit.caption(act, I18n.tr("Stable versions download by themselves in the background and wait for you to install them. Interrupted downloads resume automatically."))
            .apply { setPadding(0, dp(4), 0, dp(8)) })
        content.addView(kit.switchRow("Beta builds",
            "On: test (beta) versions are also checked for and downloaded automatically, like stable ones. Off: only stable versions.",
            mgr.isBetaEnabled) { _, checked ->
            mgr.isBetaEnabled = checked
            UpdateNotifier.schedule(act)
            mgr.checkForUpdates(act, true)
            if (checked) {
                // fetch the newest beta right away instead of waiting for the next background check
                Thread({
                    try {
                        fetchAndDownload(UpdateNotifier.pick(act, UpdateNotifier.fetchLatest()), mgr.getCurrentVersionCode(act))
                    } catch (_: Throwable) {
                    }
                }, "aurel-beta-dl").start()
                askNotificationPermission()
            }
        })
        content.addView(kit.switchRow("Automatic download on Wi-Fi only", "Do not use mobile data for automatic update downloads.",
            mgr.isAutoDownloadWifiOnly) { _, checked -> mgr.isAutoDownloadWifiOnly = checked })

        content.addView(Widgets.button(act, "WHAT'S NEW IN THIS VERSION", AppTheme.card(), AppTheme.accent()).apply {
            textSize = 10.5f
            setOnClickListener { showWhatsNew() }
        }, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(8) })
        content.addView(kit.divider())

        content.addView(kit.sectionHeader("COMPANION SERVICES & ENGINES").apply { setPaddingRelative(0, dp(10), 0, dp(4)) })
        for (svc in mgr.universalServiceVersionMatrix) {
            content.addView(serviceRow(svc))
            content.addView(kit.divider())
        }
        refreshStatus()
        return Widgets.card(act, content)
    }

    private fun intervalChips(): View {
        val row = UiKit.row(act).apply { setPadding(0, dp(8), 0, dp(4)) }
        val hours = intArrayOf(6, 12, 24)
        val btns = hours.map { h -> Widgets.button(act, "$h H", AppTheme.inner(), AppTheme.textSecondary()).apply { textSize = 10.5f } }
        fun paint(selected: Int) = btns.forEachIndexed { k, b ->
            val sel = hours[k] == selected
            b.setTextColor(if (sel) AppTheme.onAccent() else AppTheme.textSecondary())
            b.background = Widgets.rounded(act, if (sel) AppTheme.accent() else AppTheme.inner(), dp(10))
        }
        btns.forEachIndexed { i, b ->
            b.setOnClickListener {
                UpdateNotifier.setIntervalHours(act, hours[i])
                paint(hours[i])
            }
            row.addView(b, LinearLayout.LayoutParams(0, dp(36), 1f).apply { if (i < hours.size - 1) marginEnd = dp(8) })
        }
        val current = UpdateNotifier.intervalHours(act)
        btns.forEachIndexed { k, b ->
            if (hours[k] == current) {
                b.setTextColor(AppTheme.onAccent())
                b.background = Widgets.rounded(act, AppTheme.accent(), dp(10))
            }
        }
        return row
    }

    private fun serviceRow(svc: UpdateManager.ServiceVersionInfo): View {
        val row = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val texts = UiKit.column(act)
        texts.addView(UiKit.text(act, svc.displayName, 13f, AppTheme.text(), UiKit.BOLD))
        texts.addView(UiKit.text(act, "v" + svc.installedVersion + " • " + svc.notes, 11f, AppTheme.textMuted(), null)
            .apply { setPadding(0, dp(2), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        val jellyfin = "jellyfin".equals(svc.serviceId, ignoreCase = true)
        val (label, fg, bg, border) = when {
            jellyfin -> listOf("[v12.4 COMPATIBLE]", AppTheme.accent(), AppTheme.accentContainer(), AppTheme.accent())
            svc.updateAvailable -> listOf("[UPDATE]", AppTheme.warning(), AppTheme.warningContainer(), AppTheme.warningContainer())
            else -> listOf("[UP TO DATE]", AppTheme.success(), AppTheme.successContainer(), AppTheme.successContainer())
        }
        row.addView(UiKit.text(act, label as String, 10f, fg as Int, UiKit.BOLD).apply {
            background = Widgets.roundedBordered(act, bg as Int, border as Int, dp(1), dp(6))
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }, LinearLayout.LayoutParams(-2, -2))

        if (jellyfin) {
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener {
                val report = mgr.checkJellyfin124Compatibility(act)
                val tv = UiKit.text(act, report.summary, 11.5f, AppTheme.text(), Typeface.MONOSPACE).apply {
                    setLineSpacing(dp(3).toFloat(), 1.2f)
                    setPadding(0, dp(4), 0, dp(8))
                }
                Widgets.dialog(act, "JELLYFIN v12.4 COMPATIBILITY", "System Requirements & Architecture Verification",
                    tv, "OK", AppTheme.accent(), null, null, null)
            }
        }
        return row
    }

    private fun versionInfo(): String {
        val sb = StringBuilder()
        sb.append("- Installed Build: v").append(mgr.getCurrentVersionName(act)).append(" (Build ").append(mgr.getCurrentVersionCode(act)).append(")\n")
        sb.append("- Update Channel: ").append(CHANNEL).append("\n")
        if (mgr.latestVersionCode > 0) {
            sb.append("- Latest on GitHub: v").append(mgr.latestVersionName).append(" (Build ").append(mgr.latestVersionCode).append(")\n")
        }
        return sb.append("\n").toString()
    }

    /** Redraws the status line and the action button of the Software Updates section. */
    fun refreshStatus() {
        val status = statusText ?: return
        val btn = actionBtn ?: return
        val cur = mgr.getCurrentVersionCode(act)
        val info = versionInfo()
        forceBtn?.visibility = View.GONE

        if (mgr.isUpdatesStopped) {
            status.text = info + "Status: Over-the-air updates are stopped. Turn off \"Stop over-the-air updates\" to receive them again."
            btn.visibility = View.GONE
            return
        }

        fun action(label: String, run: () -> Unit) {
            btn.text = label
            btn.visibility = View.VISIBLE
            btn.setOnClickListener { run() }
        }
        val check = { mgr.checkForUpdates(act, true) }
        val download = { mgr.startDownload(act) }
        val install = { mgr.installUpdate(act) }

        when (mgr.currentState) {
            State.IDLE -> {
                status.text = info + "Status: Ready to check GitHub for updates."
                action("Check for updates", check)
            }
            State.CHECKING -> {
                status.text = info + "Checking GitHub releases for " + CHANNEL + "..."
                btn.visibility = View.GONE
            }
            State.UP_TO_DATE -> {
                val latest = mgr.latestVersionCode
                status.text = info + when {
                    latest > 0 && cur > latest -> "Status: You are running an active development build (Build $cur), which is newer than the latest GitHub release (Build $latest). All integrated companion services are up to date."
                    latest > 0 && cur == latest -> "Status: You're running the latest official release for $CHANNEL. All integrated companion services are up to date."
                    else -> "Status: Your app and all integrated services are up to date."
                }
                action("Check for updates", check)
                val force = forceBtn
                if (force != null && mgr.apkUrl.isNotEmpty()) {
                    force.visibility = View.VISIBLE
                    force.text = "Force Re-download (v" + mgr.latestVersionName + ")"
                    force.setOnClickListener { download() }
                }
            }
            State.UPDATE_AVAILABLE -> {
                val partial = mgr.getPartialBytes(act)
                status.text = info + "Status: Update Available! (v" + mgr.latestVersionName + ")" +
                    (if (partial > 0) "\nSaved so far: " + partial / (1024 * 1024) + " MB - the download will resume from here." else "") +
                    "\n\nWhat's new:\n" + mgr.latestReleaseNotes
                action(I18n.tr("Download Update"), download)
            }
            State.DOWNLOADING -> {
                status.text = info + "Status: Downloading update..."
                action(I18n.tr("Cancel download")) { mgr.cancelDownload() }
            }
            State.DOWNLOAD_COMPLETE -> {
                status.text = info + "Status: Update downloaded successfully."
                action(I18n.tr("Install Update"), install)
            }
            State.VERIFYING -> {
                status.text = info + "Status: Verifying SHA-256 package checksum..."
                btn.visibility = View.GONE
            }
            State.VERIFICATION_SUCCESSFUL -> {
                status.text = info + "Status: Update downloaded and verified. It is saved on this device - you can install it now or later without downloading again."
                action(I18n.tr("Install Update"), install)
            }
            State.VERIFICATION_FAILED -> {
                status.text = info + "Status: Update verification failed (corrupt file)."
                action(I18n.tr("Download Update"), download)
            }
            State.PERMISSION_REQUIRED -> {
                status.text = info + "Status: Permission to install unknown apps is required."
                action("Open settings") { mgr.openInstallPermissionSettings(act) }
            }
            State.DOWNLOAD_FAILED -> {
                status.text = info + "Status: Update download failed. Check network connection."
                action(I18n.tr("Download Update"), download)
            }
            State.NETWORK_UNAVAILABLE -> {
                status.text = info + "Status: Unable to reach GitHub or rate limit exceeded. Please check connection."
                action("Check for updates", check)
            }
            State.RELEASE_UNAVAILABLE -> {
                status.text = info + "Status: No releases currently available for $CHANNEL."
                action("Check for updates", check)
            }
            else -> {}
        }
    }

    private fun showProgress(downloaded: Long, total: Long) {
        val status = statusText ?: return
        val info = "- Installed: v" + mgr.getCurrentVersionName(act) + " (" + mgr.getCurrentVersionCode(act) + ") - " + CHANNEL + "\n\n"
        val pct = if (total > 0) (downloaded * 100 / total).toInt() else 0
        status.text = info + "Downloading update: Aurel Server v" + mgr.latestVersionName + "\n" + pct + "%\nProgress: " +
            downloaded / (1024 * 1024) + " MB / " + total / (1024 * 1024) + " MB"
    }

    private companion object {
        const val CHANNEL = "Stable Channel"
    }
}
