package com.medram.aurelserver.settings

import android.os.StatFs
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.TranscodingDiagnostics
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.diagnostics.BugReportHelper
import com.medram.aurelserver.diagnostics.DiagnosticsOptimizer
import com.medram.aurelserver.security.AurelSecurityManager
import com.medram.aurelserver.services.NetworkRecovery
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.setup.SetupChecks
import com.termux.R
import com.termux.shared.termux.TermuxConstants
import java.io.File

/**
 * Settings > Check & help: what is wrong and the button that puts it right, a real playback test, and installing the
 * server's files again.
 */
class HelpSettings(private val kit: SettingsKit, private val host: Host) {
    interface Host {
        fun controller(): JellyfinController
        fun showSetupOverlay()
        fun openSettings(section: String)
        fun openLogs()
    }

    /** One checked thing. [button]: what helps when it is not fine. */
    internal class Check(val title: String, val text: String, val ok: Boolean, val button: String? = null, val run: () -> Unit = {})

    private val act = kit.act
    private var checks by mutableStateOf<List<Check>?>(null)
    private var checking = false
    private val playback = mutableStateListOf<Check>()
    private var testing by mutableStateOf(false)
    private val repair = LinesPage(act) { Repair() }

    fun build(): View {
        check()
        return kit.pages(SettingsPages.HELP,
            "Check" to { LinesPage(act) { Checks() }.build() },
            "Playback" to { LinesPage(act) { Playback() }.build() },
            "Repair" to { repair.build() },
        )
    }

    /** The server's state changed. */
    fun refresh() = repair.refresh()

    // ---- check ----------------------------------------------------------------------------------

    fun check() {
        if (checking) return
        checking = true
        checks = null
        kit.runBg {
            val found = runCatching { scan() }.getOrDefault(emptyList())
            kit.ui {
                checking = false
                checks = found
            }
        }
    }

    /** Screenshot tests: results without a scan. */
    internal fun preview(list: List<Check>, played: List<Check> = emptyList()) {
        checking = true
        checks = list
        playback.addAll(played)
    }

    private fun scan(): List<Check> {
        val out = ArrayList<Check>()
        val cpu = SetupChecks.cpuSupported()
        out += Check("Phone", if (cpu) "It can run the server." else SetupChecks.explain(SetupChecks.CPU_ERROR), cpu)

        val missing = StartupSettings.missing(act)
        out += Check("Permissions", when (missing) {
            0 -> "Everything the server needs is allowed."
            1 -> "1 permission is missing"
            else -> F.tf("{0} permissions are missing", missing)
        }, missing == 0, "Allow") { host.openSettings(SettingsPages.STARTUP) }

        val wifi = NetworkUtils.getRawLanIp() != null
        out += Check("Wi-Fi", if (wifi) "Other devices can reach the server." else "The phone is not on Wi-Fi: other devices cannot reach the server.", wifi)
        val internet = NetworkRecovery.hasInternet(act)
        out += Check("Internet", if (internet) "It works." else "There is none: nothing new can be searched for or downloaded.", internet)

        val free = StatFs(act.filesDir.absolutePath).availableBytes
        val enough = free >= SetupChecks.GOOD_FREE_BYTES
        out += Check("Space", F.tf("{0} free", F.size(free)), enough, "Free up space") { host.openSettings(SettingsPages.STORAGE) }

        val ram = DiagnosticsOptimizer.getRamHealth(act)
        out += Check("Memory", if (ram.isLowMemory) "The phone is short of memory. Close other apps." else F.tf("{0} free", F.size(ram.availBytes)), !ram.isLowMemory)

        val db = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/jellyfin.db")
        if (db.exists()) {
            val healthy = BackupRestoreManager.isDatabaseHealthy(db)
            out += Check("Library database", if (healthy) "It is in order." else "It is damaged.", healthy, "Repair") { repairDatabase() }
        }

        // an old process of ours that holds a port is closed by the audit itself; what is left belongs to another app
        val blocked = AurelSecurityManager.auditPorts(act).filter { it.isZombieConflict }
        if (blocked.isEmpty()) out += Check("Services", "Nothing keeps them from starting.", true)
        for (b in blocked) out += Check(ServiceLooks.title(b.serviceId),
            F.tf("Another app uses its port {0}. Close that app or restart the phone.", b.port), false)
        return out
    }

    private fun repairDatabase() {
        kit.toast(I18n.tr("Repairing the library database…"), false)
        host.controller().repairDatabase(act) { ok ->
            kit.ui {
                kit.toast(I18n.tr(if (ok) "The library database is repaired. The server starts again." else "The database could not be repaired. Restore a backup."))
                check()
            }
        }
    }

    @Composable
    private fun Checks() {
        val list = checks
        Group {
            if (list == null) Inside { Text(tr("Checking…"), color = Jx.muted, fontSize = 14.sp) }
            else for (c in list.sortedBy { it.ok }) ResultLine(c.title, c.text, c.ok, if (c.ok) null else c.button, c.run)
            Inside { PillButton(tr("Check again"), { check() }, Modifier.fillMaxWidth(), icon = R.drawable.ic_refresh, busy = list == null) }
        }
        Group("Still not working?") {
            OpenLine("Tell the developer", "Write what happened. The app adds your phone model and version.", R.drawable.ic_feedback) {
                FeedbackSettings.show(act, "")
            }
            OpenLine("Report it on GitHub", "For those who have an account there.", R.drawable.ic_open_in_browser) {
                BugReportHelper.openBugReportFlow(act, null, null)
            }
            OpenLine("Logs", "What the server and the services write down.", R.drawable.ic_activity) { host.openLogs() }
        }
    }

