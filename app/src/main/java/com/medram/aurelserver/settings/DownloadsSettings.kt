package com.medram.aurelserver.settings

import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.install.ServiceInstaller
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.services.TrackerList
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.services.DownloadClientSwitch
import com.termux.R

/**
 * Settings > Downloads & search sites: which program downloads, broken downloads, the public trackers, and the sites
 * that are searched ([IndexersSettings]). Quality has one place, in the Media tab; this page only leads there.
 */
class DownloadsSettings(private val kit: SettingsKit, private val openQuality: () -> Unit, private val onSitesAdded: () -> Unit) {
    private val act = kit.act

    fun build(): View = kit.pages(SettingsPages.DOWNLOADS,
        "Downloads" to { LinesPage(act) { Downloads() }.build() },
        "Search sites" to { IndexersSettings(kit, onSitesAdded).build() },
    )

    @Composable
    private fun Downloads() {
        var busy by remember { mutableStateOf(false) }
        val qbit = QBit.enabled(act)
        fun pick(wanted: Boolean) {
            if (busy || wanted == qbit) return
            fun switchOver() {
                busy = true
                DownloadClientSwitch.switchTo(act, wanted) { busy = false }
            }
            fun installed() = if (wanted) QBit.installed() else QBit.transmissionInstalled()
            if (installed()) switchOver()
            else ServiceInstaller.installClientWithDialog(act, wanted) { if (installed()) switchOver() }
        }
        fun state(text: String, installed: Boolean) = F.joinDot(F.tr(text), F.tr(if (installed) "Installed" else "Not installed"))

        Group("Which program downloads", "You can change it when nothing is downloading or waiting to be added to the library. Share only what you are allowed to share.") {
            PickLine("Transmission", state("Light and simple", QBit.transmissionInstalled()), !qbit) { pick(false) }
            PickLine("qBittorrent", state("More options, with its own web page", QBit.installed()), qbit) { pick(true) }
        }
        Group("Quality") {
            OpenLine("Download quality", "Resolution, size and filters for new titles", R.drawable.ic_tune, onClick = openQuality)
        }
        Group("Broken downloads") {
            var recheck by remember { mutableStateOf(AutomationPrefs.isAutoRecheckEnabled(act)) }
            SwitchLine("Repair them by itself", "Checks what is already there and goes on, up to 5 times.", recheck) {
                recheck = it
                AutomationPrefs.setAutoRecheckEnabled(act, it)
            }
        }
        Trackers()
    }

    @Composable
    private fun Trackers() {
        var count by remember { mutableIntStateOf(TrackerList.current(act).size) }
        var busy by remember { mutableStateOf(false) }
        Group("Trackers") {
            Inside {
                Text(F.tf("{0} public trackers help to find more people who share the same file. The list is renewed every day.", count),
                    color = Jx.text2, fontSize = 14.sp)
                PillButton(tr("Renew the list now"), {
                    busy = true
                    kit.runBg {
                        val ok = TrackerList.refresh(act, true)
                        val added = runCatching {
                            if (MediaServiceManager.getInstance(act).isServiceRunning("transmission")) TrackerList.applyToTransmission(act) else 0
                        }.getOrDefault(0)
                        kit.ui {
                            busy = false
                            count = TrackerList.current(act).size
                            kit.toast(when {
                                !ok -> I18n.tr("Could not reach the list. The one on this phone stays in use.")
                                added > 0 -> F.tf("Renewed and added to {0} downloads.", added)
                                else -> I18n.tr("The list is renewed.")
                            }, false)
                        }
                    }
                }, Modifier.fillMaxWidth().padding(top = 12.dp), busy = busy)
            }
        }
    }

    companion object {
        fun summary(c: android.content.Context): String = F.joinDot(QBit.name(c), F.tr("quality and search sites"))
    }
}
