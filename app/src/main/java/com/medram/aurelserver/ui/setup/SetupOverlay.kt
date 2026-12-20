package com.medram.aurelserver.ui.setup

import android.app.Activity
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.SegmentedTabs
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import java.io.File

/**
 * The first-run setup, one step at a time: permissions, the Jellyfin runtime, the download services, a backup to
 * restore (this app's or the old Jellyarr's), the unified account, the full sync, then a summary. A step is only offered once the one before it is finished (or skipped on
 * purpose, where that is allowed), and the summary says where to find what was skipped. Nothing else (account or
 * service pop-ups, update notes, crash dialogs) is shown while it is up. Also opened from Settings to review the setup.
 */
class SetupOverlay(private val act: Activity, private val host: Host) {

    interface Host {
        fun controller(): JellyfinController?
        fun statusBarInsetTop(): Int
        fun statusBarInsetBottom(): Int
        /** The header, banner and bottom bar are hidden while this screen is up. */
        fun setChromeForSetup(active: Boolean)
        fun renderActiveTab()
        fun triggerServerAction(action: String)
        fun showReinstallConfirmation()
        fun restoreBackup(file: File)
        /** Lets the user choose a backup zip anywhere (Downloads, a USB drive, a cloud folder). */
        fun pickBackupFile()
        fun openSettings(section: String)
        /** The setup was just finished: run what was held back while it was up (auto-start, update checks). */
        fun onSetupFinished()
    }

    private val app = act.applicationContext
    private var root: ComposeView? = null
    private var step by mutableStateOf(SetupStep.PERMISSIONS)
    private var tick by mutableIntStateOf(0)
    private var insetTop by mutableIntStateOf(0)
    private var insetBottom by mutableIntStateOf(0)
    private var bootMessage by mutableStateOf("")
    private var bootPercent by mutableIntStateOf(0)
    /** Backups found on the phone (null while looking); set directly by the screenshot tests. */
    internal var backups by mutableStateOf<List<File>?>(null)

    /** Opened from Settings (or to show a runtime repair): it can be closed at any time. */
    var manuallyOpened = false
        private set

    val view: View? get() = root
    val isShowing: Boolean get() = root?.visibility == View.VISIBLE

    /** Screenshot tests: spinners are drawn still (an endless animation never lets the test settle). */
    internal var staticSpinners = false

    /** Reads the permissions (replaced in screenshot tests, where Robolectric cannot answer for storage). */
    internal var permissions: () -> AppPermissionManager.PermissionStatus = { AppPermissionManager.getStatus(app) }

    private fun ctl() = host.controller()
    private fun mgr() = MediaServiceManager.getInstance(app)

    fun build(): View {
        val needed = !SetupState.isDone(app)
        step = SetupState.step(app)
        // Back from a restore that brought the account: nothing to ask, the sync signs the services in with it.
        if (needed && step == SetupStep.ACCOUNT && SetupState.wasRestored(app) && UnifiedAccount.isConfigured(app)) {
            step = SetupStep.SYNC
            SetupState.setStep(app, step)
            SetupState.setSkipped(app, SetupStep.ACCOUNT, false)
        }
        if (needed) SetupState.markStarted(app)
        val v = ComposeView(act).apply {
            setBackgroundColor(AppTheme.bg())
            isClickable = true // the tabs underneath must not take touches
            isFocusable = true
            visibility = if (needed) View.VISIBLE else View.GONE
            setContent { JxTheme { Screen() } }
        }
        root = v
        applyInsets()
        return v
    }

    /** Screenshot tests: show one step without starting anything. */
    internal fun preview(s: SetupStep, percent: Int = 0, message: String = "") {
        step = s
        bootPercent = percent
        bootMessage = message
        root?.visibility = View.VISIBLE
        tick++
    }

    /** Called when the system bar insets change. */
    fun applyInsets() {
        insetTop = host.statusBarInsetTop()
        insetBottom = host.statusBarInsetBottom()
    }

    // ------------------------------------------------------------------ visibility

    fun show(allowDismiss: Boolean) {
        val r = root ?: return
        manuallyOpened = allowDismiss || manuallyOpened && isShowing
        if (allowDismiss && SetupState.isDone(app)) step = SetupStep.DONE
        r.visibility = View.VISIBLE
        r.bringToFront()
        host.setChromeForSetup(true)
        if (step == SetupStep.RUNTIME) ensureBootstrapStarted()
        tick++
    }

    /** The runtime has to be (re)installed on a phone that already finished the setup: show just that step. */
    fun showRuntimeRepair() {
        if (isShowing) return
        manuallyOpened = true
        step = SetupStep.RUNTIME
        show(true)
        step = SetupStep.RUNTIME
    }

    /** Hides the screen and gives the chrome back. */
    fun dismiss() {
        manuallyOpened = false
        root?.visibility = View.GONE
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        host.setChromeForSetup(false)
    }

    /** Back press: close a review, go one step back, or leave the app in the background while a job runs. */
    fun closeIfAllowed(): Boolean {
        if (!isShowing) return false
        if (manuallyOpened) {
            dismiss()
            host.renderActiveTab()
            return true
        }
        val prev = previous(step)
        if (prev != null && !busy()) goTo(prev) else act.moveTaskToBack(true)
        return true
    }