    // ---- playback -------------------------------------------------------------------------------

    private fun test() {
        if (testing) return
        testing = true
        playback.clear()
        kit.runBg {
            fun add(c: Check) = kit.ui { playback.add(c) }
            add(speed("Video", TranscodingDiagnostics.runTestTranscode(act, false)))
            add(speed("Sound", TranscodingDiagnostics.runAudioBenchmark(act)))
            val chip = TranscodingDiagnostics.runTestTranscode(act, true)
            add(Check("The phone's video chip", if (chip.success) "It helps with converting." else "It is not used: the processor converts instead.", true))
            val subs = TranscodingDiagnostics.runSubtitleCheck(act)
            add(Check("Subtitles", if (subs.success) "They can be drawn into the picture." else "No font was found: some letters may be missing.", subs.success))
            kit.ui { testing = false }
        }
    }

    /** "2.4x" is 2.4 times the speed of playing: below 1 the picture stops and waits. */
    private fun speed(title: String, r: TranscodingDiagnostics.TranscodeTestResult): Check {
        val x = r.speed?.removeSuffix("x")?.trim()?.toDoubleOrNull()
        return when {
            !r.success -> Check(title, "Converting failed. Install the server files again, on the Repair page.", false)
            x != null && x < 1 -> Check(title, F.tf("Too slow for smooth playback ({0}). Pick a lower quality in the player.", r.speed), false)
            else -> Check(title, F.tf("Fast enough ({0} the speed of playing).", r.speed), true)
        }
    }

    @Composable
    private fun Playback() {
        Group("Playback test", "Most films play as they are. They are converted only when the device you watch on cannot play the format.") {
            if (playback.isEmpty() && !testing) Inside {
                Text(tr("Converts a short film on this phone and tells you whether it is fast enough."), color = Jx.text2, fontSize = 14.sp)
            }
            for (c in playback) ResultLine(c.title, c.text, c.ok)
            Inside {
                PillButton(tr(if (testing) "Testing…" else "Test now"), { test() }, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY,
                    icon = R.drawable.ic_play, enabled = !testing, busy = testing)
            }
        }
        Group {
            OpenLine("Full technical report", "Every format this phone and the server can handle.", R.drawable.ic_info) { showReport() }
        }
    }

    private fun showReport() = kit.runBg {
        val report = TranscodingDiagnostics.generateDetailedAuditReport()
        kit.ui {
            val text = UiKit.mono(act, report).apply {
                textDirection = View.TEXT_DIRECTION_LTR
                setTextIsSelectable(true)
            }
            val scroll = android.widget.ScrollView(act).apply { addView(text) }
            Widgets.dialog(act, "Full technical report", null, scroll, "COPY", 0, { kit.copyToClipboard("Report", report) }, "CLOSE", null)
        }
    }

    // ---- repair ---------------------------------------------------------------------------------

    @Composable
    private fun Repair() {
        val c = host.controller()
        val state = c.state ?: JellyfinController.State.UNINITIALIZED
        val installed = JellyfinBootstrapper.isInitialized(act)
        val working = state == JellyfinController.State.INITIALIZING
        val busy = working || state == JellyfinController.State.STARTING || state == JellyfinController.State.STOPPING
        Group("Server files", "Installing them again keeps your library, accounts and settings.") {
            when {
                working -> Inside {
                    Text(tr("Preparing the server. Keep the app open."), color = Jx.text, fontSize = 15.sp)
                    val message = c.bootstrapProgressMessage
                    if (!message.isNullOrEmpty()) Text(tr(message), color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    ProgressLine(c.bootstrapProgressPercent / 100f, Modifier.padding(top = 12.dp), height = 8.dp)
                }
                installed -> ResultLine("In order", "All files of the server are here.", true)
                else -> ResultLine("Not complete", JellyfinBootstrapper.getLastError()?.takeIf { it.isNotEmpty() }?.let { SetupChecks.explain(it) } ?: "Some files of the server are missing.", false)
            }
            Inside {
                if (!installed && !working) PillButton(tr("Try again"), {
                    kit.toast(I18n.tr("Preparing the server"), false)
                    c.reinstallRuntime(act)
                    refresh()
                }, Modifier.fillMaxWidth().padding(bottom = 8.dp), style = PillStyle.PRIMARY, enabled = !busy)
                PillButton(tr("Install the server files again"), { confirmReinstall() }, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE,
                    icon = R.drawable.ic_refresh, enabled = !busy)
            }
        }
        Group {
            OpenLine("Setup and its log", "What the first setup did, step by step.", R.drawable.ic_history) { host.showSetupOverlay() }
        }
    }

    fun confirmReinstall() {
        val text = I18n.tr("The programs of the library and the video converter are unpacked again. Your library, accounts and settings are not touched.")
        Widgets.dialog(act, "Install the server files again?", null, UiKit.body(act, text), "Install again", 0, {
            kit.toast(I18n.tr("Preparing the server"), false)
            host.controller().reinstallRuntime(act)
            refresh()
        }, "Cancel", null)
    }
}
