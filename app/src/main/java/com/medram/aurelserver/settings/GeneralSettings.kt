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
import com.medram.aurelserver.services.DownloadSwitchGuard
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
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
                SwitchLine(
                    tr("Use qBittorrent instead of Transmission"),
                    tr("Pause active and queued downloads before switching clients. Install and start the selected client in Services, then sync. Each client keeps its own queue. Sharing files makes them available to others. Only share content you have permission to distribute."),
                    useQbit,
                ) { checked ->
                    if (checked && Build.VERSION.SDK_INT < 26) {
                        android.widget.Toast.makeText(act, "qBittorrent requires Android 8+", android.widget.Toast.LENGTH_LONG).show()
                    } else if (!checking) {
                        checking = true
                        mgr.chooseDownloader(checked) { result ->
                            checking = false
                            if (result == DownloadSwitchGuard.Result.READY) useQbit = checked
                            else {
                                val message = if (result == DownloadSwitchGuard.Result.ACTIVE)
                                    "Pause active and queued downloads before switching clients."
                                else "Could not verify the download client. Try again when it is ready."
                                android.widget.Toast.makeText(act, I18n.tr(message), android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                JxDivider(Modifier.padding(vertical = 10.dp))
                SwitchLine(
                    tr("Start on App Launch"),
                    tr("Automatically start the full server (Jellyfin + Radarr, Sonarr, Prowlarr, Transmission and other installed services) when opening Aurel Server"),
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
                    tr("Enable Radarr, Sonarr, Prowlarr & companion services. Disable for Jellyfin-only mode to save storage."),
                    stack,
                ) { checked ->
                    stack = checked
                    host.setMediaStackEnabled(checked)
                    kit.toast(I18n.tr(if (checked) "Media Stack enabled." else "Media Stack disabled (Jellyfin-only mode)."), false)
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
