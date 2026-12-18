package com.medram.aurelserver.ui.settings

import com.medram.aurelserver.Retheme
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.AurelQuickSettingsTileService
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UiStyle
import com.medram.aurelserver.diagnostics.BugReportHelper
import com.medram.aurelserver.diagnostics.DiagnosticsCentre
import com.medram.aurelserver.settings.AboutSettings
import com.medram.aurelserver.settings.AddonsSettings
import com.medram.aurelserver.settings.AppearanceSettings
import com.medram.aurelserver.settings.AutomationSettings
import com.medram.aurelserver.settings.BackupSettings
import com.medram.aurelserver.settings.CacheCleaner
import com.medram.aurelserver.settings.GeneralSettings
import com.medram.aurelserver.settings.PermissionsSettings
import com.medram.aurelserver.settings.IndexersSettings
import com.medram.aurelserver.settings.SyncSettings
import com.medram.aurelserver.settings.TrackerSettings
import com.medram.aurelserver.settings.SecuritySettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.settings.StorageSettings
import com.medram.aurelserver.settings.TraktSettings
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.shell.HeaderAction
import com.termux.R
import java.io.File

/**
 * The Settings tab: a menu page with one row per section and a detail page that shows one section.
 * The sections themselves live in the settings package; this class only lists them, opens and closes them,
 * and owns the runtime status card.
 */