    private fun previous(s: SetupStep): SetupStep? = when (s) {
        SetupStep.PERMISSIONS -> null
        SetupStep.RUNTIME -> SetupStep.PERMISSIONS
        SetupStep.SERVICES -> SetupStep.RUNTIME
        SetupStep.BACKUP -> SetupStep.SERVICES
        SetupStep.ACCOUNT -> SetupStep.BACKUP
        SetupStep.SYNC -> SetupStep.ACCOUNT
        SetupStep.DONE -> SetupStep.SYNC
    }

    private fun busy(): Boolean = SetupTasks.installRunning || SetupTasks.syncRunning ||
        SetupTasks.accountPhase == SetupTasks.Phase.STARTING || SetupTasks.accountPhase == SetupTasks.Phase.APPLYING

    /** Server state changed (called often): keep the screen in step with it. */
    fun render() {
        val r = root ?: return
        val needed = !SetupState.isDone(app) || manuallyOpened
        if (!needed) {
            if (isShowing) dismiss()
            return
        }
        if (!isShowing) r.visibility = View.VISIBLE
        // Screens built later (service pages) are added above it: stay on top.
        val parent = r.parent as? android.view.ViewGroup
        if (parent != null && parent.indexOfChild(r) != parent.childCount - 1) r.bringToFront()
        host.setChromeForSetup(true)
        if (step == SetupStep.RUNTIME) ensureBootstrapStarted()
        tick++
    }

    /** Back from a permission screen: repaint the badges. */
    fun refreshPermissions() {
        rescanBackups()
        tick++
    }

    fun updateLogSummary() {
        if (isShowing && step == SetupStep.RUNTIME) tick++
    }

    /** Progress callback from the bootstrapper (already on the UI thread). */
    fun onProgress(message: String, percent: Int) {
        bootMessage = message
        bootPercent = percent
        if (!isShowing && SetupState.isDone(app) && !JellyfinBootstrapper.isInitialized(app)) showRuntimeRepair()
        tick++
    }

    /** Starts the runtime download once the permissions step is behind (or when repairing the runtime). */
    fun ensureBootstrapStarted() {
        val c = ctl() ?: return
        if (JellyfinBootstrapper.isInitialized(app)) return
        if (step == SetupStep.PERMISSIONS && !manuallyOpened) return
        val state = c.state
        val busy = state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING
        val failed = state == JellyfinController.State.FAILED || state == JellyfinController.State.CRASHED ||
            state == JellyfinController.State.CRASH_LOOP || (!JellyfinBootstrapper.getLastError().isNullOrEmpty() && !busy)
        if (failed || busy) return
        host.triggerServerAction(JellyfinServerService.ACTION_START)
        c.start(app)
    }

    private fun goTo(s: SetupStep) {
        step = s
        if (!manuallyOpened) SetupState.setStep(app, s)
        if (s == SetupStep.RUNTIME) ensureBootstrapStarted()
        if (s == SetupStep.ACCOUNT) SetupTasks.resetAccountPhase()
        tick++
    }

    private fun finish() {
        val wasSetup = !SetupState.isDone(app)
        SetupState.markDone(app)
        SetupState.setStep(app, SetupStep.DONE)
        dismiss()
        host.renderActiveTab()
        if (wasSetup) host.onSetupFinished()
    }

    private fun finishAndOpen(section: String) {
        finish()
        host.openSettings(section)
    }

