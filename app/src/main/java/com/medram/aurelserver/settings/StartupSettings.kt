package com.medram.aurelserver.settings

import android.os.Build
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.medram.aurelserver.AurelQuickSettingsTileService
import com.medram.aurelserver.I18n
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.NetworkPolicyEnforcer
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.setup.PermissionLines
import com.termux.R

/** Settings > Startup & permissions: what starts by itself, what Android allows the app, and what waits for Wi-Fi. */
class StartupSettings(private val kit: SettingsKit, private val host: Host) {
    interface Host {
        /** Starts the full server now if "start when the app opens" is on. */
        fun autoStartIfEnabled()
        fun requestBatteryExemption()
    }

    private val act = kit.act
    private val permissions = LinesPage(act) { Permissions() }

    fun build(): View = kit.pages(SettingsPages.STARTUP,
        "Startup" to { LinesPage(act) { Startup() }.build() },
        "Permissions" to { permissions.build() },
        "Mobile data" to { LinesPage(act) { MobileData() }.build() },
    )

    /** Android's answer to a permission question arrived. */
    fun refresh() = permissions.refresh()

    @Composable
    private fun Startup() {
        val prefs = act.getSharedPreferences("fishbowl", android.content.Context.MODE_PRIVATE)
        val mgr = MediaServiceManager.getInstance(act)
        var onLaunch by remember { mutableStateOf(startsWithApp(act)) }
        var companions by remember { mutableStateOf(mgr.isCompanionAutoStartEnabled) }
        Group("When the app opens") {
            SwitchLine("Start the server by itself", "Off: it starts only when you tap Start server.", onLaunch) { on ->
                onLaunch = on
                prefs.edit().putBoolean("auto_start_app", on).putBoolean("auto_start", on).apply()
                if (on) host.autoStartIfEnabled()
            }
            SwitchLine("Start the other services with it", "Movies, series, downloads and search sites start together with the library.", companions) { on ->
                companions = on
                mgr.isCompanionAutoStartEnabled = on
            }
        }
        Group("Shortcut") {
            OpenLine("Add a button to the quick settings", "Turns the server on and off from the top of the screen.", R.drawable.ic_power) { addTile() }
        }
    }

    @Composable
    private fun Permissions() {
        val s = AppPermissionManager.getStatus(act)
        Group(note = "Android keeps these choices. The server works best when all of them are allowed.") {
            PermissionLines(act, s, AppPermissionManager.needsAutostart(), host::requestBatteryExemption)
        }
    }

    @Composable
    private fun MobileData() {
        val installed = MediaServiceManager.getInstance(act).allServices.filter { it.id.equals("jellyfin", true) || it.isInstalled }
        Group("Only on Wi-Fi", "A service that is on here stops while the phone uses mobile data, and starts again when Wi-Fi is back.") {
            for (svc in installed) {
                var wifiOnly by remember { mutableStateOf(AutomationPrefs.isWifiOnly(act, svc.id)) }
                // The download slot's rule covers both clients, so it names both instead of only the current one.
                SwitchLine(ServiceLooks.title(svc.id), if (svc.id == "transmission") "qBittorrent, Transmission" else svc.displayName, wifiOnly) { on ->
                    wifiOnly = on
                    AutomationPrefs.setWifiOnly(act, svc.id, on)
                    NetworkPolicyEnforcer.reevaluate()
                }
            }
        }
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AurelQuickSettingsTileService.requestAddTile(act,
                { kit.toast(I18n.tr("The button was added."), false) },
                { kit.toast(I18n.tr("The button was not added, or it is there already."), false) })
        } else {
            kit.toast(I18n.tr("Swipe down twice from the top of the screen, tap the pencil, then drag Aurel Server up."))
        }
    }

    companion object {
        private fun startsWithApp(c: android.content.Context): Boolean {
            val prefs = c.getSharedPreferences("fishbowl", android.content.Context.MODE_PRIVATE)
            return prefs.getBoolean("auto_start_app", prefs.getBoolean("auto_start", false))
        }

        fun missing(c: android.content.Context): Int = AppPermissionManager.getStatus(c).let {
            listOf(it.storageGranted, it.batteryExempted, it.notificationGranted).count { ok -> !ok }
        }

        fun summary(c: android.content.Context): String = when (val n = missing(c)) {
            0 -> F.tr(if (startsWithApp(c)) "Starts by itself" else "Starts when you tap Start server")
            1 -> F.tr("1 permission is missing")
            else -> F.tf("{0} permissions are missing", n)
        }
    }
}
