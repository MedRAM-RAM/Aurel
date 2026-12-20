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
 * The first-run setup. One welcome screen says what will be installed and asks for the login and the permissions;
 * START hands everything else to [SetupTasks.runAuto], which installs, signs in and links the services while the app
 * is used. A strip on top of the app ([buildStrip]) shows the progress and opens the same screen with every detail
 * ([showDetails]), which can be hidden again. Also opened from Settings to review the setup, and to repair Jellyfin.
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

    /** Starts the automatic setup (replaced in tests, which must not install anything). */
    internal var starter: () -> Unit = { SetupTasks.runAuto(app) }

    private fun ctl() = host.controller()

    /** The welcome and restore screens stay up until START; the automatic setup runs behind the app. */
    private fun forced() = !SetupState.isDone(app) && step != SetupStep.AUTO

    fun build(): View {
        val done = SetupState.isDone(app)
        step = SetupState.step(app)
        // Steps of the old setup (an update in the middle of it) come back to the welcome screen.
        if (step == SetupStep.RUNTIME || step == SetupStep.SERVICES || step == SetupStep.ACCOUNT || step == SetupStep.SYNC) {
            step = SetupStep.PERMISSIONS
        }
        if (!done) SetupState.markStarted(app)
        SetupTasks.onFinished = {
            if (!act.isFinishing && !act.isDestroyed) {
                host.renderActiveTab()
                host.onSetupFinished()
            }
        }
        // The app was closed while the automatic setup ran: go on where it stopped.
        if (!done && step == SetupStep.AUTO && !SetupTasks.autoRunning) starter()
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

    /** Back press: close a review or the details, go back from the restore screen, or leave the app in the background. */
    fun closeIfAllowed(): Boolean {
        if (!isShowing) return false
        when {
            manuallyOpened || !forced() -> {
                dismiss()
                host.renderActiveTab()
            }
            step == SetupStep.BACKUP -> goTo(SetupStep.PERMISSIONS)
            else -> act.moveTaskToBack(true)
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

    /** START: the welcome screen is done, everything else runs behind the app. */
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
        val scroll = rememberScrollState()
        LaunchedEffect(step) { scroll.scrollTo(0) }
        val density = LocalDensity.current
        val top = with(density) { insetTop.toDp() }
        val bottom = with(density) { insetBottom.toDp() }
        KeepScreenOn(step == SetupStep.RUNTIME && !JellyfinBootstrapper.isInitialized(app))
        Column(
            Modifier.fillMaxSize().background(Jx.bg).verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, top = top + 16.dp, bottom = bottom + 24.dp),
        ) {
            Header()
            when (step) {
                SetupStep.RUNTIME -> RuntimeStep(tick)
                SetupStep.BACKUP -> BackupStep(tick)
                SetupStep.AUTO, SetupStep.DONE -> ProgressScreen(tick)
                else -> WelcomeScreen(tick)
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
            if (manuallyOpened || !forced()) {
                RoundIconButton(R.drawable.ic_close, tr("Close"), {
                    dismiss()
                    host.renderActiveTab()
                })
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun StepTitle(title: String, text: String) {
        Text(tr(title), color = Jx.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
        Text(tr(text), color = Jx.text2, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
    }

    @Composable
    @NonSkippableComposable
    private fun SectionLabel(text: String) {
        Text(tr(text), color = Jx.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp, start = 4.dp))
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

    @Composable
    @NonSkippableComposable
    private fun Spinner(modifier: Modifier, stroke: androidx.compose.ui.unit.Dp) {
        if (staticSpinners) CircularProgressIndicator({ 0.7f }, modifier, color = Jx.accent, strokeWidth = stroke)
        else CircularProgressIndicator(modifier, strokeWidth = stroke, color = Jx.accent)
    }

    /** ✓ done, spinner in progress, ✗ failed, ○ waiting. */
    @Composable
    @NonSkippableComposable
    private fun StateMark(state: SetupTasks.StageState) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (state) {
                SetupTasks.StageState.DONE -> Text("✓", color = Jx.ok, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                SetupTasks.StageState.FAILED -> Text("✗", color = Jx.bad, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                SetupTasks.StageState.RUNNING -> Spinner(Modifier.size(14.dp), 2.dp)
                SetupTasks.StageState.WAITING -> StatusDot(Jx.lineStrong, 7.dp)
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun Phase(label: String, done: Boolean, active: Boolean) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            StateMark(when {
                done -> SetupTasks.StageState.DONE
                active -> SetupTasks.StageState.RUNNING
                else -> SetupTasks.StageState.WAITING
            })
            Text(tr(label), color = if (done || active) Jx.text else Jx.muted, fontSize = 13.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(start = 10.dp))
        }
    }

    // ------------------------------------------------------------------ welcome

    private fun describe(id: String): String = when (id) {
        "jellyfin" -> "The media server: plays your movies and series on every screen at home."
        "transmission" -> "Downloads the torrents. Light and simple."
        "radarr" -> "Finds movies, sends them to the download client and files them in Movies."
        "sonarr" -> "Does the same for series and new episodes."
        "prowlarr" -> "Manages the search sites (indexers) that Radarr and Sonarr use."
        else -> ""
    }

    private val installNames = linkedMapOf("jellyfin" to "Jellyfin", "transmission" to "Transmission", "radarr" to "Radarr",
        "sonarr" to "Sonarr", "prowlarr" to "Prowlarr")

    /** The quality line of the welcome screen, from the screen this phone has. */
    private fun qualityLine(): String {
        val res = runCatching { com.medram.aurelserver.services.QualityRecommendation.forDevice(app).resolution }.getOrDefault("1080p")
        return if (res == "720p") "Download quality: the smallest 720p files, to save space. Change it in Media > Download quality."
        else "Download quality: the smallest 1080p files (720p when a title has none), never 4K, to save space. Change it in Media > Download quality."
    }

    @Composable
    @NonSkippableComposable
    private fun WelcomeScreen(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val restored = SetupState.wasRestored(app)
        val hasAccount = UnifiedAccount.isConfigured(app)
        var create by remember { mutableStateOf(true) }
        var user by remember { mutableStateOf(UnifiedAccount.getUsername(app)) }
        var pass by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        var checking by remember { mutableStateOf(false) }

        StepTitle(if (restored) "Your backup is restored" else "Set up your media server",
            "Aurel Server installs everything below and links it for you. Choose your login and tap Start: you can use the app while it works, and a bar at the top shows how far it is.")

        SectionLabel("WHAT WILL BE INSTALLED")
        JxCard(Modifier.fillMaxWidth()) {
            installNames.entries.forEachIndexed { i, (id, name) ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 8.dp))
                InstallItem(id, name)
            }
            JxDivider(Modifier.padding(vertical = 10.dp))
            Bullet("Recommended search sites, all switched on")
            if (!restored) {
                Bullet(qualityLine())
                Bullet("Starts by itself when you open the app, with all its services")
            }
            Bullet("Everything is linked: one login, shared Movies and TV folders, the download client in Radarr and Sonarr")
        }

        SectionLabel("YOUR LOGIN")
        JxCard(Modifier.fillMaxWidth()) {
            if (hasAccount) {
                Text(tr("Login") + ": " + UnifiedAccount.getUsername(app), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Caption(tr("Jellyfin and every service use this login."), modifier = Modifier.padding(top = 2.dp))
            } else {
                // Signing in needs an account that came back with a restored backup; without one only creating is possible.
                if (UnifiedAccount.canSignIn(app)) {
                    SegmentedTabs(listOf(tr("Create an account"), tr("Sign in")), if (create) 0 else 1, { create = it == 0; error = null },
                        Modifier.fillMaxWidth().padding(bottom = 8.dp))
                }
                Field(user, { user = it; error = null }, "Username", password = false)
                Field(pass, { pass = it; error = null }, "Password", password = true)
                if (create) Field(confirm, { confirm = it; error = null }, "Confirm password", password = true)
                Text(tr(if (create) "One login for Jellyfin, Radarr, Sonarr, Prowlarr and the download client. At least 3 characters for the name (letters, digits, . _ -) and 6 for the password."
                    else "Use an account that already exists in Jellyfin on this phone (for example after a restore)."),
                    color = Jx.muted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
            }
            error?.let { Text(tr(it), color = Jx.bad, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
        }

        SectionLabel("PERMISSIONS")
        PermissionsCard()

        Footer {
            Primary("Start", enabled = !checking, busy = checking) {
                if (hasAccount) { afterAccount(); return@Primary }
                val u = user.trim()
                var problem = UnifiedAccount.validate(u, pass)
                if (problem == null && create && pass != confirm) problem = "Passwords do not match"
                if (problem != null) {
                    error = problem
                    return@Primary
                }
                if (create) {
                    UnifiedAccount.save(app, u, pass)
                    afterAccount()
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
                            afterAccount()
                        }
                    }
                }, "setup-signin").start()
            }
            if (!restored) Secondary("Restore a backup instead") { goTo(SetupStep.BACKUP) }
        }
    }

    /** The login is saved: ask for the folder permission the setup cannot do without, confirm the others, start. */
    private fun afterAccount() {
        val s = permissions()
        when {
            !s.storageGranted -> {
                android.widget.Toast.makeText(act, com.medram.aurelserver.I18n.tr("Allow All files access first: the media folders need it."),
                    android.widget.Toast.LENGTH_LONG).show()
                AppPermissionManager.requestStorage(act)
            }
            !s.allEssentialGranted -> confirmSkipPermissions { startSetup() }
            else -> startSetup()
        }
        tick++
    }

    @Composable
    @NonSkippableComposable
    private fun InstallItem(id: String, name: String) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(jxShape(10)).background(Jx.inner), contentAlignment = Alignment.Center) {
                Image(painterResource(ServiceLooks.iconRes(id)), contentDescription = null, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(name, color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(tr(describe(id)), color = Jx.muted, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
            if (id == "jellyfin") {
                Text(com.medram.aurelserver.ui.design.ltr("~130 MB"), color = Jx.muted, fontSize = 11.5.sp)
            } else {
                // The size of the download, not of the unpacked service.
                var bytes by remember(id) { mutableStateOf(com.medram.aurelserver.install.DownloadSizes.cached(id)) }
                LaunchedEffect(id) {
                    if (bytes == null) bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.medram.aurelserver.install.DownloadSizes.fetch(id) }
                }
                bytes?.let { Text(com.medram.aurelserver.ui.design.ltr(com.medram.aurelserver.util.Fmt.bytes(it)), color = Jx.muted, fontSize = 11.5.sp) }
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun Bullet(text: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
            Text("✓", color = Jx.ok, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp))
            Text(tr(text), color = Jx.text2, fontSize = 13.sp, lineHeight = 18.sp)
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

    private class Perm(val title: String, val why: String, val granted: Boolean, val ask: () -> Unit)

    @Composable
    @NonSkippableComposable
    private fun PermissionsCard() {
        val s = permissions()
        val perms = listOf(
            Perm("All files access", "Creates the AurelServerMedia folder and reads the movies and series you add.", s.storageGranted) {
                AppPermissionManager.requestStorage(act)
            },
            Perm("Notifications", "Shows that the server is running, which keeps Android from closing it.", s.notificationGranted) {
                AppPermissionManager.requestNotification(act)
            },
            Perm("Unrestricted battery", "Lets Jellyfin and the downloads keep going with the screen off.", s.batteryExempted) {
                AppPermissionManager.requestBatteryOptimizationExemption(act)
            },
        )
        val opened = SetupState.autostartOpened(app)
        JxCard(Modifier.fillMaxWidth()) {
            perms.forEachIndexed { i, p ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 10.dp))
                PermRow(p.title, p.why) {
                    if (p.granted) Badge(tr("Allowed"), Jx.ok)
                    else PillButton(tr("Allow"), p.ask, compact = true, style = PillStyle.TONAL)
                }
            }
            JxDivider(Modifier.padding(vertical = 10.dp))
            PermRow("Run in the background (autostart)",
                "Xiaomi, Vivo, Oppo, Huawei and Samsung can still close the app. Open their power settings, allow Aurel Server to run in the background, then tap \"I allowed it\".") {
                when {
                    SetupState.autostartConfirmed(app) -> Badge(tr("Allowed"), Jx.ok)
                    opened -> PillButton(tr("I allowed it"), { SetupState.setAutostartConfirmed(app); tick++ }, compact = true, style = PillStyle.TONAL)
                    else -> PillButton(tr("Open"), {
                        AppPermissionManager.openOemBackgroundSettings(act)
                        SetupState.setAutostartOpened(app)
                        tick++
                    }, compact = true, style = PillStyle.TONAL)
                }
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

    private fun confirmSkipPermissions(onYes: () -> Unit) {
        val body = UiKit.body(act, com.medram.aurelserver.I18n.tr(
            "Without them Android can stop the download of Jellyfin, the server and the downloads when the screen turns off. You can allow them later in Settings > Permissions & Health."))
        Widgets.dialog(act, com.medram.aurelserver.I18n.tr("Continue without these permissions?"), null, body,
            com.medram.aurelserver.I18n.tr("Continue"), AppTheme.accent(), { onYes() }, com.medram.aurelserver.I18n.tr("Back"), null)
    }

    // ------------------------------------------------------------------ Jellyfin repair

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
                else -> Primary(if (running) "Close" else "Installing…", enabled = running, busy = !running) {
                    dismiss()
                    host.renderActiveTab()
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
    // ------------------------------------------------------------------ backup (from the welcome screen)

    @Composable
    @NonSkippableComposable
    private fun BackupStep(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val found = backups
        LaunchedEffect(found == null) { if (found == null) lookForBackups() }
        StepTitle("Do you have a backup?", "Restoring one brings back your settings, account, library and services, also from a backup of the old Jellyarr app.")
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
        Caption(tr("Restoring stops the services, puts the backup in place and restarts the app. The setup then goes on by itself."),
            modifier = Modifier.padding(top = 10.dp))
        Footer {
            if (found != null && found.isEmpty()) Primary("Choose a backup file") { host.pickBackupFile() }
            else Secondary("Choose another file") { host.pickBackupFile() }
            Secondary("Back") { goTo(SetupStep.PERMISSIONS) }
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

    // ------------------------------------------------------------------ progress and details

    private fun stageLabel(stage: SetupTasks.Stage): String = when (stage) {
        SetupTasks.Stage.JELLYFIN -> "Install Jellyfin"
        SetupTasks.Stage.SERVICES -> "Install the download services"
        SetupTasks.Stage.ACCOUNT -> "Start the services and sign them in"
        SetupTasks.Stage.QUALITY -> "Set the download quality"
        SetupTasks.Stage.LINK -> "Link the services together"
        SetupTasks.Stage.SITES -> "Switch on the search sites"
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

    /** One line for the strip: what runs now. */
    private fun currentLine(): String {
        val stage = SetupTasks.Stage.values().firstOrNull { SetupTasks.stageState[it] == SetupTasks.StageState.RUNNING }
            ?: return tr("Getting ready…")
        return when (stage) {
            SetupTasks.Stage.JELLYFIN -> tr("Installing") + " Jellyfin · " + com.medram.aurelserver.ui.design.ltr("${SetupTasks.jellyfinPercent}%")
            SetupTasks.Stage.SERVICES -> SetupTasks.installCurrent?.let { id ->
                tr("Installing") + " " + (installNames[id] ?: id) + " · " + com.medram.aurelserver.ui.design.ltr("${SetupTasks.installPercent}%")
            } ?: tr(stageLabel(stage))
            else -> tr(stageLabel(stage))
        }
    }

    @Composable
    @NonSkippableComposable
    private fun ProgressScreen(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val running = SetupTasks.autoRunning
        val done = SetupState.isDone(app)
        val problems = SetupTasks.Stage.values().any { stateOf(it) == SetupTasks.StageState.FAILED }
        val stopped = !running && !done
        val pct = if (done) 100 else SetupTasks.autoPercent()
        StepTitle(
            when {
                running -> "Setting up Aurel Server"
                stopped -> "The setup stopped"
                problems -> "Setup finished with problems"
                else -> "Aurel Server is ready"
            },
            when {
                running -> "You can use the app meanwhile. Keep the phone on Wi-Fi and, if you can, on the charger."
                stopped -> "Look at the step marked ✗, then tap Try again. Everything already done is kept."
                problems -> "The steps marked ✗ need attention. Try again, or fix them later in Settings."
                else -> "Everything is installed, signed in and linked."
            },
        )
        JxCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (running) currentLine() else tr(if (done) "Finished" else "Stopped"), color = Jx.text, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(com.medram.aurelserver.ui.design.ltr("$pct%"), color = Jx.accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            ProgressLine(pct / 100f, Modifier.fillMaxWidth().padding(top = 10.dp), height = 6.dp)
        }
        JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            SetupTasks.Stage.values().forEachIndexed { i, stage ->
                if (i > 0) JxDivider(Modifier.padding(vertical = 8.dp))
                StageRow(stage)
            }
        }
        if (SetupTasks.autoLog.isNotEmpty()) LogBox(SetupTasks.autoLog)
        Footer {
            if (!running && (problems || stopped)) Primary("Try again") { starter(); tick++ }
            val label = if (done && !problems && !manuallyOpened) "Start using Aurel Server" else "Hide"
            if (!running && (problems || stopped)) Secondary(label) { dismiss(); host.renderActiveTab() }
            else Primary(label) { dismiss(); host.renderActiveTab() }
            if (done && !running && !problems && manuallyOpened) Secondary("Run the setup again") { starter(); tick++ }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun StageRow(stage: SetupTasks.Stage) {
        val state = stateOf(stage)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StateMark(state)
            Text(tr(stageLabel(stage)), color = if (state == SetupTasks.StageState.WAITING) Jx.muted else Jx.text, fontSize = 14.sp,
                fontWeight = if (state == SetupTasks.StageState.RUNNING) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.padding(start = 10.dp).weight(1f))
            if (stage == SetupTasks.Stage.JELLYFIN && state == SetupTasks.StageState.RUNNING) {
                Text(com.medram.aurelserver.ui.design.ltr("${SetupTasks.jellyfinPercent}%"), color = Jx.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        val note = SetupTasks.stageNote[stage]
        if (note != null && stage != SetupTasks.Stage.SERVICES) {
            Caption(tr(note), if (state == SetupTasks.StageState.FAILED) Jx.bad else Jx.muted, modifier = Modifier.padding(start = 30.dp, top = 2.dp))
        }
        if (stage == SetupTasks.Stage.SERVICES) {
            for ((id, installed) in companionInstalled()) {
                val error = if (SetupTasks.installResults.containsKey(id)) SetupTasks.installResults[id] else null
                val (label, color) = when {
                    SetupTasks.installCurrent == id -> (tr("Installing…") + " " + com.medram.aurelserver.ui.design.ltr("${SetupTasks.installPercent}%")) to Jx.accent
                    installed -> tr("Installed") to Jx.ok
                    error != null -> (tr("Failed") + ": " + tr(error)) to Jx.bad
                    else -> tr("Waiting") to Jx.muted
                }
                Row(Modifier.fillMaxWidth().padding(start = 30.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(ServiceLooks.iconRes(id)), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(installNames[id] ?: id, color = Jx.text2, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
                    Text(label, color = color, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            if (SetupTasks.installCurrent != null && SetupTasks.installMessage.isNotEmpty()) {
                Caption(tr(SetupTasks.installMessage), modifier = Modifier.padding(start = 30.dp, top = 4.dp))
            }
        }
    }

    @Composable
    @NonSkippableComposable
    private fun LogBox(lines: List<String>) {
        var open by remember { mutableStateOf(false) }
        Text(
            tr(if (open) "Hide details" else "Show details"), color = Jx.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 12.dp).clip(jxShape(8)).clickable(role = Role.Button) { open = !open }
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
        if (open) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
                    for (l in lines.takeLast(60)) {
                        val color: Color = when {
                            l.startsWith("✓") || l.contains("✔") || l.startsWith("[OK]") -> Jx.ok
                            l.startsWith("✗") || l.contains("✖") || l.startsWith("[FAIL]") -> Jx.bad
                            else -> Jx.muted
                        }
                        Text(l, color = color, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                    }
                }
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
        Column(Modifier.fillMaxWidth().background(Jx.card).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    running -> Spinner(Modifier.size(18.dp), 2.dp)
                    problems || stopped -> Text("!", color = Jx.warn, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    else -> Text("✓", color = Jx.ok, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(tr(when {
                        running -> "Setting up Aurel Server"
                        stopped -> "The setup stopped"
                        problems -> "Setup finished with problems"
                        else -> "Aurel Server is ready"
                    }), color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(when {
                        running -> currentLine()
                        problems || stopped -> tr("Tap Details to see what needs attention.")
                        else -> tr("Everything is installed, signed in and linked.")
                    }, color = Jx.muted, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                if (running) Text(com.medram.aurelserver.ui.design.ltr("$pct%"), color = Jx.accent, fontSize = 14.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
                PillButton(tr("Details"), { showDetails() }, compact = true, style = PillStyle.TONAL)
                if (!running) RoundIconButton(R.drawable.ic_close, tr("Close"), { SetupTasks.stripHidden = true })
            }
            if (running) ProgressLine(pct / 100f, Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp), height = 4.dp)
        }
    }
}
