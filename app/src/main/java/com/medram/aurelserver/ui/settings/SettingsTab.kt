package com.medram.aurelserver.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UiStyle
import com.medram.aurelserver.settings.AboutSettings
import com.medram.aurelserver.settings.AccountSettings
import com.medram.aurelserver.settings.AppearanceSettings
import com.medram.aurelserver.settings.BackupSettings
import com.medram.aurelserver.settings.CacheCleaner
import com.medram.aurelserver.settings.DownloadsSettings
import com.medram.aurelserver.settings.HelpSettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.settings.SettingsPages
import com.medram.aurelserver.settings.StartupSettings
import com.medram.aurelserver.settings.StorageSettings
import com.medram.aurelserver.settings.StremioSettings
import com.medram.aurelserver.settings.SubtitlesSettings
import com.medram.aurelserver.settings.TraktSettings
import com.medram.aurelserver.settings.WatchLinksSettings
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.shell.HeaderAction
import com.medram.aurelserver.update.UpdatesPage
import com.termux.BuildConfig
import com.termux.R
import java.io.File

/**
 * The Settings tab: a menu of twelve sections in four tabs, and a page that shows one of them. The pages live in the
 * settings package; this class lists them ([sections]), builds each the first time it is opened, and opens and closes
 * them. A new setting belongs in the section it is about, never in a new one that repeats part of another.
 */
