package com.medram.aurelserver.settings

import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.AurelQuickSettingsTileService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.tr

/** Settings > General & Startup: start on launch, companion auto-start, media stack, Quick Settings tile. */
class GeneralSettings(private val kit: SettingsKit, private val host: Host) {
    /** What the section needs from the activity. */
    interface Host {
        /** Starts the full server now if "start on app launch" is on. */
        fun autoStartIfEnabled()
        fun isMediaStackEnabled(): Boolean
        fun setMediaStackEnabled(enabled: Boolean)
    }

    private val act = kit.act

    fun build(): View = ComposeView(act).apply { setContent { JxTheme { Section() } } }

    @Composable
    private fun Section() {
        val prefs = act.getSharedPreferences("fishbowl", android.content.Context.MODE_PRIVATE)
        val mgr = MediaServiceManager.getInstance(act)
        var checking by remember { mutableStateOf(false) }
        var useQbit by remember { mutableStateOf(prefs.getBoolean("qbit", false)) }
        var onLaunch by remember { mutableStateOf(prefs.getBoolean("auto_start_app", prefs.getBoolean("auto_start", false))) }
        var companion by remember { mutableStateOf(mgr.isCompanionAutoStartEnabled) }
        var stack by remember { mutableStateOf(host.isMediaStackEnabled()) }

        Column(Modifier.fillMaxWidth()) {
            Text(
                tr("GENERAL & STARTUP"), color = Jx.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 0.08.sp, modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
            )
            JxCard(Modifier.fillMaxWidth()) {
                Text(tr("Download client"), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Caption(tr("Choose which client downloads. Only the chosen one runs and is enabled in Radarr and Sonarr; you can install both."),
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
                SegmentedTabs(listOf("Transmission", "qBittorrent"), if (useQbit) 1 else 0, { i ->
                    val qbit = i == 1
                    if (!checking && qbit != useQbit) {
                        checking = true
                        com.medram.aurelserver.ui.services.DownloadClientSwitch.switchTo(act, qbit) { ok ->
                            checking = false
                            if (ok) useQbit = qbit
                        }
                    }
                })
                val tmInstalled = com.medram.aurelserver.services.QBit.transmissionInstalled()
                val qbInstalled = com.medram.aurelserver.services.QBit.installed()
                Caption(
                    "Transmission: " + tr(if (tmInstalled) "Installed" else "Not installed") + "  ·  qBittorrent: " +
                        tr(if (qbInstalled) "Installed" else "Not installed"),
                    modifier = Modifier.padding(top = 8.dp),
                )
                Caption(tr("You can switch only when the current client has no downloads: wait for running ones to finish and for Radarr / Sonarr to import finished ones, or remove them in Downloads. Each client keeps its own queue. Only share content you have permission to distribute."),
                    modifier = Modifier.padding(top = 2.dp))
                JxDivider(Modifier.padding(vertical = 10.dp))
                SwitchLine(
                    tr("Start on App Launch"),
                    tr("Automatically start the full server (Jellyfin + Radarr, Sonarr, Prowlarr, the download client and other installed services) when opening Aurel Server"),
                    onLaunch,
                ) { checked ->
                    onLaunch = checked
                    prefs.edit().putBoolean("auto_start_app", checked).putBoolean("auto_start", checked).apply()
                    if (checked) host.autoStartIfEnabled()
                }
                JxDivider(Modifier.padding(vertical = 10.dp))
                SwitchLine(
                    tr("Auto-Start Companion Services"),
                    tr("Automatically launch companion services (Radarr, Sonarr, etc.) when Aurel Server starts. Disabled by default to prevent port conflicts."),
                    companion,
                ) { checked ->
                    companion = checked
                    mgr.isCompanionAutoStartEnabled = checked
                    kit.toast(I18n.tr(if (checked) "Companion auto-start enabled." else "Companion auto-start disabled (on-demand only)."), false)
                }
                JxDivider(Modifier.padding(vertical = 10.dp))
                SwitchLine(
                    tr("Media Stack Subsystem"),
                    tr("Enable Radarr, Sonarr, Prowlarr & companion services. Turning it off removes their programs to save storage; turning it on installs them again."),
                    stack,
                ) { checked ->
                    if (checked) {
                        stack = true
                        host.setMediaStackEnabled(true)
                        kit.toast(I18n.tr("Media Stack enabled. Removed services are installing again."), false)
                    } else {
                        // Removing every service is not a one-tap action: the switch moves only after a confirmation.
                        confirmStackOff(mgr) { stack = false }
                    }
                }
                JxDivider(Modifier.padding(vertical = 10.dp))
                Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Quick Settings Tile"), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Caption(tr("Toggle Jellyfin server and check live status from notification shade"),
                            modifier = Modifier.padding(top = 2.dp, end = 8.dp))
                    }
                    PillButton(SettingsKit.buttonLabel("ADD TILE") ?: "Add tile", { addTile() }, style = PillStyle.TONAL, compact = true)
                }
            }
        }
    }

    /** Lists what turning the Media Stack off removes and asks for an explicit confirmation. */
    private fun confirmStackOff(mgr: MediaServiceManager, onConfirmed: () -> Unit) {
        val names = ArrayList<String>()
        for (id in listOf("radarr", "sonarr", "prowlarr")) mgr.getService(id)?.takeIf { it.isInstalled }?.let { names.add(it.displayName) }
        if (com.medram.aurelserver.services.QBit.transmissionInstalled()) names.add("Transmission")
        if (com.medram.aurelserver.services.QBit.installed()) names.add("qBittorrent")
        val list = if (names.isEmpty()) I18n.tr("No companion services are installed.") else names.joinToString("\n") { "• $it" }
        val msg = I18n.tr("This stops and removes these services (their programs, hundreds of MB):") + "\n\n" + list + "\n\n" +
            I18n.tr("Settings, libraries and downloaded files stay. Turning the Media Stack on again downloads and installs them again.")
        com.medram.aurelserver.ui.ThemedAlert(act)
            .setTitle(I18n.tr("Turn the Media Stack off?"))
            .setMessage(msg)
            .setNegativeButton(I18n.tr("Cancel"), null)
            .setPositiveButton(I18n.tr("Remove services")) { _, _ ->
                host.setMediaStackEnabled(false)
                kit.toast(I18n.tr("Media Stack disabled (Jellyfin-only mode)."), false)
                onConfirmed()
            }
            .show()
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AurelQuickSettingsTileService.requestAddTile(act,
                { kit.toast(I18n.tr("Aurel Server Quick Settings tile added!"), false) },
                { kit.toast(I18n.tr("Quick Settings tile request cancelled or already present."), false) })
        } else {
            kit.toast(I18n.tr("To add the Aurel Server tile: swipe down twice from the top of your screen, tap Edit (pencil icon), and drag the Aurel Server tile into active tiles."))
        }
    }
}
