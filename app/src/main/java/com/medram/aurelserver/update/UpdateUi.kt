package com.medram.aurelserver.update

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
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
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.Widgets
import com.termux.R

/**
 * Everything the user sees of app updates: the bar pinned at the top while an update downloads or waits to be
 * installed, the "what's new" / "update available" / "ready to install" dialogs and the startup check. The page in
 * Settings is [UpdatesPage]; the downloading itself is UpdateManager's.
 */
class UpdateUi(private val act: Activity, private val host: Host) {
    interface Host {
        /** Opens Settings > Updates. */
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
            setPaddingRelative(dp(16), dp(4), dp(4), dp(4))
        }
        updateRow = row
        bannerText = UiKit.text(act, "", 14f, AppTheme.text(), UiKit.MEDIUM)
            .also { row.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }

        bannerInstall = UiKit.primary(act, I18n.tr("Install")) { mgr.installUpdate(act) }.apply { visibility = View.GONE }
            .also { row.addView(it, LinearLayout.LayoutParams(-2, dp(UiKit.CONTROL))) }

        // while downloading: cancel (the part already saved is kept, the next download resumes)
        bannerCancel = UiKit.outline(act, I18n.tr("Cancel")) {
            mgr.cancelDownload()
            toast("Download cancelled. It resumes from where it stopped next time.")
        }.apply { visibility = View.GONE }.also { row.addView(it, LinearLayout.LayoutParams(-2, dp(UiKit.CONTROL))) }

        // always there: opens the update details
        row.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_info_outline)
            setColorFilter(AppTheme.accent())
            scaleType = ImageView.ScaleType.CENTER
            background = UiKit.rowRipple(act)
            contentDescription = I18n.tr("Update details")
            setOnClickListener { showDetails() }
        }, LinearLayout.LayoutParams(dp(UiKit.CONTROL), dp(UiKit.CONTROL)))
        bar.addView(row)

        bannerProgress = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }.also { bar.addView(it, LinearLayout.LayoutParams(-1, dp(3))) }
        // A service install that goes on in the background (the card was hidden): same place, own row.
        val sRow = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(4), dp(8), dp(4))
            visibility = View.GONE
        }
        svcText = UiKit.text(act, "", 14f, AppTheme.text(), UiKit.MEDIUM)
            .also { sRow.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        sRow.addView(UiKit.outline(act, I18n.tr("Cancel")) { InstallTracker.cancel() }, LinearLayout.LayoutParams(-2, dp(UiKit.CONTROL)))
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
        val title = SettingsKit.buttonLabel(snap.title).orEmpty()
        svcText?.text = if (snap.percent > 0) F.tf("{0}: {1}%", title, snap.percent) else title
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
        install.text = I18n.tr(if (permissionNeeded) "Open settings" else "Install")
        install.setOnClickListener { if (permissionNeeded) mgr.openInstallPermissionSettings(act) else mgr.installUpdate(act) }
        val ver = mgr.latestVersionName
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
                text.text = F.tf("Downloading version {0}: {1}%", ver, pct)
                progress.progress = pct
            }
            verifying -> text.text = I18n.tr("Checking the download…")
            ready -> text.text = if (installing) F.tf("Version {0} waits until the service is installed", ver) else F.tf("Version {0} is ready to install", ver)
            else -> text.text = F.tf(if (mgr.getPartialBytes(act) > 0) "The download of version {0} is paused" else "Version {0} is available", ver)
        }
        bar.visibility = View.VISIBLE
    }

    // ---- dialogs ----------------------------------------------------------------------------------

    private fun toast(text: String) = android.widget.Toast.makeText(act, I18n.tr(text), android.widget.Toast.LENGTH_SHORT).show()

    private fun notesView(text: String): View = ScrollView(act).apply {
        addView(TextView(act).apply {
            this.text = text
            textSize = 14f
            typeface = UiKit.REGULAR
            textDirection = View.TEXT_DIRECTION_LTR   // release notes are written in English only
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
            refreshStatus()
            refreshBanner()
        }
    }

    // ---- Settings > Updates ---------------------------------------------------------------------

    private var page: UpdatesPage? = null

    fun buildSettingsSection(): View = UpdatesPage(act, this).also { page = it }.build()

    /** The state of the update changed: the Updates page shows it when it is open. */
    fun refreshStatus() {
        page?.refresh()
    }

    internal fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
    }

    /** Test versions on or off; on fetches the newest one right away instead of waiting for the next background check. */
    internal fun setBeta(on: Boolean) {
        mgr.isBetaEnabled = on
        UpdateNotifier.schedule(act)
        mgr.checkForUpdates(act, true)
        if (!on) return
        Thread({
            try {
                fetchAndDownload(UpdateNotifier.pick(act, UpdateNotifier.fetchLatest()), mgr.getCurrentVersionCode(act))
            } catch (_: Throwable) {
            }
        }, "aurel-beta-dl").start()
        askNotificationPermission()
    }
}