    /** Starts Jellyfin and every installed companion service. */
    private fun startAll() {
        host.triggerServerAction(JellyfinServerService.ACTION_START_JELLYFIN)
        ctl()?.start(app)
        try { mgr().startCompanionServices() } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ screen

    @Composable
    private fun Screen() {
        tick // read: a change re-reads the server, permissions and services
        val scroll = rememberScrollState()
        LaunchedEffect(step) { scroll.scrollTo(0) }
        val density = LocalDensity.current
        val top = with(density) { insetTop.toDp() }
        val bottom = with(density) { insetBottom.toDp() }
        KeepScreenOn(step == SetupStep.RUNTIME && !JellyfinBootstrapper.isInitialized(app) || SetupTasks.installRunning)
        Column(
            Modifier.fillMaxSize().background(Jx.bg).verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, top = top + 16.dp, bottom = bottom + 24.dp),
        ) {
            Header()
            if (step != SetupStep.DONE) Stepper()
            when (step) {
                SetupStep.PERMISSIONS -> PermissionsStep(tick)
                SetupStep.RUNTIME -> RuntimeStep(tick)
                SetupStep.SERVICES -> ServicesStep(tick)
                SetupStep.BACKUP -> BackupStep(tick)
                SetupStep.ACCOUNT -> AccountStep(tick)
                SetupStep.SYNC -> SyncStep(tick)
                SetupStep.DONE -> DoneStep(tick)
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun KeepScreenOn(on: Boolean) {
        DisposableEffect(on) {
            if (on) act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun Header() {
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(jxShape(12)).background(Jx.accentSoft), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.ic_aurel_logo, Jx.onAccentSoft, 28.dp)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Aurel Server", color = Jx.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(tr(if (manuallyOpened) "Setup" else "First-time setup"), color = Jx.muted, fontSize = 13.sp)
            }
            if (manuallyOpened && !busy()) {
                RoundIconButton(R.drawable.ic_close, tr("Close"), {
                    dismiss()
                    host.renderActiveTab()
                })
            }
        }
    }

    private val stepTitles = listOf("Permissions", "Jellyfin", "Services", "Backup", "Account", "Sync")

    @Composable
    @NonSkippableComposable
    private fun Stepper() {
        val index = step.ordinal
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in stepTitles.indices) {
                Box(Modifier.weight(1f).height(4.dp).clip(jxShape(2)).background(if (i <= index) Jx.accent else Jx.line))
            }
        }
        Text(
            tr("Step") + " " + (index + 1) + " / " + stepTitles.size + "  ·  " + tr(stepTitles[index]),
            color = Jx.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 8.dp, bottom = 18.dp),
        )
    }

    @Composable
    @NonSkippableComposable
    private fun StepTitle(title: String, text: String) {
        Text(tr(title), color = Jx.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
        Text(tr(text), color = Jx.text2, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
    }

    @Composable
    @NonSkippableComposable
    private fun Footer(content: @Composable () -> Unit) {
        Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }

    @Composable
    @NonSkippableComposable
    private fun Primary(label: String, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
        PillButton(tr(label), onClick, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, enabled = enabled, busy = busy && !staticSpinners)
    }

    @Composable
    @NonSkippableComposable
    private fun Secondary(label: String, onClick: () -> Unit) {
        PillButton(tr(label), onClick, Modifier.fillMaxWidth(), style = PillStyle.OUTLINE)
    }

    /** ✓ done, ● in progress, ○ waiting. */
    @Composable
    @NonSkippableComposable
    private fun Spinner(modifier: Modifier, stroke: androidx.compose.ui.unit.Dp) {
        if (staticSpinners) CircularProgressIndicator({ 0.7f }, modifier, color = Jx.accent, strokeWidth = stroke)
        else CircularProgressIndicator(modifier, strokeWidth = stroke, color = Jx.accent)
    }

    @Composable
    @NonSkippableComposable
    private fun Phase(label: String, done: Boolean, active: Boolean) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when {
                    done -> Text("✓", color = Jx.ok, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    active -> Spinner(Modifier.size(14.dp), 2.dp)
                    else -> StatusDot(Jx.lineStrong, 7.dp)
                }
            }
            Text(tr(label), color = if (done || active) Jx.text else Jx.muted, fontSize = 13.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(start = 10.dp))
        }
    }

    // ------------------------------------------------------------------ 1. permissions

    private class Perm(val title: String, val why: String, val granted: Boolean, val ask: () -> Unit)

    @Composable
    @NonSkippableComposable
    private fun PermissionsStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val s = permissions()
        val perms = listOf(
            Perm("Notifications", "Shows that the server is running, which keeps Android from closing it.", s.notificationGranted) {
                AppPermissionManager.requestNotification(act)
            },
            Perm("Unrestricted battery", "Lets Jellyfin and the downloads keep going with the screen off.", s.batteryExempted) {
                AppPermissionManager.requestBatteryOptimizationExemption(act)
            },
            Perm("All files access", "Creates the AurelServerMedia folder and reads the movies and series you add.", s.storageGranted) {
                AppPermissionManager.requestStorage(act)
            },
        )
        val opened = SetupState.autostartOpened(app)
        val auto = Perm("Run in the background (autostart)",
            "Xiaomi, Vivo, Oppo, Huawei and Samsung can still close the app. Open their power settings, allow Aurel Server to run in the background, then tap \"I allowed it\".",
            SetupState.autostartConfirmed(app)) {
            AppPermissionManager.openOemBackgroundSettings(act)
            SetupState.setAutostartOpened(app)
            tick++
        }
        StepTitle("Allow what the server needs", "Aurel Server runs Jellyfin and the download services on this phone. Android stops apps that work in the background unless you allow these.")
        JxCard(Modifier.fillMaxWidth()) {
            perms.forEachIndexed { i, p ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 10.dp))
                PermRow(p.title, p.why) {
                    if (p.granted) Badge(tr("Allowed"), Jx.ok)
                    else PillButton(tr("Allow"), p.ask, compact = true, style = PillStyle.TONAL)
                }
            }
            JxDivider(Modifier.padding(vertical = 10.dp))
            PermRow(auto.title, auto.why) {
                if (auto.granted) Badge(tr("Allowed"), Jx.ok)
                else if (opened) PillButton(tr("I allowed it"), { SetupState.setAutostartConfirmed(app); tick++ }, compact = true, style = PillStyle.TONAL)
                else PillButton(tr("Open"), auto.ask, compact = true, style = PillStyle.TONAL)
            }
        }
        val missing = perms.plus(auto).firstOrNull { !it.granted }
        Footer {
            if (missing == null) {
                Primary("Continue") {
                    SetupState.setSkipped(app, SetupStep.PERMISSIONS, false)
                    goTo(SetupStep.RUNTIME)
                }
            } else {
                Primary(tr("Allow") + ": " + tr(missing.title)) {
                    if (missing === auto && opened) { SetupState.setAutostartConfirmed(app); tick++ } else missing.ask()
                }
                Secondary("Continue without them") { confirmSkipPermissions() }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun PermRow(title: String, why: String, action: @Composable () -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(tr(title), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(tr(why), color = Jx.muted, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
            action()
        }
    }

    private fun confirmSkipPermissions() {
        val body = UiKit.body(act, com.medram.aurelserver.I18n.tr(
            "Without them Android can stop the download of Jellyfin, the server and the downloads when the screen turns off. You can allow them later in Settings > Permissions & Health."))
        Widgets.dialog(act, com.medram.aurelserver.I18n.tr("Continue without these permissions?"), null, body,
            com.medram.aurelserver.I18n.tr("Continue"), AppTheme.accent(), {
                SetupState.setSkipped(app, SetupStep.PERMISSIONS, true)
                goTo(SetupStep.RUNTIME)
            }, com.medram.aurelserver.I18n.tr("Back"), null)
    }

    // ------------------------------------------------------------------ 2. runtime

    @Composable
    @NonSkippableComposable
    private fun RuntimeStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val c = ctl()
        val state = c?.state
        val initialized = JellyfinBootstrapper.isInitialized(app)
        val running = state == JellyfinController.State.RUNNING
        val working = state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING
        val bootErr = JellyfinBootstrapper.getLastError()
        val failed = !working && !running && (state == JellyfinController.State.FAILED || state == JellyfinController.State.CRASHED ||
            state == JellyfinController.State.CRASH_LOOP || (!initialized && !bootErr.isNullOrEmpty()))
        val pct = if (initialized) 100 else maxOf(bootPercent, c?.bootstrapProgressPercent ?: 0)
        val message = c?.bootstrapProgressMessage?.takeIf { it.isNotEmpty() } ?: bootMessage

        StepTitle("Installing Jellyfin", "Jellyfin is the media server. About 130 MB is downloaded once and unpacked on the phone. Keep Aurel Server open until this step is finished.")
        JxCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr(when {
                    failed -> "Stopped"
                    running -> "Jellyfin is running"
                    initialized -> "Starting Jellyfin…"
                    working -> "Installing…"
                    else -> "Waiting to start…"
                }), color = if (failed) Jx.bad else Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("$pct%", color = if (failed) Jx.bad else Jx.accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            ProgressLine(pct / 100f, Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), height = 6.dp,
                color = if (failed) Jx.bad else Jx.accent)
            if (!initialized && message.isNotEmpty()) Caption(tr(message), modifier = Modifier.padding(bottom = 8.dp))
            val phases = listOf(
                "Download the runtime" to (0 to 40),
                "Unpack Jellyfin, .NET and FFmpeg" to (40 to 88),
                "Set up permissions and libraries" to (88 to 95),
                "Check the installed files" to (95 to 100),
            )
            for ((label, range) in phases) {
                val done = initialized || pct >= range.second
                Phase(label, done, !done && !failed && working && pct >= range.first)
            }
            Phase("Start the Jellyfin server", running, initialized && !running && !failed)
        }

        if (failed) {
            JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(tr("Setup stopped"), color = Jx.bad, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val reason = (if (initialized) c?.lastError else bootErr) ?: c?.lastError ?: "Installation failed or incomplete."
                Text(tr(reason), color = Jx.text2, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        LogDetails(c?.logs)

        Footer {
            when {
                failed -> {
                    Primary("Try again") {
                        if (initialized) {
                            host.triggerServerAction(JellyfinServerService.ACTION_START_JELLYFIN)
                            c?.start(app)
                        } else {
                            host.triggerServerAction(JellyfinServerService.ACTION_START)
                            c?.reinstallRuntime(act)
                        }
                        tick++
                    }
                    Secondary("Clean reinstall") { host.showReinstallConfirmation() }
                }
                manuallyOpened && running -> Primary("Close") {
                    dismiss()
                    host.renderActiveTab()
                }
                else -> Primary(if (running) "Continue" else "Installing…", enabled = running, busy = !running) {
                    goTo(SetupStep.SERVICES)
                }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun LogDetails(logs: String?) {
        var open by remember { mutableStateOf(false) }
        Text(
            tr(if (open) "Hide details" else "Show details"), color = Jx.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 12.dp).clip(jxShape(8)).clickable(role = Role.Button) { open = !open }
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
        if (open) {
            val lines = logs.orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }.takeLast(12)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
                    if (lines.isEmpty()) Caption(tr("No log lines yet."))
                    for (l in lines) Text(l, color = Jx.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
                }
            }
        }
    }

    // ------------------------------------------------------------------ 3. services

    private fun describe(id: String): String = when (id) {
        "transmission" -> "Downloads the torrents. Light and simple."
        SetupTasks.QBITTORRENT -> "Downloads the torrents, with categories and its own web page. Pick it instead of Transmission, or keep both."
        "radarr" -> "Finds movies, sends them to the download client and files them in Movies."
        "sonarr" -> "Does the same for series and new episodes."
        "prowlarr" -> "Manages the search sites (indexers) that Radarr and Sonarr use."
        else -> ""
    }

    /** One line of the services step; the download slot is shown as its two clients. */
    private class SetupRow(val id: String, val name: String, val installed: Boolean, val blocked: Boolean = false)

    private fun setupRows(): List<SetupRow> = SetupTasks.companions(app).flatMap { s ->
        if (s.id == "transmission") listOf(
            SetupRow("transmission", "Transmission", com.medram.aurelserver.services.QBit.transmissionInstalled(), s.isBlocked),
            SetupRow(SetupTasks.QBITTORRENT, "qBittorrent", com.medram.aurelserver.services.QBit.installed(),
                s.isBlocked || android.os.Build.VERSION.SDK_INT < 26),
        ) else listOf(SetupRow(s.id, s.displayName, s.isInstalled, s.isBlocked))
    }

    @Composable
    @NonSkippableComposable
    private fun ServicesStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        // Re-read after every install result so a finished client shows as installed.
        @Suppress("UNUSED_VARIABLE") val results = SetupTasks.installResults.size
        val rows = setupRows()
        val installedIds = rows.filter { it.installed }.map { it.id }.toSet()
        var selected by remember { mutableStateOf(rows.filter { !it.installed && !it.blocked && it.id != SetupTasks.QBITTORRENT }.map { it.id }.toSet()) }
        var note by remember { mutableStateOf<String?>(null) }
        val running = SetupTasks.installRunning
        StepTitle("Add the download services", "They find, download and organize movies and series for Jellyfin. Recommended, but you can skip them now and add them later in Settings > Companion services.")
        JxCard(Modifier.fillMaxWidth()) {
            rows.forEachIndexed { i, r ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 10.dp))
                ServiceRow(r, r.id in selected, running) { on ->
                    val p = SetupTasks.pick(selected, r.id, on, installedIds)
                    selected = p.selected
                    note = p.reason
                }
            }
        }
        note?.let { Caption(tr(it), Jx.accent, modifier = Modifier.padding(top = 8.dp)) }
        val clients = listOf("transmission", SetupTasks.QBITTORRENT).count { it in selected || it in installedIds }
        if (clients == 2) Caption(tr("Both download clients will be ready. Transmission is used first; switch any time in Settings > General & Startup."),
            modifier = Modifier.padding(top = 8.dp))
        else if (SetupTasks.QBITTORRENT in selected && "transmission" !in installedIds)
            Caption(tr("Transmission is installed too, as a backup: it takes over if qBittorrent cannot start."),
                modifier = Modifier.padding(top = 8.dp))
        if (running) {
            val cur = SetupTasks.installCurrent?.let { id -> rows.firstOrNull { it.id == id }?.name }
            JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Installing") + " " + (cur ?: ""), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    Text("${SetupTasks.installPercent}%", color = Jx.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                ProgressLine(SetupTasks.installPercent / 100f, Modifier.fillMaxWidth().padding(vertical = 8.dp), height = 6.dp)
                Caption(tr(SetupTasks.installMessage))
            }
        }
        val todo = rows.filter { !it.installed && !it.blocked && it.id in selected }
        val anyInstalled = rows.any { it.installed }
        Footer {
            when {
                running -> Secondary("Cancel") { SetupTasks.cancelInstall() }
                todo.isNotEmpty() -> {
                    Primary(tr("Install") + " (" + todo.size + ")") { SetupTasks.install(app, todo.map { it.id }) }
                    Secondary(if (anyInstalled) "Continue without the others" else "Skip for now") {
                        SetupState.setSkipped(app, SetupStep.SERVICES, !anyInstalled)
                        goTo(SetupStep.BACKUP)
                    }
                }
                else -> {
                    Primary("Continue") {
                        SetupState.setSkipped(app, SetupStep.SERVICES, !anyInstalled)
                        goTo(SetupStep.BACKUP)
                    }
                }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun ServiceRow(s: SetupRow, checked: Boolean, locked: Boolean, onCheck: (Boolean) -> Unit) {
        val id = s.id
        val installing = SetupTasks.installCurrent == id
        val error = if (SetupTasks.installResults.containsKey(id)) SetupTasks.installResults[id] else null
        val canPick = !s.installed && !locked && !s.blocked
        Row(
            Modifier.fillMaxWidth().clip(jxShape(12))
                .clickable(enabled = canPick, role = Role.Checkbox) { onCheck(!checked) }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp).clip(jxShape(10)).background(Jx.inner), contentAlignment = Alignment.Center) {
                Image(painterResource(ServiceLooks.iconRes(id)), contentDescription = null, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(s.name, color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(tr(describe(id)), color = Jx.muted, fontSize = 12.5.sp, lineHeight = 17.sp)
                if (!s.installed) {
                    // The size of the download, not of the unpacked service.
                    var bytes by remember(id) { mutableStateOf(com.medram.aurelserver.install.DownloadSizes.cached(id)) }
                    androidx.compose.runtime.LaunchedEffect(id) {
                        if (bytes == null) bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.medram.aurelserver.install.DownloadSizes.fetch(id) }
                    }
                    bytes?.let { Text(tr("Download") + ": " + com.medram.aurelserver.ui.design.ltr(com.medram.aurelserver.util.Fmt.bytes(it)), color = Jx.muted, fontSize = 11.5.sp) }
                }
                if (error != null && !s.installed) {
                    Text(tr("Failed") + ": " + error, color = Jx.bad, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            when {
                s.installed -> Badge(tr("Installed"), Jx.ok)
                s.blocked -> Badge(tr("Incompatible"), Jx.muted)
                installing -> Spinner(Modifier.size(22.dp), 2.5.dp)
                else -> Checkbox(checked, { onCheck(it) }, enabled = canPick,
                    colors = CheckboxDefaults.colors(checkedColor = Jx.accent, checkmarkColor = Jx.onAccent, uncheckedColor = Jx.lineStrong))
            }
        }
    }

    // ------------------------------------------------------------------ 4. backup

    @Composable
    @NonSkippableComposable
    private fun BackupStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val found = backups
        LaunchedEffect(found == null) { if (found == null) lookForBackups() }
        StepTitle("Do you have a backup?", "Restoring one brings back your settings, account, library and services, also from a backup of the old Jellyarr app. Without one, you create a new account next.")
        JxCard(Modifier.fillMaxWidth()) {
            when {
                found == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Spinner(Modifier.size(18.dp), 2.dp)
                    Text(tr("Looking for backups on this phone…"), color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
                }
                found.isEmpty() -> {
                    Text(tr("No backup was found on this phone"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Caption(tr("If you keep it somewhere else (Downloads, a USB drive, Google Drive), choose the file."),
                        modifier = Modifier.padding(top = 4.dp))
                }
                else -> found.take(5).forEachIndexed { i, f ->
                    if (i > 0) JxDivider(Modifier.padding(vertical = 10.dp))
                    BackupRow(f)
                }
            }
        }
        Caption(tr("Restoring stops the services, puts the backup in place and restarts the app. The setup then goes on from here."),
            modifier = Modifier.padding(top = 10.dp))
        Footer {
            if (found != null && found.isEmpty()) Primary("Choose a backup file") { host.pickBackupFile() }
            else Secondary("Choose another file") { host.pickBackupFile() }
            Secondary("I don't have a backup") {
                SetupState.setSkipped(app, SetupStep.BACKUP, false)
                goTo(SetupStep.ACCOUNT)
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun BackupRow(f: File) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(com.medram.aurelserver.ui.design.ltr(DateFormat.format("yyyy-MM-dd HH:mm", f.lastModified()).toString()),
                        color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (BackupRestoreManager.isFromOldApp(f)) Box(Modifier.padding(start = 8.dp)) { Badge("Jellyarr", Jx.accent) }
                }
                Caption(com.medram.aurelserver.ui.design.ltr(f.name + "  ·  " + Formatter.formatShortFileSize(act, f.length())),
                    modifier = Modifier.padding(top = 2.dp))
            }
            PillButton(tr("Restore"), { host.restoreBackup(f) }, compact = true)
        }
    }

    private var scanning = false

    private fun lookForBackups() {
        if (backups != null || scanning) return
        scanning = true
        // Scans storage: off the UI thread.
        Thread({
            val list = runCatching { BackupRestoreManager.listExistingBackups(app) }.getOrNull().orEmpty()
            act.runOnUiThread {
                scanning = false
                backups = list
            }
        }, "setup-backups").start()
    }

    /** Back from the file picker or a permission screen: look again. */
    private fun rescanBackups() {
        if (step == SetupStep.BACKUP) backups = null
    }

    // ------------------------------------------------------------------ 5. account

    @Composable
    @NonSkippableComposable
    private fun AccountStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val phase = SetupTasks.accountPhase
        SetupTasks.accountTick // read: a service reported
        var editing by remember { mutableStateOf(!UnifiedAccount.isConfigured(app)) }

        StepTitle("One account for every service", "Choose a username and password. Jellyfin, Sonarr, Radarr, Prowlarr, Transmission and qBittorrent all use them, so you sign in everywhere with the same login.")

        if (SetupState.wasRestored(app) && phase == SetupTasks.Phase.IDLE && editing) {
            JxCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(tr("Your backup has no account"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Caption(tr("Create one now: it is added to the restored services and Jellyfin keeps your library. If Jellyfin already had a user, choose Sign in."),
                    modifier = Modifier.padding(top = 4.dp))
            }
        }

        if (phase == SetupTasks.Phase.IDLE && editing) {
            AccountForm(onSaved = {
                editing = false
                SetupState.setSkipped(app, SetupStep.ACCOUNT, false)
                SetupTasks.startAndApplyAccount(app) { startAll() }
            }, onSkip = {
                SetupState.setSkipped(app, SetupStep.ACCOUNT, true)
                goTo(SetupStep.SYNC)
            })
            return
        }

        AccountStatus(phase)
        val failed = UnifiedAccount.SERVICES.any { "failed" == UnifiedAccount.getStatus(app, it) }
        Footer {
            when (phase) {
                SetupTasks.Phase.STARTING -> Primary("Starting the services…", enabled = false, busy = true) {}
                SetupTasks.Phase.APPLYING -> Primary("Signing in…", enabled = false, busy = true) {}
                else -> {
                    Primary("Continue") { goTo(SetupStep.SYNC) }
                    if (failed || phase == SetupTasks.Phase.IDLE) {
                        Secondary("Try again") { SetupTasks.startAndApplyAccount(app) { startAll() } }
                    }
                    Secondary("Change the account") { editing = true }
                }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun AccountForm(onSaved: () -> Unit, onSkip: () -> Unit) {
        var create by remember { mutableStateOf(true) }
        var user by remember { mutableStateOf(UnifiedAccount.getUsername(app)) }
        var pass by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var checking by remember { mutableStateOf(false) }

        JxCard(Modifier.fillMaxWidth()) {
            // Signing in needs an account that came back with a restored backup; without one only creating is possible.
            if (UnifiedAccount.canSignIn(app)) {
                SegmentedTabs(listOf(tr("Create an account"), tr("Sign in")), if (create) 0 else 1, { create = it == 0; error = null },
                    Modifier.fillMaxWidth().padding(bottom = 8.dp))
            }
            Field(user, { user = it; error = null }, "Username", password = false)
            Field(pass, { pass = it; error = null }, "Password", password = true)
            if (create) Field(confirm, { confirm = it; error = null }, "Confirm password", password = true)
            Caption(tr(if (create) "At least 3 characters for the name (letters, digits, . _ -) and 6 for the password."
                else "Use an account that already exists in Jellyfin on this phone (for example after a restore)."),
                modifier = Modifier.padding(top = 8.dp))
            error?.let { Text(tr(it), color = Jx.bad, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
        }
        Footer {
            Primary(if (create) "Create the account" else "Sign in", enabled = !checking, busy = checking) {
                val u = user.trim()
                var problem = UnifiedAccount.validate(u, pass)
                if (problem == null && create && pass != confirm) problem = "Passwords do not match"
                if (problem != null) {
                    error = problem
                    return@Primary
                }
                if (create) {
                    UnifiedAccount.save(app, u, pass)
                    onSaved()
                    return@Primary
                }
                checking = true
                // Sign-in reads jellyfin.db and checks a PBKDF2 hash: never on the UI thread.
                val p = pass
                Thread({
                    val result = when {
                        !UnifiedAccount.jellyfinHasUser(app, u) -> "No account with this name was found on this phone. Choose CREATE ACCOUNT."
                        !UnifiedAccount.verifyAgainstJellyfin(app, u, p) -> "Wrong password for this account"
                        else -> null
                    }
                    act.runOnUiThread {
                        checking = false
                        if (result != null) error = result
                        else {
                            UnifiedAccount.save(app, u, p)
                            onSaved()
                        }
                    }
                }, "setup-signin").start()
            }
            Secondary("Skip for now", onSkip)
        }
    }

    @Composable
    @NonSkippableComposable
    private fun Field(value: String, onChange: (String) -> Unit, label: String, password: Boolean) {
        OutlinedTextField(
            value = value, onValueChange = onChange, singleLine = true,
            label = { Text(tr(label)) },
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Ascii, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }

    private val names = mapOf("jellyfin" to "Jellyfin", "transmission" to "Transmission", "radarr" to "Radarr",
        "sonarr" to "Sonarr", "prowlarr" to "Prowlarr")

    @Composable
    @NonSkippableComposable
    private fun AccountStatus(phase: SetupTasks.Phase) {
        JxCard(Modifier.fillMaxWidth()) {
            Text(tr("Account") + ": " + UnifiedAccount.getUsername(app), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Caption(tr(when (phase) {
                SetupTasks.Phase.STARTING -> "Starting the services. The first start of each one takes up to a minute."
                SetupTasks.Phase.APPLYING -> "Signing every service in with this account…"
                else -> "Each service now uses this account."
            }), modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
            val targets = SetupTasks.startTargets(app)
            targets.forEachIndexed { i, (id, _) ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 8.dp))
                val st = UnifiedAccount.getStatus(app, id)
                val up = SetupTasks.serviceUp[id] == true
                val (label, color) = when {
                    phase == SetupTasks.Phase.STARTING -> if (up) "Running" to Jx.ok else "Starting…" to Jx.accent
                    "ok" == st -> "Signed in" to Jx.ok
                    "failed" == st -> "Failed" to Jx.bad
                    phase == SetupTasks.Phase.APPLYING -> "Signing in…" to Jx.accent
                    up -> "Pending" to Jx.warn
                    else -> "Not running" to Jx.warn
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (id == "transmission") com.medram.aurelserver.services.QBit.name(app) else names[id] ?: id, color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Badge(tr(label), color)
                }
                val msg = UnifiedAccount.getMessage(app, id)
                if ("failed" == st && msg.isNotEmpty()) Caption(tr(msg), Jx.bad, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }

    // ------------------------------------------------------------------ 6. sync

    @Composable
    @NonSkippableComposable
    private fun SyncStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val anyCompanion = SetupTasks.companions(app).any { it.isInstalled }
        StepTitle("Link the services together", "The full sync connects everything: your download client (Transmission or qBittorrent) is signed in and linked to Radarr and Sonarr, Prowlarr gives them its search sites, and the Movies / TV folders are shared with Jellyfin.")
        if (!anyCompanion) {
            JxCard(Modifier.fillMaxWidth()) {
                Text(tr("Nothing to link"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Caption(tr("No download services are installed. Jellyfin works on its own; add the services later in Settings > Companion services."),
                    modifier = Modifier.padding(top = 4.dp))
            }
            Footer { Primary("Continue") { goTo(SetupStep.DONE) } }
            return
        }
        LaunchedEffect(Unit) {
            if (!SetupTasks.syncRunning && SetupTasks.syncResult == null) SetupTasks.runSync(app) { startAll() }
        }
        val running = SetupTasks.syncRunning
        val result = SetupTasks.syncResult
        JxCard(Modifier.fillMaxWidth()) {
            if (SetupTasks.syncWaiting) {
                Phase("Start the services", false, true)
                for ((id, _) in SetupTasks.startTargets(app)) {
                    val up = SetupTasks.serviceUp[id] == true
                    Row(Modifier.fillMaxWidth().padding(start = 30.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(if (up) Jx.ok else Jx.lineStrong, 7.dp)
                        Text(if (id == "transmission") com.medram.aurelserver.services.QBit.name(app) else names[id] ?: id, color = Jx.text2, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
                        Text(tr(if (up) "Running" else "Starting…"), color = if (up) Jx.ok else Jx.muted, fontSize = 12.sp)
                    }
                }
            } else {
                Phase("Start the services", true, false)
                Phase("Link the services", result != null, running)
            }
            if (SetupTasks.syncLines.isNotEmpty()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp).clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
                        for (l in SetupTasks.syncLines) {
                            val color: Color = when {
                                l.startsWith("✓") -> Jx.ok
                                l.startsWith("✗") -> Jx.bad
                                else -> Jx.muted
                            }
                            Text(l, color = color, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                        }
                    }
                }
            }
            result?.let { (ok, msg) ->
                Text((if (ok) "✓ " else "✗ ") + tr(msg), color = if (ok) Jx.ok else Jx.bad, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
            }
        }
        Footer {
            when {
                running -> Primary("Syncing…", enabled = false, busy = true) {}
                result != null && !result.first -> {
                    Primary("Continue") { goTo(SetupStep.DONE) }
                    Secondary("Run the sync again") { SetupTasks.runSync(app) { startAll() } }
                }
                else -> Primary("Continue", enabled = result != null) { goTo(SetupStep.DONE) }
            }
        }
    }

    // ------------------------------------------------------------------ summary

    @Composable
    @NonSkippableComposable
    private fun DoneStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val installed = SetupTasks.companions(app).filter { it.isInstalled }
        val running = ctl()?.isRunning == true
        val account = UnifiedAccount.isConfigured(app)
        val sync = SetupTasks.syncResult
        val permsOk = permissions().allEssentialGranted && SetupState.autostartConfirmed(app)

        StepTitle(if (manuallyOpened) "Setup summary" else "Aurel Server is ready",
            "What was set up on this phone. Anything you skipped can be done later; each line says where.")
        JxCard(Modifier.fillMaxWidth()) {
            SummaryRow(permsOk, "Permissions",
                if (permsOk) "All allowed" else "Some are missing: Settings > Permissions & Health",
                if (permsOk) null else "Permissions & Health")
            JxDivider(Modifier.padding(vertical = 10.dp))
            SummaryRow(running || JellyfinBootstrapper.isInitialized(app), "Jellyfin media server",
                if (running) "Installed and running" else "Installed", null)
            JxDivider(Modifier.padding(vertical = 10.dp))
            SummaryRow(installed.isNotEmpty(), "Download services",
                if (installed.isNotEmpty()) installed.joinToString(", ") { it.displayName }
                else "Skipped: install them in Settings > Companion services",
                if (installed.size < SetupTasks.COMPANIONS.size) "Companion services" else null)
            JxDivider(Modifier.padding(vertical = 10.dp))
            if (SetupState.wasRestored(app)) {
                SummaryRow(true, "Backup", "Restored", null)
                JxDivider(Modifier.padding(vertical = 10.dp))
            }
            SummaryRow(account, "Account",
                if (account) tr("Signed in as") + " " + UnifiedAccount.getUsername(app) else "Skipped: create it in Settings > Sync",
                if (account) null else "Sync")
            if (installed.isNotEmpty()) {
                JxDivider(Modifier.padding(vertical = 10.dp))
                val ok = sync?.first == true
                SummaryRow(ok, "Full sync",
                    if (ok) "The services are linked" else "Not finished: run it in Settings > Sync",
                    if (ok) null else "Sync")
            }
        }
        Footer {
            if (manuallyOpened) {
                Primary("Close") {
                    dismiss()
                    host.renderActiveTab()
                }
                Secondary("Run the setup again") { step = SetupStep.PERMISSIONS }
            } else {
                Primary("Start using Aurel Server") { finish() }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun SummaryRow(ok: Boolean, title: String, detail: String, settings: String?) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(24.dp).clip(jxShape(12)).background((if (ok) Jx.ok else Jx.warn).copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center) {
                Text(if (ok) "✓" else "!", color = if (ok) Jx.ok else Jx.warn, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(tr(title), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(tr(detail), color = Jx.muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp))
                if (settings != null) {
                    PillButton(tr("Open in Settings"), { if (manuallyOpened) { dismiss(); host.openSettings(settings) } else finishAndOpen(settings) },
                        Modifier.padding(top = 8.dp), compact = true, style = PillStyle.TONAL)
                }
            }
        }
    }
}