class SettingsTab(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController
        fun autoStartIfEnabled()
        fun isMediaStackEnabled(): Boolean
        fun setMediaStackEnabled(enabled: Boolean)
        fun restartForTheme()
        /** The companion services page (start, stop, details, install, uninstall): a full page, not a card. */
        fun companionServicesView(): View
        fun onCompanionServicesShown()
        /** The unified account card shown in Settings > Sync. */
        fun accountCard(): com.medram.aurelserver.ui.page.Block
        fun pickBackupFile()
        fun requestBatteryExemption()
        fun applyUnifiedAccount()
        fun refreshHomeAccounts()
        fun updatesSection(kit: SettingsKit): View
        fun showSetupOverlay()
        fun refreshSetupPermissions()
        fun showSettingsTab()
        /** Media tab > Download quality: the one place quality is set. */
        fun openDownloadQuality()
        fun isRtl(): Boolean
    }

    val kit = SettingsKit(act)
    private fun dp(v: Int) = kit.dp(v)

    private var root: FrameLayout? = null
    private var menu: LinearLayout? = null
    private var detail: LinearLayout? = null
    private var detailBody: LinearLayout? = null
    private var detailScroll: ScrollView? = null
    private var detailTitle: TextView? = null
    /** Holds a section that scrolls by itself ([FULL_PAGE]) instead of [detailScroll]. */
    private var detailPage: FrameLayout? = null
    private var menuUi: SettingsMenu? = null
    private val entries = ArrayList<SettingsMenu.Entry>()
    private val sections = HashMap<String, View>()

    /** Menu rows that open something else instead of a section of their own. */
    private val links = HashMap<String, () -> Unit>()

    var isSectionOpen = false
        private set
    var openName: String? = null
        private set

    /** Scroll position of the open section, kept across a theme rebuild. */
    var detailScrollY: Int
        get() = detailScroll?.scrollY ?: 0
        set(v) {
            detailScroll?.let { sc -> sc.post { sc.scrollTo(0, v) } }
        }

    private var storage: StorageSettings? = null
    private var addons: AddonsSettings? = null
    private var trakt: TraktSettings? = null
    private var sync: SyncSettings? = null
    private var security: SecuritySettings? = null
    private var backup: BackupSettings? = null
    private var permissions: PermissionsSettings? = null
    private var runtimeStatus: TextView? = null
    private var retryBtn: Button? = null
    private var reinstallBtn: Button? = null
    private var lastStorageScanMs = 0L

    fun build(): View {
        val r = FrameLayout(act).also { root = it }
        r.setBackgroundColor(AppTheme.bg())

        val menuScroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val m = LinearLayout(act).also { menu = it }
        m.orientation = LinearLayout.VERTICAL
        m.setPadding(dp(16), dp(12), dp(16), dp(24))

        entries.clear()
        row("Appearance", AppearanceSettings.summary(act),
            AppearanceSettings(kit, {
                host.restartForTheme()
                menuUi?.setSummary("Appearance", AppearanceSettings.summary(act))
            }).build())
        row("General & Startup", "Auto-start, keep screen on, media stack", generalSection())
        row("Storage", "Aurel Server footprint and disk usage", storageSection())
        row("Automation", "Auto-recheck, Wi-Fi only", AutomationSettings(kit).build())
        row("Trackers", "Public trackers added to every torrent", TrackerSettings(kit).build())
        row("Companion services", "Start, stop, install and remove Radarr, Sonarr, Prowlarr and Transmission", host.companionServicesView())
        val account = host.accountCard() as? com.medram.aurelserver.ui.page.Block.Custom
        row("Sync", "Full sync of the services, automatic sync, unified account",
            SyncSettings(kit, { account?.content?.invoke() }, { host.onCompanionServicesShown() }).also { sync = it }.build())
        link("Download quality", "Resolution, size limits and filters, in the Media tab") { host.openDownloadQuality() }
        row("Indexers", "Ready-made Prowlarr sites for Radarr and Sonarr",
            IndexersSettings(kit) { host.onCompanionServicesShown() }.build())
        row("Playback & Streaming", "Codecs and transcoding", aboutSettings().buildStreaming())
        row("Addons & Subtitles", "Jellyfin languages, automatic subtitles, skip intro, Stremio & Nuvio", addonsSection())
        row("Watch links", "Aurel's own page inside the Jellyfin app, one link per user",
            com.medram.aurelserver.settings.WatchLinksSettings(kit).build())
        row("Trakt", "Account, watched history with Jellyfin and the Stremio addon, lists for Radarr / Sonarr",
            TraktSettings(kit).also { trakt = it }.build())
        row("Permissions & Health", "Background survival and system permissions", permissionsSection())
        row("Security & Identity", "Jellyfin users and service identity", securitySection())
        row("Diagnostics", "Health checks and crash reports", diagnosticsSection())
        row("Software Updates", "Check for new versions", host.updatesSection(kit))
        row("Backup & Restore", "Save and restore your configuration", backupSettings().build())
        row("About Aurel Server", "Specs, architecture and licenses", aboutSettings().build())

        val ui = SettingsMenu(act) { name ->
            val link = links[name]
            if (link != null) link() else sections[name]?.let { openSection(name, it) }
        }.also { menuUi = it }
        ui.setEntries(entries)
        ui.setActions(listOf(
            SettingsMenu.Action("GitHub", Runnable {
                openWebsite(act, "https://github.com/MedRAM-RAM/Aurel")
            }),
            SettingsMenu.Action("Report a bug", Runnable { BugReportHelper.openBugReportFlow(act, null, null) }),
        ))
        m.addView(ui.view, LinearLayout.LayoutParams(-1, -2))
        menuScroll.addView(m)
        r.addView(menuScroll, FrameLayout.LayoutParams(-1, -1))

        // Detail page: back bar + one section.
        val d = LinearLayout(act).also { detail = it }
        d.orientation = LinearLayout.VERTICAL
        d.setBackgroundColor(AppTheme.bg())
        d.visibility = View.GONE

        val bar = UiKit.row(act)
        bar.setPaddingRelative(dp(8), dp(6), dp(16), dp(6))
        val back = ImageView(act).apply {
            setImageResource(R.drawable.ic_back)
            Retheme.tint(this) { AppTheme.text() }
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Back"
            isClickable = true
            isFocusable = true
            background = UiKit.rowRipple(act)
            if (host.isRtl()) scaleX = -1f   // ic_back is not auto-mirrored
            setOnClickListener { closeSection() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = UiKit.singleLine(UiKit.title(act, "")).also { detailTitle = it }
        title.textSize = 18f
        title.setPaddingRelative(dp(8), 0, 0, 0)
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        d.addView(bar)

        val sc = ScrollView(act).also { detailScroll = it }
        sc.isVerticalScrollBarEnabled = false
        sc.overScrollMode = View.OVER_SCROLL_NEVER
        val body = LinearLayout(act).also { detailBody = it }
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(16), dp(8), dp(16), dp(24))
        sc.addView(body)
        d.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        val page = FrameLayout(act).also { detailPage = it }
        page.visibility = View.GONE
        d.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        r.addView(d, FrameLayout.LayoutParams(-1, -1))

        refreshStorage()
        return r
    }

    // -- Menu rows, open and close --------------------------------------------------------------

    private fun row(name: String, subtitle: String, section: View) {
        sections[name] = section
        UiStyle.styleAllSwitches(act, section)
        val (tab, icon) = when (name) {
            "Appearance" -> 0 to R.drawable.ic_palette
            "General & Startup" -> 0 to R.drawable.ic_settings
            "Storage" -> 0 to R.drawable.ic_storage
            "Automation" -> 1 to R.drawable.ic_bolt
            "Companion services" -> 1 to R.drawable.ic_services
            "Sync" -> 1 to R.drawable.ic_sync
            "Download quality" -> 1 to R.drawable.ic_tune
            "Indexers" -> 1 to R.drawable.ic_search
            "Playback & Streaming" -> 1 to R.drawable.ic_play
            "Addons & Subtitles" -> 2 to R.drawable.ic_puzzle
            "Trakt" -> 2 to R.drawable.ic_refresh
            "Permissions & Health" -> 3 to R.drawable.ic_shield
            "Security & Identity" -> 3 to R.drawable.ic_key
            "Diagnostics" -> 3 to R.drawable.ic_activity
            "Software Updates" -> 3 to R.drawable.ic_refresh
            "Backup & Restore" -> 3 to R.drawable.ic_backup
            else -> 3 to R.drawable.ic_info
        }
        entries.add(SettingsMenu.Entry(tab, name, subtitle, icon))
    }

    /** A menu row that leads somewhere else; it has no section page of its own. */
    private fun link(name: String, subtitle: String, open: () -> Unit) {
        links[name] = open
        entries.add(SettingsMenu.Entry(1, name, subtitle, R.drawable.ic_tune))
    }

    /** Show the Settings tab and open [name]; unknown names do nothing. */
    fun openByName(name: String) {
        val v = sections[name] ?: return
        host.showSettingsTab()
        openSection(name, v)
    }

    private fun openSection(name: String, section: View) {
        val body = detailBody ?: return
        val page = detailPage ?: return
        body.removeAllViews()
        page.removeAllViews()
        (section.parent as? ViewGroup)?.removeView(section)
        val full = name in FULL_PAGE
        if (full) page.addView(section, FrameLayout.LayoutParams(-1, -1)) else body.addView(section)
        detailScroll?.visibility = if (full) View.GONE else View.VISIBLE
        page.visibility = if (full) View.VISIBLE else View.GONE
        detailTitle?.text = I18n.tr(name)
        openName = name
        detailScroll?.scrollTo(0, 0)
        try {
            when (name) {
                "Permissions & Health" -> refreshPermissions()
                "Security & Identity" -> refreshSecurity()
                "Backup & Restore" -> refreshBackup()
                "Addons & Subtitles" -> addons?.refresh()
                "Companion services" -> host.onCompanionServicesShown()
                "Sync" -> sync?.refresh()
            }
        } catch (ignored: Throwable) {}
        (menu?.parent as? View)?.visibility = View.GONE
        detail?.visibility = View.VISIBLE
        isSectionOpen = true
    }

    /** Back from a section to the menu. False when no section was open. */
    fun closeSection(): Boolean {
        val d = detail
        if (!isSectionOpen || d == null) return false
        d.visibility = View.GONE
        (menu?.parent as? View)?.visibility = View.VISIBLE
        detailBody?.removeAllViews()
        detailPage?.removeAllViews()
        openName = null
        isSectionOpen = false
        return true
    }

    /** Back/tab re-tap: scroll up first, then close the section. */
    fun backOrScrollTop(): Boolean {
        val sc = detailScroll
        if (isSectionOpen && sc != null) {
            if (sc.visibility == View.VISIBLE && sc.scrollY > 0) sc.smoothScrollTo(0, 0) else closeSection()
            return true
        }
        (menu?.parent as? ScrollView)?.smoothScrollTo(0, 0)
        return false
    }

    fun refreshTrakt() { trakt?.refresh() }

    // -- Sections -------------------------------------------------------------------------------

    private fun header(title: String): TextView = TextView(act).apply {
        text = title
        textSize = 11f
        typeface = UiKit.BOLD
        letterSpacing = 0.08f
        setTextColor(AppTheme.textMuted())
        setPaddingRelative(dp(4), dp(6), 0, dp(6))
    }

    private fun divider(): View = View(act).apply {
        setBackgroundColor(AppTheme.outline())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(10); bottomMargin = dp(10) }
    }

    private fun generalSection(): View = GeneralSettings(kit, object : GeneralSettings.Host {
        override fun autoStartIfEnabled() = host.autoStartIfEnabled()
        override fun isMediaStackEnabled() = host.isMediaStackEnabled()
        override fun setMediaStackEnabled(enabled: Boolean) = host.setMediaStackEnabled(enabled)
    }).build()

    private fun storageSection(): View {
        storage = StorageSettings(kit, { showClearCache() })
        return storage!!.build()
    }

    fun refreshStorage() { storage?.refresh() }

    /** The storage scan is expensive: at most every 30 s when merely opening the tab. */
    fun updateStorageInfo() {
        val now = SystemClock.elapsedRealtime()
        if (lastStorageScanMs != 0L && now - lastStorageScanMs < 30000) return
        lastStorageScanMs = now
        refreshStorage()
    }

    fun showClearCache() {
        CacheCleaner.confirm(act) {
            updateStorageInfo()
            refreshStorage()
        }
    }

    private fun addonsSection(): View {
        addons = AddonsSettings(kit, Runnable { host.controller().restart(act) })
        return addons!!.build()
    }

    private fun diagnosticsSection(): View {
        val section = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        section.addView(header("DIAGNOSTICS CENTRE"))
        val card = UiKit.card(act)
        card.addView(TextView(act).apply {
            text = "System & Port Diagnostics"
            textSize = 15f
            typeface = UiKit.BOLD
            setTextColor(AppTheme.text())
        })
        card.addView(TextView(act).apply {
            text = "Audit companion service ports (collisions / zombies), device ABI compatibility, and disk headroom."
            textSize = 11f
            setTextColor(AppTheme.textMuted())
            setPadding(0, dp(2), 0, dp(12))
        })
        val run = Widgets.button(act, "RUN DIAGNOSTICS", AppTheme.inner(), AppTheme.accent())
        run.textSize = 10.5f
        run.setOnClickListener { DiagnosticsCentre(act).show() }
        card.addView(run, LinearLayout.LayoutParams(-1, dp(40)))
        section.addView(card)
        return section
    }

    private fun permissionsSection(): View {
        permissions = PermissionsSettings(kit, Runnable { host.requestBatteryExemption() })
        return Widgets.card(act, permissions!!.build())
    }

    fun refreshPermissions() {
        host.refreshSetupPermissions()
        permissions?.refresh()
    }

    private fun securitySection(): View {
        security = SecuritySettings(kit, object : SecuritySettings.Host {
            override fun applyUnifiedAccount() = host.applyUnifiedAccount()
            override fun refreshHomeAccounts() = host.refreshHomeAccounts()
        })
        return security!!.build()
    }

    fun refreshSecurity() { security?.refresh() }

    private fun aboutSettings() = AboutSettings(kit) { buildRuntimeStatusItem() }

    private fun backupSettings(): BackupSettings {
        if (backup == null) backup = BackupSettings(kit, Runnable { host.pickBackupFile() })
        return backup!!
    }

    fun refreshBackup() { backup?.refresh() }
    fun restoreFromFile(file: File) = backupSettings().restoreFromFile(file)
    fun restoreFromUri(uri: Uri) = backupSettings().restoreFromUri(uri)

    // -- Runtime status card and reinstall -------------------------------------------------------

    private fun buildRuntimeStatusItem(): View {
        val item = kit.sectionCard()
        item.addView(kit.subtitle("Runtime Components Status"))
        runtimeStatus = TextView(act).apply {
            textSize = 12f
            setTextColor(AppTheme.textSecondary())
            setPadding(0, dp(4), 0, dp(8))
        }
        item.addView(runtimeStatus)

        retryBtn = UiKit.primary(act, I18n.tr("RETRY SETUP"), null).apply {
            setOnClickListener {
                Toast.makeText(act, I18n.tr("Retrying Aurel Server setup..."), Toast.LENGTH_SHORT).show()
                host.controller().reinstallRuntime(act)
            }
            visibility = View.GONE
        }
        fun actionLayout() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        fun Button.fitLabel() {
            isSingleLine = false
            minimumHeight = dp(48)
        }
        retryBtn?.fitLabel()
        item.addView(retryBtn, actionLayout())
        item.addView(UiKit.tonal(act, I18n.tr("Setup and logs")) {
            host.showSetupOverlay()
        }.apply { fitLabel() }, actionLayout())

        val qs = UiKit.outline(act, I18n.tr("ADD QUICK SETTINGS TILE"), null).apply { fitLabel() }
        qs.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AurelQuickSettingsTileService.requestAddTile(act,
                    { Toast.makeText(act, I18n.tr("Aurel Server Quick Settings tile added!"), Toast.LENGTH_SHORT).show() },
                    { Toast.makeText(act, I18n.tr("Quick Settings tile request cancelled or already present."), Toast.LENGTH_SHORT).show() })
            } else {
                Toast.makeText(act, I18n.tr("To add the Aurel Server tile: swipe down twice from the top of your screen, tap Edit (pencil icon), and drag the Aurel Server tile into active tiles."), Toast.LENGTH_LONG).show()
            }
        }
        item.addView(qs, actionLayout())
        reinstallBtn = UiKit.danger(act, I18n.tr("REINSTALL RUNTIME")) {
            showReinstallConfirmation()
        }.apply { fitLabel() }
        item.addView(reinstallBtn, actionLayout())

        refreshRuntimeStatus()
        return item
    }

    fun refreshRuntimeStatus() {
        val tv = runtimeStatus ?: return
        val c = host.controller()
        val initialized = JellyfinBootstrapper.isInitialized(act)
        val lastErr = JellyfinBootstrapper.getLastError()
        val state = c.state ?: JellyfinController.State.UNINITIALIZED

        val sb = StringBuilder()
        if (state == JellyfinController.State.INITIALIZING) {
            sb.append("STATUS: EXTRACTING & CONFIGURING...\n")
            val msg = c.bootstrapProgressMessage
            if (!msg.isNullOrEmpty()) sb.append(msg).append(" (").append(c.bootstrapProgressPercent).append("%)\n")
            sb.append("Please keep the application open until installation finishes.")
            tv.setTextColor(AppTheme.warning())
        } else if (initialized) {
            sb.append("Installed and verified")
            tv.setTextColor(AppTheme.success())
        } else {
            sb.append("STATUS: INSTALLATION FAILED / INCOMPLETE\n")
            if (!lastErr.isNullOrEmpty()) sb.append("Error detail: ").append(lastErr).append("\n")
            else sb.append("One or more runtime components are missing from storage.\n")
            sb.append("Tap RETRY SETUP or REINSTALL RUNTIME to unpack fresh runtime binaries.")
            tv.setTextColor(AppTheme.danger())
        }
        tv.text = sb.toString()

        val failed = !initialized && state != JellyfinController.State.INITIALIZING && state != JellyfinController.State.STARTING
        val busy = state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING ||
            state == JellyfinController.State.STOPPING
        retryBtn?.let { it.visibility = if (failed) View.VISIBLE else View.GONE; it.isEnabled = !busy }
        reinstallBtn?.isEnabled = !busy
    }

    fun showReinstallConfirmation() {
        val tv = TextView(act).apply {
            text = "This will extract a fresh copy of Aurel Server and FFmpeg runtime files.\n\nYour existing media libraries, user accounts, database, and configurations will NOT be deleted."
            textSize = 11.5f
            setTextColor(AppTheme.textSecondary())
            setLineSpacing(dp(2).toFloat(), 1.15f)
        }
        Widgets.dialog(act, "Reinstall Aurel Server Runtime?", "Clean runtime re-extraction", tv,
            "REINSTALL", AppTheme.accent(), Runnable {
                Toast.makeText(act, I18n.tr("Beginning clean runtime extraction..."), Toast.LENGTH_SHORT).show()
                host.controller().reinstallRuntime(act)
            }, "CANCEL", null)
    }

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
                Toast.makeText(act, I18n.tr("Could not open browser: $url"), Toast.LENGTH_LONG).show()
            }
        }

        /** Sections that bring their own scrolling list. */
        private val FULL_PAGE = setOf("Companion services")
    }
}