class SettingsTab(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController
        fun autoStartIfEnabled()
        fun restartForTheme()
        /** Start, stop, install and remove the services: a full page with its own list. */
        fun companionServicesView(): View
        fun onCompanionServicesShown()
        fun servicesSummary(): String
        /** The one account of every service, shown in Account & linking. */
        fun accountCard(): Block
        fun pickBackupFile()
        fun requestBatteryExemption()
        fun applyUnifiedAccount()
        fun refreshHomeAccounts()
        fun updatesSection(): View
        fun showSetupOverlay()
        fun refreshSetupPermissions()
        fun showSettingsTab()
        /** Media tab > Download quality: the one place quality is set. */
        fun openDownloadQuality()
        fun openLogs()
    }

    val kit = SettingsKit(act)
    private fun dp(v: Int) = kit.dp(v)

    private var menuScroll: ScrollView? = null
    private var menu: SettingsMenu? = null
    private var detail: LinearLayout? = null
    private var detailBody: LinearLayout? = null
    private var detailScroll: ScrollView? = null
    private var detailTitle: LinearLayout? = null
    /** Holds a section that scrolls by itself instead of [detailScroll]. */
    private var detailPage: FrameLayout? = null

    /** The pages built so far. */
    private val pages = HashMap<String, View>()

    val isSectionOpen: Boolean get() = openName != null
    var openName: String? = null
        private set

    /** Scroll position of the open section, kept across a theme rebuild. */
    var detailScrollY: Int
        get() = detailScroll?.scrollY ?: 0
        set(v) {
            detailScroll?.let { sc -> sc.post { sc.scrollTo(0, v) } }
        }

    private var startup: StartupSettings? = null
    private var storage: StorageSettings? = null
    private var account: AccountSettings? = null
    private var subtitles: SubtitlesSettings? = null
    private var stremio: StremioSettings? = null
    private var trakt: TraktSettings? = null
    private val backup by lazy { BackupSettings(kit) { host.pickBackupFile() } }
    private val help by lazy {
        HelpSettings(kit, object : HelpSettings.Host {
            override fun controller() = host.controller()
            override fun showSetupOverlay() = host.showSetupOverlay()
            override fun openSettings(section: String) = openByName(section)
            override fun openLogs() = host.openLogs()
        })
    }
    private var lastStorageScanMs = 0L

    private val sections: List<SettingsSection> = listOf(
        SettingsSection(SettingsMenu.GENERAL, SettingsPages.APPEARANCE, R.drawable.ic_palette, { AppearanceSettings.summary(act) }) {
            AppearanceSettings(kit) { host.restartForTheme() }.build()
        },
        SettingsSection(SettingsMenu.GENERAL, SettingsPages.STARTUP, R.drawable.ic_power, { StartupSettings.summary(act) },
            attention = { StartupSettings.missing(act) > 0 }, onShow = { refreshPermissions() }) {
            StartupSettings(kit, object : StartupSettings.Host {
                override fun autoStartIfEnabled() = host.autoStartIfEnabled()
                override fun requestBatteryExemption() = host.requestBatteryExemption()
            }).also { startup = it }.build()
        },
        SettingsSection(SettingsMenu.GENERAL, SettingsPages.STORAGE, R.drawable.ic_storage,
            { F.joinDot(StorageSettings.summary(act), BackupSettings.summary(act)) }, onShow = { refreshBackup() }) {
            kit.pages(SettingsPages.STORAGE,
                "Space" to { StorageSettings(kit) { showClearCache() }.also { storage = it }.build() },
                "Backup" to { backup.build() },
            )
        },
        SettingsSection(SettingsMenu.SERVICES, SettingsPages.SERVICES, R.drawable.ic_services, { host.servicesSummary() },
            fullPage = true, onShow = { host.onCompanionServicesShown() }) { host.companionServicesView() },
        SettingsSection(SettingsMenu.SERVICES, SettingsPages.ACCOUNT, R.drawable.ic_key, { AccountSettings.summary(act) }, onShow = { refreshSecurity() }) {
            val card = host.accountCard() as? Block.Custom
            AccountSettings(kit, { card?.content?.invoke() }, object : AccountSettings.Host {
                override fun applyUnifiedAccount() = host.applyUnifiedAccount()
                override fun refreshHomeAccounts() = host.refreshHomeAccounts()
                override fun onLinked() = host.onCompanionServicesShown()
            }).also { account = it }.build()
        },
        SettingsSection(SettingsMenu.SERVICES, SettingsPages.DOWNLOADS, R.drawable.ic_downloads, { DownloadsSettings.summary(act) }) {
            DownloadsSettings(kit, { host.openDownloadQuality() }, { host.onCompanionServicesShown() }).build()
        },
        SettingsSection(SettingsMenu.ADDONS, SettingsPages.SUBTITLES, R.drawable.ic_feedback, { SubtitlesSettings.summary(act) },
            onShow = { subtitles?.refresh() }) {
            SubtitlesSettings(kit, object : SubtitlesSettings.Host {
                override fun restartJellyfin() = host.controller().restart(act)
                override fun openAddon() = openByName("Stremio & Nuvio")
            }).also { subtitles = it }.build()
        },
        SettingsSection(SettingsMenu.ADDONS, SettingsPages.APPS, R.drawable.ic_tv, { F.tr("Links, Aurel Player, Stremio and Nuvio") },
            onShow = { stremio?.refresh() }) {
            kit.pages(SettingsPages.APPS,
                "Links" to { WatchLinksSettings(kit).build() },
                "Stremio & Nuvio" to { StremioSettings(kit).also { stremio = it }.build() },
            )
        },
        SettingsSection(SettingsMenu.ADDONS, SettingsPages.TRAKT, R.drawable.ic_history, { TraktSettings.summary(act) }, onShow = { refreshTrakt() }) {
            TraktSettings(kit).also { trakt = it }.build()
        },
        SettingsSection(SettingsMenu.SYSTEM, SettingsPages.UPDATES, R.drawable.ic_refresh, { UpdatesPage.summary(act) }) { host.updatesSection() },
        SettingsSection(SettingsMenu.SYSTEM, SettingsPages.HELP, R.drawable.ic_shield, { F.tr("Check, playback test, repair, logs") },
            onShow = { help.check() }) { help.build() },
        SettingsSection(SettingsMenu.SYSTEM, SettingsPages.ABOUT, R.drawable.ic_info, { F.joinDot(BuildConfig.VERSION_NAME, F.tr("links and licences")) }) {
            AboutSettings(kit).build()
        },
    )

    fun build(): View {
        val root = FrameLayout(act)
        root.setBackgroundColor(AppTheme.bg())

        val ui = SettingsMenu(act, sections) { open(it) }.also { menu = it }
        val list = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
            addView(ui.view, LinearLayout.LayoutParams(-1, -2))
        }
        menuScroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }

        // the page of one section: a bar with Back and the name, then the section
        val d = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.bg())
            visibility = View.GONE
        }.also { detail = it }
        val bar = UiKit.row(act)
        bar.setPaddingRelative(dp(4), dp(4), dp(16), dp(4))
        bar.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(AppTheme.text())
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = I18n.tr("Back")
            isClickable = true
            isFocusable = true
            background = UiKit.rowRipple(act)
            setOnClickListener { closeSection() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val trail = UiKit.row(act).also { detailTitle = it }
        bar.addView(trail, LinearLayout.LayoutParams(0, dp(48), 1f))
        kit.onPage = { key ->
            if (key == openName) sections.firstOrNull { it.name == key }?.let { breadcrumb(it) }
        }
        d.addView(bar)

        val body = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }.also { detailBody = it }
        detailScroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }.also { d.addView(it, LinearLayout.LayoutParams(-1, 0, 1f)) }
        detailPage = FrameLayout(act).apply { visibility = View.GONE }.also { d.addView(it, LinearLayout.LayoutParams(-1, 0, 1f)) }
        root.addView(d, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    // -- Open and close --------------------------------------------------------------------------

    /** Shows the Settings tab and opens the section called [name], also by its older names; unknown names do nothing. */
    fun openByName(name: String) {
        val target = SettingsPages.find(name)
        val s = sections.firstOrNull { it.name == target.section } ?: return
        if (target.page >= 0 && !s.fullPage) {
            SettingsKit.openPage(s.name, target.page)
            pages.remove(s.name)   // built again on the page that was asked for
        }
        SettingsMenu.showTab(s.tab)
        host.showSettingsTab()
        open(s)
    }

    private fun breadcrumb(section: SettingsSection, page: String? = kit.pageTitles[section.name]) {
        val row = detailTitle ?: return
        row.removeAllViews()
        val path = SettingsPages.path(SettingsMenu.TABS[section.tab], section.name, page)
        path.forEachIndexed { index, name ->
            if (index > 0) row.addView(UiKit.text(act, if (I18n.isArabic()) "‹" else "›", 18f, AppTheme.text(), UiKit.BOLD))
            val label = UiKit.singleLine(UiKit.text(act, I18n.tr(name), 14f, AppTheme.text(), UiKit.BOLD))
            label.gravity = android.view.Gravity.CENTER
            label.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            label.setPadding(dp(4), 0, dp(4), 0)
            if (index < path.lastIndex) {
                label.isFocusable = true
                label.background = UiKit.rowRipple(act)
                label.setOnClickListener {
                    if (index == 0) {
                        SettingsMenu.showTab(section.tab)
                        closeSection()
                    } else {
                        detailScroll?.scrollTo(0, 0)
                        breadcrumb(section, null)
                        detailBody?.requestFocus(android.view.View.FOCUS_DOWN)
                    }
                }
            }
            row.addView(label, LinearLayout.LayoutParams(0, dp(48), if (index == 1) 1.8f else 1f))
        }
    }

    private fun open(s: SettingsSection) {
        val body = detailBody ?: return
        val page = detailPage ?: return
        body.removeAllViews()
        page.removeAllViews()
        val view = pages.getOrPut(s.name) { s.build().also { UiStyle.styleAllSwitches(act, it) } }
        (view.parent as? ViewGroup)?.removeView(view)
        if (s.fullPage) page.addView(view, FrameLayout.LayoutParams(-1, -1)) else body.addView(view)
        detailScroll?.visibility = if (s.fullPage) View.GONE else View.VISIBLE
        page.visibility = if (s.fullPage) View.VISIBLE else View.GONE
        breadcrumb(s)
        openName = s.name
        detailScroll?.scrollTo(0, 0)
        s.onShow()
        menuScroll?.visibility = View.GONE
        detail?.visibility = View.VISIBLE
    }

    /** Back from a section to the menu. False when no section was open. */
    fun closeSection(): Boolean {
        if (!isSectionOpen) return false
        detail?.visibility = View.GONE
        menuScroll?.visibility = View.VISIBLE
        detailBody?.removeAllViews()
        detailPage?.removeAllViews()
        openName = null
        menu?.refresh()
        return true
    }

    /** Back/tab re-tap: scroll up first, then close the section. */
    fun backOrScrollTop(): Boolean {
        val sc = detailScroll
        if (isSectionOpen && sc != null) {
            if (sc.visibility == View.VISIBLE && sc.scrollY > 0) sc.smoothScrollTo(0, 0) else closeSection()
            return true
        }
        menuScroll?.smoothScrollTo(0, 0)
        return false
    }

    // -- Something changed outside: the pages that show it --------------------------------------

    fun refreshTrakt() { trakt?.refresh() }

    /** The storage scan is expensive: at most every 30 s when merely opening the tab. */
    fun updateStorageInfo() {
        val now = SystemClock.elapsedRealtime()
        if (lastStorageScanMs != 0L && now - lastStorageScanMs < 30000) return
        lastStorageScanMs = now
        storage?.refresh()
    }

    fun showClearCache() = CacheCleaner.confirm(act) { storage?.refresh() }

    fun refreshPermissions() {
        host.refreshSetupPermissions()
        startup?.refresh()
        menu?.refresh()
    }

    fun refreshSecurity() { account?.refresh() }

    fun refreshBackup() = backup.refresh()
    fun restoreFromFile(file: File) = backup.restoreFromFile(file)
    fun restoreFromUri(uri: Uri) = backup.restoreFromUri(uri)

    /** The server changed its state. */
    fun refreshRuntimeStatus() = help.refresh()

    fun showReinstallConfirmation() = help.confirmReinstall()

    companion object {
        fun feedbackAction(act: Activity) = HeaderAction(
            R.drawable.ic_feedback, "Share feedback",
            Runnable { com.medram.aurelserver.settings.FeedbackSettings.show(act) },
        )

        fun supportAction(act: Activity) = HeaderAction(
            R.drawable.ic_kofi, "Support Aurel on Ko-fi",
            Runnable { openWebsite(act, "https://ko-fi.com/medram") }, caption = "Ko-fi",
        )

        private fun openWebsite(act: Activity, url: String) {
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: RuntimeException) {
                Toast.makeText(act, I18n.tr("Could not open the browser.") + "\n" + I18n.isolate(url), Toast.LENGTH_LONG).show()
            }
        }
    }
}
