package com.medram.aurelserver.shots

import android.app.Activity
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.Text
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.JellyfinMediaSetup
import com.medram.aurelserver.settings.AccountSettings
import com.medram.aurelserver.settings.HelpSettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.settings.SettingsPages
import com.medram.aurelserver.settings.StorageSettings
import com.medram.aurelserver.settings.WatchLinksSettings
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.services.ServicesTab
import com.medram.aurelserver.ui.settings.SettingsTab
import com.medram.aurelserver.update.UpdateUi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Settings: the menu, and every section as it opens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class SettingsShots {

    private class Host(private val a: Activity) : SettingsTab.Host {
        private val services = ServicesTab(a, object : ServicesTab.Host {
            override fun controller(): JellyfinController? = null
            override fun isShown() = true
            override fun isMediaStackEnabled() = true
            override fun setMediaStackEnabled(enabled: Boolean) {}
            override fun showInstallServices() {}
            override fun showUninstallServices() {}
            override fun refreshHomeServicesBadge() {}
            override fun triggerServerAction(action: String) {}
            override fun showInstall(svc: ManagedService) {}
            override fun confirmUninstall(svc: ManagedService) {}
            override fun lanIp(): String? = "192.168.1.20"
        })
        override fun controller(): JellyfinController = JellyfinController.getInstance()
        override fun autoStartIfEnabled() {}
        override fun restartForTheme() {}
        override fun companionServicesView(): View = services.build()
        override fun onCompanionServicesShown() { services.onShown() }
        override fun servicesSummary() = services.summary()
        override fun accountCard(): Block = com.medram.aurelserver.ui.account.UnifiedAccountUi(a, object : com.medram.aurelserver.ui.account.UnifiedAccountUi.Host {
            override fun openWeb(svc: ManagedService) {}
            override fun refreshSecurity() {}
        }).block
        override fun pickBackupFile() {}
        override fun requestBatteryExemption() {}
        override fun applyUnifiedAccount() {}
        override fun refreshHomeAccounts() {}
        override fun updatesSection(): View = UpdateUi(a, object : UpdateUi.Host {
            override fun openUpdatesSection() {}
            override fun onBannerChanged() {}
        }).buildSettingsSection()
        override fun showSetupOverlay() {}
        override fun refreshSetupPermissions() {}
        override fun showSettingsTab() {}
        override fun openDownloadQuality() {}
        override fun openLogs() {}
    }

    private fun menu(name: String, look: Int, tab: Int, arabic: Boolean = true) {
        val a = Shots.activity(arabic)
        AppTheme.setLook(a, look)
        com.medram.aurelserver.ui.settings.SettingsMenu.showTab(tab)
        Shots.view(a, name, SettingsTab(a, Host(a)).build(), 1500)
    }

    @Test fun menuGeneral() = menu("settings_menu_0", 0, 0)
    @Test fun menuServices() = menu("settings_menu_1", 1, 1)
    @Test fun menuAddons() = menu("settings_menu_2", 3, 2)
    @Test fun menuSystem() = menu("settings_menu_3", 0, 3, false)

    /** Section [name] as it opens; [prepare] fills in what only a phone with a server would have. */
    private fun section(shot: String, name: String, look: Int = 0, height: Int = 2600, prepare: (AppCompatActivity) -> Unit = {}) {
        val a = Shots.activity()
        AppTheme.setLook(a, look)
        prepare(a)
        val tab = SettingsTab(a, Host(a))
        val v = tab.build()
        tab.openByName(name)
        Shots.view(a, shot, v, height)
    }

    @Test @Config(qualifiers = "ar-ldrtl-w320dp-h720dp-xhdpi")
    fun playerDownloads() = section("settings_player_320", "Watch links", height = 1800)

    @Test fun startup() = section("settings_startup", "General & Startup")
    @Test fun permissions() = section("settings_permissions", "Permissions & Health")
    @Test fun backup() = section("settings_backup", "Backup & Restore")
    @Test fun services() = section("settings_services", SettingsPages.SERVICES)
    @Test fun account() = section("settings_account", "Security & Identity") { com.medram.aurelserver.UnifiedAccount.save(it, "ali", "secret123") }
    @Test fun downloads() = section("settings_downloads", "Trackers")
    @Test fun indexers() = section("settings_indexers", "Indexers")
    @Test fun languages() = section("settings_languages", SettingsPages.SUBTITLES, prepare = ::subtitlePrefs)
    @Test fun stremio() = section("settings_stremio", "Stremio & Nuvio", 1)
    @Test fun trakt() = section("settings_trakt", SettingsPages.TRAKT)
    @Test fun updates() = section("settings_updates", SettingsPages.UPDATES, 1)
    @Test fun about() = section("settings_about", SettingsPages.ABOUT, height = 3400)

    @Test fun subtitles() {
        SettingsKit.openPage(SettingsPages.SUBTITLES, 1)
        section("settings_subtitles", SettingsPages.SUBTITLES, prepare = ::subtitlePrefs)
        SettingsKit.openPage(SettingsPages.SUBTITLES, 0)
    }

    private fun subtitlePrefs(a: AppCompatActivity) {
        JellyfinMediaSetup.prefs(a).edit().putString("meta", "ar").putString("audio", "jpn").putString("subs", "ara,eng,fre")
            .putString("intro_status", "Active: intros are found when an episode is added.").commit()
    }

    private fun page(a: AppCompatActivity, shot: String, v: View, height: Int = 2400) = Shots.view(a, shot, android.widget.ScrollView(a).apply {
        setPadding(32, 0, 32, 0)
        addView(v)
    }, height)

    @Test fun storage() {
        val a = Shots.activity()
        val s = StorageSettings(SettingsKit(a), Runnable {})
        val v = s.build()
        s.preview(SAMPLE_SPACE)
        page(a, "settings_storage", v)
    }

    @Test fun linking() {
        val a = Shots.activity()
        SettingsKit.openPage(SettingsPages.ACCOUNT, 1)
        val s = AccountSettings(SettingsKit(a), { Text("") }, object : AccountSettings.Host {
            override fun applyUnifiedAccount() {}
            override fun refreshHomeAccounts() {}
            override fun onLinked() {}
        })
        val v = s.build()
        s.preview(listOf(
            "… Preparing storage folders (movies / series / downloads)",
            "✓ Transmission is linked",
            "✓ Radarr is linked",
            "✗ Could not link Transmission into Sonarr: HTTP 400: Cannot use Category and Directory",
            "✗ Sonarr is not fully linked",
        ), false, "Not linked: Sonarr")
        page(a, "settings_linking", v)
        SettingsKit.openPage(SettingsPages.ACCOUNT, 0)
    }

    @Test fun watchLinks() {
        val a = Shots.activity()
        val s = WatchLinksSettings(SettingsKit(a))
        val v = s.build()
        s.preview(listOf("1" to "ali", "2" to "Sara"))
        page(a, "settings_links", v, 3000)
    }

    @Test fun help() {
        val a = Shots.activity()
        val s = HelpSettings(SettingsKit(a), object : HelpSettings.Host {
            override fun controller() = JellyfinController.getInstance()
            override fun showSetupOverlay() {}
            override fun openSettings(section: String) {}
            override fun openLogs() {}
        })
        val v = s.build()
        s.preview(listOf(
            HelpSettings.Check("Phone", "It can run the server.", true),
            HelpSettings.Check("Permissions", "1 permission is missing", false, "Allow"),
            HelpSettings.Check("Space", F.tf("{0} free", F.size(GB)), false, "Free up space"),
        ))
        page(a, "settings_help", v)
    }

    @Test fun traktLists() {
        val a = Shots.activity()
        SettingsKit.openPage(SettingsPages.TRAKT, 2)
        val tab = SettingsTab(a, Host(a))
        val v = tab.build()
        tab.openByName(SettingsPages.TRAKT)
        Shots.view(a, "settings_trakt_lists", v, 2400)
        SettingsKit.openPage(SettingsPages.TRAKT, 0)
    }

    private companion object {
        const val GB = 1L shl 30
        val SAMPLE_SPACE = StorageSettings.Space(18 * GB, 128 * GB, listOf(
            StorageSettings.Use("The services", "Jellyfin, Radarr, Sonarr", listOf("Jellyfin" to GB / 2, "Radarr" to GB / 5)),
            StorageSettings.Use("Pictures and lists", "", listOf("Posters" to GB / 3)),
        ), GB / 4, GB / 6, emptyList())
    }
}
