package com.medram.aurelserver.update

import android.app.Activity
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UpdateManager
import com.medram.aurelserver.UpdateManager.State
import com.medram.aurelserver.UpdateNotifier
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.settings.Inside
import com.medram.aurelserver.settings.LinesPage
import com.medram.aurelserver.settings.OpenLine
import com.medram.aurelserver.settings.SwitchLine
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/** Settings > Updates: the installed version, what the update is doing right now, and how new versions are looked for. */
internal class UpdatesPage(private val act: Activity, private val ui: UpdateUi) {
    private val mgr get() = UpdateManager.getInstance(act)
    private var tick by mutableIntStateOf(0)

    fun build(): View = LinesPage(act) { Page() }.build()

    /** The update manager's state or its progress changed. */
    fun refresh() {
        tick++
    }

    /** What the user reads about [State], and the one thing to do about it. */
    private class Now(val text: String, val color: Color, val button: String? = null, val main: Boolean = true, val run: () -> Unit = {})

    @Composable
    private fun now(): Now {
        val version = mgr.latestVersionName
        val check = { mgr.checkForUpdates(act, true) }
        val download = { mgr.startDownload(act) }
        val ready = Now(F.tf("Version {0} is here and ready to install.", version), Jx.ok, "Install") { mgr.installUpdate(act) }
        return when (mgr.currentState) {
            State.CHECKING -> Now("Looking for a new version…", Jx.text2)
            State.UP_TO_DATE -> Now("You have the newest version.", Jx.ok, "Look again", false, check)
            State.UPDATE_AVAILABLE -> Now(F.tf("Version {0} is ready to download.", version), Jx.accent, "Download", run = download)
            State.DOWNLOADING -> Now(F.tf("Downloading version {0}", version), Jx.text2, "Cancel", false) { mgr.cancelDownload() }
            State.DOWNLOAD_COMPLETE, State.VERIFICATION_SUCCESSFUL -> ready
            State.VERIFYING -> Now("Checking the download…", Jx.text2)
            State.VERIFICATION_FAILED -> Now("The download is damaged. Download it again.", Jx.bad, "Download", run = download)
            State.PERMISSION_REQUIRED -> Now("Android must first allow Aurel Server to install its own updates.", Jx.warn, "Open settings") {
                mgr.openInstallPermissionSettings(act)
            }
            State.DOWNLOAD_FAILED -> Now("The download stopped. Check the internet, then go on.", Jx.bad, "Go on", run = download)
            State.NETWORK_UNAVAILABLE -> Now("GitHub does not answer. Check the internet and try again.", Jx.bad, "Try again", run = check)
            State.RELEASE_UNAVAILABLE -> Now("There is no new version right now.", Jx.text2, "Look again", false, check)
            else -> Now("New versions are looked for by themselves.", Jx.text2, "Look now", false, check)
        }
    }

    @Composable
    private fun Page() {
        tick   // read here, so every change of the manager's state draws the page again
        var stopped by remember { mutableStateOf(mgr.isUpdatesStopped) }
        val state = mgr.currentState
        Group {
            Inside {
                Text(F.tf("Version {0}", mgr.getCurrentVersionName(act)), color = Jx.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                if (stopped) {
                    Text(tr("Looking for new versions is off."), color = Jx.warn, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                } else {
                    val now = now()
                    Text(tr(now.text), color = now.color, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    if (state == State.DOWNLOADING && mgr.totalApkSize > 0) {
                        ProgressLine(mgr.downloadedBytes.toFloat() / mgr.totalApkSize, Modifier.padding(top = 12.dp), height = 8.dp)
                        Text(F.tf("{0} of {1}", F.size(mgr.downloadedBytes), F.size(mgr.totalApkSize)), color = Jx.muted, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                    val partial = if (state == State.UPDATE_AVAILABLE || state == State.DOWNLOAD_FAILED) mgr.getPartialBytes(act) else 0L
                    if (partial > 0) Text(F.tf("{0} are here already. The download goes on from there.", F.size(partial)), color = Jx.muted,
                        fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    now.button?.let {
                        PillButton(tr(it), now.run, Modifier.fillMaxWidth().padding(top = 12.dp), style = if (now.main) PillStyle.PRIMARY else PillStyle.TONAL)
                    }
                }
            }
        }
        if (!stopped && state == State.UPDATE_AVAILABLE && mgr.latestReleaseNotes.isNotBlank()) {
            Group("What is new") {
                // release notes are written in English only
                Inside { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(mgr.latestReleaseNotes, color = Jx.text2, fontSize = 14.sp)
                } }
            }
        }
        Group("New versions", "A new version is downloaded in the background and waits for you to install it.") {
            SwitchLine("Look for new versions", "Off: no new versions and no notice about them.", !stopped) { on ->
                stopped = !on
                mgr.isUpdatesStopped = !on
                UpdateNotifier.schedule(act)
                if (on) {
                    ui.askNotificationPermission()
                    mgr.checkForUpdates(act, true)
                }
                ui.refreshBanner()
            }
            if (!stopped) {
                var hours by remember { mutableIntStateOf(UpdateNotifier.intervalHours(act)) }
                OpenLine("How often", F.tf("Every {0} hours", hours)) { askInterval { hours = it } }
                var wifi by remember { mutableStateOf(mgr.isAutoDownloadWifiOnly) }
                SwitchLine("Download on Wi-Fi only", "Mobile data is not used for new versions.", wifi) {
                    wifi = it
                    mgr.isAutoDownloadWifiOnly = it
                }
                var beta by remember { mutableStateOf(mgr.isBetaEnabled) }
                SwitchLine("Test versions too", "They come earlier and may still have mistakes.", beta) {
                    beta = it
                    ui.setBeta(it)
                }
            }
        }
        Group {
            OpenLine("What is new in this version", icon = R.drawable.ic_info) { ui.showWhatsNew() }
            if (!stopped && state == State.UP_TO_DATE && mgr.apkUrl.isNotEmpty()) {
                OpenLine("Download this version again", "Helps when the app behaves oddly after an update.", R.drawable.ic_refresh) { mgr.startDownload(act) }
            }
        }
    }

    private fun askInterval(onPicked: (Int) -> Unit) {
        val at = HOURS.indexOf(UpdateNotifier.intervalHours(act))
        ThemedAlert(act).setTitle(I18n.tr("How often"))
            .setSingleChoiceItems(HOURS.map { F.tf("Every {0} hours", it) }.toTypedArray(), at) { d, i ->
                UpdateNotifier.setIntervalHours(act, HOURS[i])
                onPicked(HOURS[i])
                d.dismiss()
            }
            .setNegativeButton(I18n.tr("Cancel"), null).show()
    }

    companion object {
        private val HOURS = listOf(6, 12, 24)

        fun summary(act: Activity): String {
            val mgr = UpdateManager.getInstance(act)
            val cur = mgr.getCurrentVersionCode(act)
            return when {
                mgr.isUpdatesStopped -> F.joinDot(F.tf("Version {0}", mgr.getCurrentVersionName(act)), F.tr("no new versions"))
                mgr.latestVersionCode > cur -> F.tf("Version {0} is new", mgr.latestVersionName)
                else -> F.tf("Version {0}", mgr.getCurrentVersionName(act))
            }
        }
    }
}
