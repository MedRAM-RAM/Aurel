package com.medram.aurelserver.ui.setup

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.NetworkRecovery
import com.medram.aurelserver.settings.FeedbackSettings
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.settings.Inside
import com.medram.aurelserver.settings.LocalSide
import com.medram.aurelserver.settings.WatchLinksSettings
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ProgressLine
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.StatusDot
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.home.FirstSteps
import com.medram.aurelserver.ui.home.openStorageSettings
import com.termux.R
import java.io.File

/**
 * The first-run setup: three full screens (what is installed, the login, the permissions), then Start hands everything
 * else to [SetupTasks.runAuto], which installs, signs in and links the services while the app is used. A strip on top of
 * the app ([buildStrip]) shows how far it is and opens the same sign with every part of the work ([showDetails]).
 * Also opened from Settings to review the setup, and to repair Jellyfin. Every screen is a [SetupFrame].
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
        /** The setup was just finished: run what was held back while it was up (auto-start, update checks). */
        fun onSetupFinished()
        /** Home, where the first steps card is. */
        fun openFirstSteps()
    }

    private val app = act.applicationContext
    private var root: ComposeView? = null
    private var step by mutableStateOf(SetupStep.WELCOME)
    private var tick by mutableIntStateOf(0)
    private var insetTop by mutableIntStateOf(0)
    private var insetBottom by mutableIntStateOf(0)
    private var bootMessage by mutableStateOf("")
    private var bootPercent by mutableIntStateOf(0)
    /** Mirrors the screen's visibility for the strip, which hides while the screen is up. */
    private var overlayVisible by mutableStateOf(false)
    /** Backups found on the phone (null while looking); set directly by the screenshot tests. */
    internal var backups by mutableStateOf<List<File>?>(null)

    /** Opened from Settings, from the strip's Details or to repair Jellyfin: it can be closed at any time. */
    var manuallyOpened = false
        private set

    val view: View? get() = root
    val isShowing: Boolean get() = root?.visibility == View.VISIBLE

    /** Screenshot tests: spinners are drawn still (an endless animation never lets the test settle). */
    internal var staticSpinners = false

    /** Reads the permissions (replaced in screenshot tests, where Robolectric cannot answer for storage). */
    internal var permissions: () -> AppPermissionManager.PermissionStatus = { AppPermissionManager.getStatus(app) }

    /** What the phone is and has (replaced in tests: Robolectric is no ARM64 phone). */
    internal var cpuSupported: () -> Boolean = { SetupChecks.cpuSupported() }
    internal var freeBytes: () -> Long = { SetupChecks.freeBytes(app) }
    internal var online: () -> Boolean = { NetworkRecovery.hasInternet(app) }
    internal var autostartNeeded: () -> Boolean = { AppPermissionManager.needsAutostart() }

    internal val login = LoginForm(UnifiedAccount.getUsername(app), UnifiedAccount.getPassword(app))
    /** Why Start did nothing, shown above the button. */
    private var startError by mutableStateOf<String?>(null)
    /** Start was tapped: the questions of Android are on their way, one after the other ([askNext]). */
    private var starting = false
    /** What was asked already: an answer is respected, only the files are asked for again. */
    private val asked = HashSet<String>()

    /** Starts the automatic setup (replaced in tests, which must not install anything). */
    internal var starter: () -> Unit = { SetupTasks.runAuto(app) }

    private fun ctl() = host.controller()

    /** The three steps and the restore page stay up until Start; the automatic setup runs behind the app. */
    private fun forced() = !SetupState.isDone(app) && step != SetupStep.AUTO

    /** The steps before Start. A login that came back with a backup is not asked for again. */
    private fun pages(): List<SetupStep> =
        if (SetupState.wasRestored(app) && UnifiedAccount.isConfigured(app)) listOf(SetupStep.WELCOME, SetupStep.PERMISSIONS)
        else listOf(SetupStep.WELCOME, SetupStep.ACCOUNT, SetupStep.PERMISSIONS)

    fun build(): View {
        val done = SetupState.isDone(app)
        step = SetupState.step(app)
        // Closed in the middle of it: go on at the same step, but never past a login that is still missing.
        if (step == SetupStep.RUNTIME || (step == SetupStep.PERMISSIONS && !UnifiedAccount.isConfigured(app))) step = SetupStep.WELCOME
        if (!done && !cpuSupported()) step = SetupStep.WELCOME // nothing can be installed here: say so, do not try
        if (!done) SetupState.markStarted(app)
        SetupTasks.onFinished = {
            if (!act.isFinishing && !act.isDestroyed) {
                host.renderActiveTab()
                host.onSetupFinished()
            }
        }
        // The app was closed while the automatic setup ran: go on where it stopped.
        if (!done && step == SetupStep.AUTO && !SetupTasks.autoRunning) starter()
        // The setup finished, but a part of it failed: try that part again.
        if (done) SetupTasks.resume(app)
        val v = ComposeView(act).apply {
            setBackgroundColor(AppTheme.bg())
            isClickable = true // the tabs underneath must not take touches
            isFocusable = true
            visibility = if (forced()) View.VISIBLE else View.GONE
            setContent { JxTheme { Screen() } }
        }
        overlayVisible = v.visibility == View.VISIBLE
        root = v
        applyInsets()
        return v
    }

    /** The strip on top of the app while the automatic setup runs (empty, so zero height, the rest of the time). */
    fun buildStrip(): View = ComposeView(act).apply { setContent { JxTheme { Strip() } } }

    /** Screenshot tests: show one screen without starting anything. */
    internal fun preview(s: SetupStep, percent: Int = 0, message: String = "") {
        step = s
        bootPercent = percent
        bootMessage = message
        root?.visibility = View.VISIBLE
        overlayVisible = true
        tick++
    }

    /** Called when the system bar insets change. */
    fun applyInsets() {
        insetTop = host.statusBarInsetTop()
        insetBottom = host.statusBarInsetBottom()
    }

    // ------------------------------------------------------------------ visibility

    private fun reveal() {
        val r = root ?: return
        r.visibility = View.VISIBLE
        overlayVisible = true
        r.bringToFront()
        host.setChromeForSetup(true)
        tick++
    }

    fun show(allowDismiss: Boolean) {
        // The activity asks at every start; while the setup runs behind the app only the strip shows.
        if (!allowDismiss && !forced()) return
        manuallyOpened = allowDismiss || manuallyOpened && isShowing
        if (allowDismiss && SetupState.isDone(app)) step = SetupStep.DONE
        reveal()
    }

    /** The strip's Details: the setup screen with every step, closed again with Hide. */
    fun showDetails() {
        manuallyOpened = true
        if (step != SetupStep.DONE) step = if (SetupState.isDone(app)) SetupStep.DONE else SetupStep.AUTO
        reveal()
    }

    /** The runtime has to be (re)installed on a phone that already finished the setup: show just that step. */
    fun showRuntimeRepair() {
        if (isShowing) return
        manuallyOpened = true
        step = SetupStep.RUNTIME
        reveal()
        ensureBootstrapStarted()
    }

    /** Hides the screen and gives the chrome back. */
    fun dismiss() {
        manuallyOpened = false
        root?.visibility = View.GONE
        overlayVisible = false
        if (step == SetupStep.RUNTIME) step = if (SetupState.isDone(app)) SetupStep.DONE else SetupState.step(app)
        host.setChromeForSetup(false)
    }

    /** Back press: close a review or the details, go one step back, or leave the app in the background. */
    fun closeIfAllowed(): Boolean {
        if (!isShowing) return false
        when {
            manuallyOpened || !forced() -> {
                dismiss()
                host.renderActiveTab()
            }
            step == SetupStep.WELCOME || !cpuSupported() -> act.moveTaskToBack(true)
            else -> goBack()
        }
        return true
    }

    /** Server state changed (called often): keep the screen in step with it. */
    fun render() {
        val r = root ?: return
        if (!forced() && !manuallyOpened) {
            if (isShowing) dismiss()
            return
        }
        if (!isShowing) {
            r.visibility = View.VISIBLE
            overlayVisible = true
        }
        // Screens built later (service pages) are added above it: stay on top.
        val parent = r.parent as? android.view.ViewGroup
        if (parent != null && parent.indexOfChild(r) != parent.childCount - 1) r.bringToFront()
        host.setChromeForSetup(true)
        tick++
    }

    /** Back in the app, maybe from a permission or storage screen: repaint, and go on with what waited for it. */
    fun refreshPermissions() {
        rescanBackups()
        if (starting && step == SetupStep.PERMISSIONS) askNext()
        else if (step == SetupStep.AUTO && SetupTasks.canContinue(app)) starter()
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

    /** Repairing Jellyfin on a set-up phone: start the runtime download (the first setup does it in [SetupTasks]). */
    fun ensureBootstrapStarted() {
        val c = ctl() ?: return
        if (JellyfinBootstrapper.isInitialized(app) || step != SetupStep.RUNTIME || !manuallyOpened) return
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
        tick++
    }

    private fun goBack() {
        val pages = pages()
        startError = null
        goTo(pages[(pages.indexOf(step) - 1).coerceAtLeast(0)])
    }

    /** Next on the login step: checks what was typed, saves it and goes on. */
    private fun saveLogin() {
        if (login.checking || !login.isValid()) return
        val user = login.user.trim()
        val pass = login.pass
        if (!login.existing) {
            UnifiedAccount.save(app, user, pass)
            goTo(SetupStep.PERMISSIONS)
            return
        }
        login.checking = true
        // Reads jellyfin.db and checks a PBKDF2 hash: never on the UI thread.
        Thread({
            val known = UnifiedAccount.jellyfinHasUser(app, user)
            val right = known && UnifiedAccount.verifyAgainstJellyfin(app, user, pass)
            act.runOnUiThread {
                login.checking = false
                when {
                    !known -> login.userError = "No account with this name came back with the backup."
                    !right -> login.passError = "Wrong password for this account"
                    else -> {
                        UnifiedAccount.save(app, user, pass)
                        goTo(SetupStep.PERMISSIONS)
                    }
                }
            }
        }, "setup-signin").start()
    }

    /** Start: Android asks for what it has not allowed yet, one question after the other, then the setup begins. */
    private fun start() {
        startError = null
        starting = true
        askNext()
    }

    /** The next question, or the setup itself. Each is asked once and a no is respected; only the files are needed. */
    private fun askNext() {
        val s = permissions()
        when {
            noSpace() -> stopStarting("There is not enough free space on the phone. Free up about 2 GB, then try again.")
            !s.storageGranted && asked.add("files") -> AppPermissionManager.requestStorage(act)
            !s.storageGranted -> {
                asked.remove("files")
                stopStarting("Files have to be allowed: the movies and series are kept there.")
            }
            !s.batteryExempted && asked.add("background") -> AppPermissionManager.requestBatteryOptimizationExemption(act)
            !s.notificationGranted && asked.add("notifications") && !AppPermissionManager.wasNotificationAsked(act) ->
                AppPermissionManager.requestNotification(act)
            else -> {
                starting = false
                startSetup()
            }
        }
        tick++
    }

    private fun stopStarting(why: String) {
        starting = false
        startError = why
    }

    private fun noSpace() = freeBytes() in 0 until SetupChecks.MIN_FREE_BYTES

    /** The three steps are done, everything else runs behind the app. */
    private fun startSetup() {
        goTo(SetupStep.AUTO)
        starter()
        dismiss()
        host.renderActiveTab()
    }

    // ------------------------------------------------------------------ screen

    @Composable
    private fun Screen() {
        tick // read: a change re-reads the server, permissions and services
        val density = LocalDensity.current
        val top = with(density) { insetTop.toDp() }
        val bottom = with(density) { insetBottom.toDp() }
        KeepScreenOn(step == SetupStep.RUNTIME && !JellyfinBootstrapper.isInitialized(app))
        when {
            step == SetupStep.RUNTIME -> Repair(top, bottom)
            step == SetupStep.AUTO || step == SetupStep.DONE -> Progress(top, bottom)
            !cpuSupported() -> Unsupported(top, bottom)
            else -> Steps(top, bottom)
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
    private fun Primary(label: String, busy: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        PillButton(tr(label), onClick, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, enabled = enabled, busy = busy && !staticSpinners)
    }

    @Composable
    private fun Link(label: String, onClick: () -> Unit) = PillButton(tr(label), onClick, Modifier.fillMaxWidth(), style = PillStyle.TEXT)

    @Composable
    private fun Spinner(size: Dp) {
        if (staticSpinners) CircularProgressIndicator({ 0.7f }, Modifier.size(size), color = Jx.accent, strokeWidth = 2.dp)
        else CircularProgressIndicator(Modifier.size(size), strokeWidth = 2.dp, color = Jx.accent)
    }

    private fun close() {
        dismiss()
        host.renderActiveTab()
    }

    // ------------------------------------------------------------------ the three steps, and the backup from the first

    @Composable
    @NonSkippableComposable
    private fun Steps(top: Dp, bottom: Dp) {
        val pages = pages()
        val restored = SetupState.wasRestored(app)
        val at = pages.indexOf(step) + 1
        fun sign(title: String, note: String) =
            SetupSign(tr(title), note, step = at, steps = if (at == 0) 0 else pages.size, onBack = if (step == SetupStep.WELCOME) null else ::goBack)
        SetupFrame(
            when {
                step == SetupStep.BACKUP -> sign("Restore a backup", tr("It brings back your settings, your login and your library, also from the old Jellyarr app."))
                step == SetupStep.ACCOUNT -> sign("Choose a name and a password", tr("You sign in with them on the TV and on the other devices at home."))
                step == SetupStep.PERMISSIONS -> sign("Allow what the server needs", tr("Tap Start setup: Android asks about what is still missing, then everything goes on by itself."))
                restored && UnifiedAccount.isConfigured(app) -> sign("Your backup is restored",
                    F.tf("Your settings are back, and so is your login: {0}. What this phone still needs is installed now.", ltr(UnifiedAccount.getUsername(app))))
                restored -> sign("Your backup is restored", tr("Your settings are back. What this phone still needs is installed now."))
                else -> sign("Turn your phone into a movie server", tr("Choose a movie or a series: it is downloaded, and plays on every screen at home."))
            },
            top, bottom, page = step, centered = step == SetupStep.WELCOME,
            buttons = {
                startError?.let {
                    Text(tr(it), color = Jx.bad, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
                }
                when (step) {
                    SetupStep.BACKUP -> Primary(if (backups.isNullOrEmpty()) "Choose a file" else "Choose another file") { host.pickBackupFile() }
                    SetupStep.ACCOUNT -> Primary("Next", busy = login.checking) { saveLogin() }
                    SetupStep.PERMISSIONS -> {
                        Primary("Start setup") { start() }
                        if (startError != null && noSpace()) Link("Open storage settings") { openStorageSettings(act) }
                    }
                    else -> {
                        Primary("Next") { goTo(pages[1]) }
                        if (!restored) Link("Restore a backup") { goTo(SetupStep.BACKUP) }
                    }
                }
            },
        ) {
            val problems = phoneProblems()
            val allowed = permissions()
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            AnimatedContent(step, Modifier.fillMaxWidth(), transitionSpec = {
                val side = if ((targetState > initialState) != rtl) 1 else -1
                ((slideInHorizontally(tween(260)) { side * it / 5 } + fadeIn(tween(260))) togetherWith
                    (slideOutHorizontally(tween(200)) { -side * it / 5 } + fadeOut(tween(120)))) using null
            }, label = "step") { page ->
                when (page) {
                    SetupStep.BACKUP -> Backups()
                    SetupStep.ACCOUNT -> Login(login, UnifiedAccount.canSignIn(app), ::saveLogin)
                    SetupStep.PERMISSIONS -> Group {
                        PermissionLines(act, allowed, autostartNeeded()) { AppPermissionManager.requestBatteryOptimizationExemption(act) }
                    }
                    else -> WhatIsInstalled(problems)
                }
            }
        }
    }

    /** What on this phone stands in the way, before anything is downloaded. */
    private fun phoneProblems(): List<PhoneProblem> = buildList {
        val free = freeBytes()
        if (free in 0 until SetupChecks.GOOD_FREE_BYTES) add(PhoneProblem(if (noSpace()) "Not enough free space" else "Little free space",
            F.tf("{0} free. Better: 2 GB, and more for the movies.", ltr(com.medram.aurelserver.util.Fmt.bytes(free))), "Free up") { openStorageSettings(act) })
        if (!online()) add(PhoneProblem("No internet", "The setup waits until it is back.", "Wi-Fi") {
            try { act.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } catch (_: Throwable) { }
        })
    }

    /** The services exist for 64-bit ARM only: better to say it here than after a download of 130 MB. */
    @Composable
    private fun Unsupported(top: Dp, bottom: Dp) {
        SetupFrame(SetupSign(tr("This device cannot run Aurel Server"), tr(SetupChecks.explain(SetupChecks.CPU_ERROR)), SetupSign.Tone.DARK),
            top, bottom, page = SetupStep.WELCOME, centered = true,
            buttons = {
                Primary("Get Aurel Player") {
                    val page = WatchLinksSettings.PLAYER_DOWNLOAD
                    try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } catch (_: Throwable) { Widgets.copy(act, "Aurel Player", page) }
                }
                Link("Close") { act.moveTaskToBack(true) }
            }) {
            Text(tr("You can still watch on it: install Aurel Server on another Android phone (most phones since 2017 work), and Aurel Player on this one."),
                color = Jx.text2, fontSize = 15.sp)
        }
    }

    @Composable
    private fun Backups() {
        val found = backups
        LaunchedEffect(found == null) { if (found == null) lookForBackups() }
        Column(Modifier.fillMaxWidth()) {
            Group(note = "The services stop, the backup is put in place and the app opens again. The setup then goes on by itself.") {
                when {
                    found == null -> Inside {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spinner(18.dp)
                            Text(tr("Looking for backups on this phone…"), color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                    found.isEmpty() -> Inside {
                        Text(tr("No backup was found on this phone"), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(tr("If you keep it somewhere else (Downloads, a USB drive, Google Drive), choose the file."), color = Jx.muted, fontSize = 13.sp)
                    }
                    else -> found.take(5).forEach { BackupRow(it) }
                }
            }
        }
    }

    @Composable
    private fun BackupRow(f: File) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(F.dateTime(f.lastModified()), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    if (BackupRestoreManager.isFromOldApp(f)) Box(Modifier.padding(start = 8.dp)) { Badge("Jellyarr", Jx.accent) }
                }
                Caption(dot(f.name, F.size(f.length())))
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

    // ------------------------------------------------------------------ Jellyfin repair

    @Composable
    @NonSkippableComposable
    private fun Repair(top: Dp, bottom: Dp) {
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
        val reason = (if (initialized) c?.lastError else bootErr) ?: c?.lastError ?: "Installation failed or incomplete."
        SetupFrame(
            SetupSign(
                tr(if (failed) "The setup stopped" else if (running) "The library is ready" else "Installing the library"),
                when {
                    failed -> tr(SetupChecks.explain(reason))
                    running -> ""
                    initialized -> tr("Starting it…")
                    else -> dot(tr(message.ifEmpty { "Getting ready…" }), "$pct%")
                },
                if (failed) SetupSign.Tone.FAILED else if (running) SetupSign.Tone.LIT else SetupSign.Tone.DARK, progress = pct / 100f, onClose = ::close),
            top, bottom, page = SetupStep.RUNTIME, centered = false,
            buttons = {
                if (failed) {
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
                    Link("Install it again from the start") { host.showReinstallConfirmation() }
                } else Primary(if (running) "Close" else "Installing…", busy = !running, enabled = running) { close() }
            },
        ) {
            Group {
                val phases = listOf("Download" to 40, "Unpack" to 88, "Set up the folders" to 95, "Check the files" to 100)
                var from = 0
                for ((label, to) in phases) {
                    val done = initialized || pct >= to
                    Part(tr(label), if (done) SetupTasks.StageState.DONE else if (!failed && working && pct >= from) SetupTasks.StageState.RUNNING else SetupTasks.StageState.WAITING)
                    from = to
                }
                Part(tr("Start"), if (running) SetupTasks.StageState.DONE else if (initialized && !failed) SetupTasks.StageState.RUNNING else SetupTasks.StageState.WAITING)
            }
            Log(c?.logs.orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }.takeLast(12))
        }
    }

    // ------------------------------------------------------------------ progress and details

    private fun stageLabel(stage: SetupTasks.Stage): String = when (stage) {
        SetupTasks.Stage.JELLYFIN -> dot(tr("Install the library"), "Jellyfin")
        SetupTasks.Stage.SERVICES -> tr("Install the download services")
        SetupTasks.Stage.ACCOUNT -> tr("Start the services and sign them in")
        SetupTasks.Stage.QUALITY -> tr("Set the download quality")
        SetupTasks.Stage.LINK -> tr("Link the services together")
        SetupTasks.Stage.SITES -> tr("Switch on the search sites")
    }

    /** A stage's state; on a phone set up earlier (nothing ran in this process) it is read from what is installed. */
    private fun stateOf(stage: SetupTasks.Stage): SetupTasks.StageState {
        SetupTasks.stageState[stage]?.let { return it }
        if (!SetupState.isDone(app)) return SetupTasks.StageState.WAITING
        return when (stage) {
            SetupTasks.Stage.JELLYFIN -> if (JellyfinBootstrapper.isInitialized(app)) SetupTasks.StageState.DONE else SetupTasks.StageState.FAILED
            SetupTasks.Stage.SERVICES -> if (companionInstalled().all { it.second }) SetupTasks.StageState.DONE else SetupTasks.StageState.FAILED
            else -> SetupTasks.StageState.DONE
        }
    }

    private fun companionInstalled(): List<Pair<String, Boolean>> = SetupTasks.COMPANIONS.map { (id, _) ->
        id to (if (id == "transmission") com.medram.aurelserver.services.QBit.transmissionInstalled()
            else MediaServiceManager.getInstance(app).getService(id)?.isInstalled == true)
    }

    /** What runs now, in one line. */
    private fun currentLine(): String {
        val stage = SetupTasks.Stage.values().firstOrNull { SetupTasks.stageState[it] == SetupTasks.StageState.RUNNING }
            ?: return tr("Getting ready…")
        return when (stage) {
            SetupTasks.Stage.JELLYFIN -> dot(F.tf("Installing {0}", ServiceLooks.fullName("jellyfin")), "${SetupTasks.jellyfinPercent}%")
            SetupTasks.Stage.SERVICES -> SetupTasks.installCurrent?.let { id ->
                dot(F.tf("Installing {0}", ServiceLooks.fullName(id)), "${SetupTasks.installPercent}%")
            } ?: stageLabel(stage)
            else -> stageLabel(stage)
        }
    }

    @Composable
    @NonSkippableComposable
    private fun Progress(top: Dp, bottom: Dp) {
        val running = SetupTasks.autoRunning
        val done = SetupState.isDone(app)
        val problems = SetupTasks.Stage.values().any { stateOf(it) == SetupTasks.StageState.FAILED }
        val stopped = !running && !done
        val attention = !running && (problems || stopped)
        SetupFrame(
            SetupSign(
                tr(if (running) "Setting up" else if (stopped) "The setup stopped" else if (problems) "Almost ready" else "Ready"),
                when {
                    running -> currentLine()
                    stopped -> tr("What stopped it is marked below. Everything already done is kept.")
                    problems -> tr("What needs attention is marked below.")
                    else -> tr("Everything is installed, signed in and linked.")
                },
                if (running || (problems && !stopped)) SetupSign.Tone.DARK else if (stopped) SetupSign.Tone.FAILED else SetupSign.Tone.LIT,
                progress = (if (done) 100 else SetupTasks.autoPercent()) / 100f, onClose = ::close),
            top, bottom, page = SetupStep.AUTO, centered = false,
            buttons = {
                if (attention) {
                    Primary("Try again") {
                        if (done) SetupTasks.retryFailed(app) else starter()
                        tick++
                    }
                    if (SetupTasks.stageNote.isNotEmpty()) Link("Report this problem") { FeedbackSettings.show(act, SetupTasks.problemReport()) }
                } else {
                    Primary(if (running) "Use the app meanwhile" else "Close") { close() }
                    if (done && !running && manuallyOpened) Link("Run the setup again") { starter(); tick++ }
                }
            },
        ) {
            if (running) Text(tr("Keep the phone on Wi-Fi and, if you can, on the charger."), color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(bottom = 12.dp))
            Group { SetupTasks.Stage.values().forEach { StageLines(it) } }
            Log(SetupTasks.autoLog)
        }
    }

    /** One part of the work with its mark: a tick, a spinner, a warning, or a dot while it waits. */
    @Composable
    private fun Part(title: String, state: SetupTasks.StageState, end: String? = null, start: Dp = 0.dp) {
        Row(Modifier.fillMaxWidth().padding(start = LocalSide.current + start, end = LocalSide.current, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    SetupTasks.StageState.DONE -> Glyph(R.drawable.ic_check, Jx.ok, 20.dp, tr("Done"))
                    SetupTasks.StageState.FAILED -> Glyph(R.drawable.ic_warning, Jx.bad, 20.dp, tr("Failed"))
                    SetupTasks.StageState.RUNNING -> Spinner(16.dp)
                    SetupTasks.StageState.WAITING -> StatusDot(Jx.lineStrong, 8.dp)
                }
            }
            Text(title, color = if (state == SetupTasks.StageState.WAITING) Jx.muted else Jx.text, fontSize = if (start > 0.dp) 14.sp else 15.sp,
                fontWeight = if (state == SetupTasks.StageState.RUNNING) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.padding(start = 12.dp).weight(1f))
            if (end != null) Text(ltr(end), color = Jx.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    @Composable
    @NonSkippableComposable
    private fun StageLines(stage: SetupTasks.Stage) {
        val state = stateOf(stage)
        Part(stageLabel(stage), state, if (stage == SetupTasks.Stage.JELLYFIN && state == SetupTasks.StageState.RUNNING) "${SetupTasks.jellyfinPercent}%" else null)
        val color = if (state == SetupTasks.StageState.FAILED) Jx.bad else Jx.muted
        if (stage != SetupTasks.Stage.SERVICES) SetupTasks.stageNote[stage]?.lines()?.forEach { PartNote(tr(it), color) }
        else {
            for ((id, installed) in companionInstalled()) {
                val current = SetupTasks.installCurrent == id
                val error = if (installed || current) null else SetupTasks.installResults[id]
                Part(ServiceLooks.fullName(id), when {
                    current -> SetupTasks.StageState.RUNNING
                    installed -> SetupTasks.StageState.DONE
                    error != null -> SetupTasks.StageState.FAILED
                    else -> SetupTasks.StageState.WAITING
                }, if (current) "${SetupTasks.installPercent}%" else null, start = 32.dp)
                if (error != null) PartNote(tr(error), Jx.bad, 64.dp)
            }
        }
    }

    @Composable
    private fun PartNote(text: String, color: androidx.compose.ui.graphics.Color, start: Dp = 32.dp) {
        Text(text, color = color, fontSize = 13.sp, modifier = Modifier.padding(start = LocalSide.current + start, end = LocalSide.current, bottom = 6.dp))
    }

    /** What the work wrote down, for the one who wants to know. */
    @Composable
    private fun Log(lines: List<String>) {
        if (lines.isEmpty()) return
        var open by remember { mutableStateOf(false) }
        PillButton(tr(if (open) "Hide details" else "Show details"), { open = !open }, Modifier.padding(top = 8.dp), style = PillStyle.TEXT)
        if (open) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.fillMaxWidth().clip(jxShape(16)).background(Jx.inner).padding(12.dp)) {
                for (l in lines.takeLast(60)) Text(l, color = when {
                    l.startsWith("✓") || "✔" in l || l.startsWith("[OK]") -> Jx.ok
                    l.startsWith("✗") || "✖" in l || l.startsWith("[FAIL]") -> Jx.bad
                    else -> Jx.text2
                }, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }

    // ------------------------------------------------------------------ strip on top of the app

    @Composable
    private fun Strip() {
        val running = SetupTasks.autoRunning
        val finished = SetupTasks.autoFinished
        val stopped = !running && !finished && !SetupState.isDone(app) && SetupTasks.stageState.isNotEmpty()
        KeepScreenOn(running)
        if (overlayVisible || !(running || stopped || (finished && !SetupTasks.stripHidden))) return
        val problems = SetupTasks.autoHasProblems
        val pct = SetupTasks.autoPercent()
        Column(Modifier.fillMaxWidth().background(Jx.card).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    running -> Spinner(20.dp)
                    problems || stopped -> Glyph(R.drawable.ic_warning, Jx.warn, 20.dp)
                    else -> Glyph(R.drawable.ic_check, Jx.ok, 20.dp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(when {
                        running -> dot(tr("Setting up"), "$pct%")
                        stopped -> tr("The setup stopped")
                        problems -> tr("Almost ready")
                        else -> tr("Ready")
                    }, color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(when {
                        running -> currentLine()
                        problems || stopped -> tr("Tap Details to see what needs attention.")
                        else -> tr("Everything is installed, signed in and linked.")
                    }, color = Jx.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (finished && !running && !problems && FirstSteps.isWanted(app)) {
                    PillButton(tr("First steps"), { SetupTasks.closeStrip(app); host.openFirstSteps() }, compact = true, style = PillStyle.PRIMARY)
                } else PillButton(tr("Details"), { showDetails() }, compact = true)
                // A setup that stopped stays in sight: the app cannot work before it is finished.
                if (!running && !stopped) RoundIconButton(R.drawable.ic_close, tr("Close"), { SetupTasks.closeStrip(app) })
            }
            if (running) ProgressLine(pct / 100f, Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), height = 4.dp)
        }
    }
}
