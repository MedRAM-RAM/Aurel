package com.medram.aurelserver.ui.account

import android.app.Activity
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.settings.Group
import com.medram.aurelserver.settings.Inside
import com.medram.aurelserver.settings.LocalSide
import com.medram.aurelserver.settings.SettingsKit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.setup.SetupState

/**
 * One username and password for every service: the account dialog, the background apply and its lines in Settings.
 * (The first-run setup asks for the account itself: ui/setup.)
 */
class UnifiedAccountUi(private val act: Activity, private val host: Host) {

    interface Host {
        fun openWeb(svc: ManagedService)
        fun refreshSecurity()
    }

    private var version by mutableIntStateOf(0)
    private var lastAutoApply = 0L

    private var applyRunning = false
    private var applyForced = false
    private var rerun = false
    private var rerunAnnounce = false
    /** Services that already reported a result during the current apply. */
    private val reportedThisRun = HashSet<String>()

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private fun alive() = !act.isFinishing && !act.isDestroyed
    private fun label(s: String) = SettingsKit.buttonLabel(s)
    private fun bg(r: () -> Unit) = Thread(r, "unified-account").start()

    /**
     * Called from onResume: once the first-run setup (ui/setup) is finished, silently signs in services that are not
     * signed in with the account yet. The setup itself asks for the account, the services and a backup to restore.
     */
    fun maybeRunFirstRunFlow() {
        try {
            if (!alive() || !SetupState.isDone(act)) return
            if (!UnifiedAccount.isFirstRunDone(act)) UnifiedAccount.setFirstRunDone(act)
            if (com.medram.aurelserver.services.AutomationPrefs.isAccountAutoSync(act) && UnifiedAccount.hasDue(act) &&
                System.currentTimeMillis() - lastAutoApply > 45000L) {
                lastAutoApply = System.currentTimeMillis()
                apply(false, false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "first-run flow: " + t.message)
        }
    }

    private fun dialogRoot() = UiKit.column(act).apply {
        setPadding(dp(20), dp(20), dp(20), dp(18))
        background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
    }

    private fun buttons(vararg b: View) = UiKit.buttonRow(act, *b).apply {
        (layoutParams as LinearLayout.LayoutParams).topMargin = dp(18)
    }

    private fun input(hint: String, password: Boolean): EditText = UiKit.input(act, I18n.tr(hint)).apply {
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // the field keeps the UI font; password variation would otherwise switch it to monospace
        typeface = UiKit.REGULAR
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    /** Sign in / create account dialog. firstRun = true shows SKIP FOR NOW instead of CANCEL. */
    fun showDialog(firstRun: Boolean) {
        if (!alive()) return
        val d = androidx.activity.ComponentDialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCancelable(!firstRun)
        val sv = ScrollView(act).apply { isVerticalScrollBarEnabled = false }
        val root = dialogRoot()
        sv.addView(root)
        root.addView(UiKit.title(act, label("ONE ACCOUNT FOR ALL SERVICES")))
        root.addView(UiKit.body(act, I18n.tr("The same username and password will be used for Jellyfin, Sonarr, Radarr, Prowlarr and Transmission."))
            .apply { setPadding(0, dp(6), 0, dp(14)) })

        // Segmented choice: create a new account / sign in with an existing Jellyfin user
        var createMode = true
        val modes = UiKit.row(act)
        val pills = arrayOf(UiKit.chip(act, label("CREATE ACCOUNT"), true), UiKit.chip(act, label("SIGN IN"), false))
        pills.forEachIndexed { i, p ->
            modes.addView(p, LinearLayout.LayoutParams(0, dp(40), 1f).apply { if (i == 1) marginStart = dp(8) })
        }
        // Signing in needs an account that came back with a restored backup; without one only creating is possible.
        if (UnifiedAccount.canSignIn(act)) root.addView(modes)

        val user = input("Username", false)
        val pass = input("Password", true)
        val confirm = input("Confirm password", true)
        UnifiedAccount.getUsername(act)?.takeIf { it.isNotEmpty() }?.let { user.setText(it) }
        root.addView(user)
        root.addView(pass)
        root.addView(confirm)

        val err = UiKit.caption(act, "").apply {
            setTextColor(AppTheme.danger())
            setPadding(dp(2), dp(8), dp(2), 0)
            visibility = View.GONE
        }
        root.addView(err)
        fun showError(msg: String) {
            err.text = I18n.tr(msg)
            err.visibility = View.VISIBLE
        }

        val paint = {
            pills.forEachIndexed { i, p -> UiKit.styleChip(act, p, (i == 0) == createMode) }
            confirm.visibility = if (createMode) View.VISIBLE else View.GONE
            err.visibility = View.GONE
        }
        pills[0].setOnClickListener { createMode = true; paint() }
        pills[1].setOnClickListener { createMode = false; paint() }
        paint()

        val later = UiKit.outline(act, label(if (firstRun) "SKIP FOR NOW" else "CANCEL")) {
            if (firstRun) UnifiedAccount.setFirstRunDone(act)
            d.dismiss()
        }
        val go = UiKit.primary(act, label("CONTINUE"), null)
        go.setOnClickListener {
            val u = user.text.toString().trim()
            val p = pass.text.toString()
            var problem = UnifiedAccount.validate(u, p)
            if (problem == null && createMode && p != confirm.text.toString()) problem = "Passwords do not match"
            if (problem != null) {
                showError(problem)
                return@setOnClickListener
            }
            val signIn = !createMode
            go.isEnabled = false
            later.isEnabled = false
            go.text = I18n.tr("Checking...")
            // Sign-in reads jellyfin.db and verifies a PBKDF2 hash: never on the UI thread.
            bg {
                val app = act.applicationContext
                val result = when {
                    !signIn -> null
                    !UnifiedAccount.jellyfinHasUser(app, u) -> "No account with this name was found on this phone. Choose CREATE ACCOUNT."
                    !UnifiedAccount.verifyAgainstJellyfin(app, u, p) -> "Wrong password for this account"
                    else -> null
                }
                act.runOnUiThread {
                    if (!alive()) return@runOnUiThread
                    go.isEnabled = true
                    later.isEnabled = true
                    go.text = label("CONTINUE")
                    if (result != null) {
                        showError(result)
                        return@runOnUiThread
                    }
                    UnifiedAccount.save(act, u, p)
                    UnifiedAccount.setFirstRunDone(act)
                    d.dismiss()
                    applyNow()
                }
            }
        }
        root.addView(buttons(later, go))
        d.setContentView(I18n.attach(sv))
        Widgets.applyDialogWindow(d, 0.92f)
        Widgets.safeShow(act, d)
    }

    /** The user asked for it (Settings or the Media tab): apply to every service and say how it went. */
    fun applyNow() {
        lastAutoApply = System.currentTimeMillis()
        apply(true, true)
    }

    /**
     * Pushes the account to every service on a background thread; force = also re-apply services already OK.
     * Only one apply runs at a time; a forced request that arrives meanwhile (new password) runs right after.
     */
    private fun apply(force: Boolean, announce: Boolean) {
        if (!UnifiedAccount.isConfigured(act)) {
            render()
            return
        }
        if (applyRunning) {
            if (force) {
                rerun = true
                rerunAnnounce = rerunAnnounce or announce
            }
            return
        }
        applyRunning = true
        applyForced = force
        reportedThisRun.clear()
        render()
        if (announce && alive()) {
            Toast.makeText(act, I18n.tr("Applying the account to all services..."), Toast.LENGTH_SHORT).show()
        }
        val app = act.applicationContext
        bg {
            try {
                UnifiedAccount.applyAll(app, force) { id, _, _ ->
                    act.runOnUiThread {
                        reportedThisRun.add(id)
                        render()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "unified apply: " + t.message)
            }
            act.runOnUiThread {
                applyRunning = false
                render()
                if (announce && alive()) {
                    val ok = UnifiedAccount.SERVICES.count { "ok" == UnifiedAccount.getStatus(app, it) }
                    Toast.makeText(act, F.tf("Updated in {0} of {1} services.", ok, UnifiedAccount.SERVICES.size), Toast.LENGTH_LONG).show()
                }
                if (rerun && alive()) {
                    val again = rerunAnnounce
                    rerun = false
                    rerunAnnounce = false
                    apply(true, again)
                }
            }
        }
    }

    /** The account and what every service made of it (Settings > Account & linking). */
    val block: Block get() = Block.Custom { Lines() }

    /** Redraws the lines (they read the account and the per-service results when they are composed). */
    private fun render() {
        version++
    }

    @Composable
    private fun Lines() {
        version // read: a change draws the lines again
        val note = "The same name and password open the library and every service."
        if (!UnifiedAccount.isConfigured(act)) {
            Group("One account for everything", note) {
                Inside {
                    PillButton(tr(if (UnifiedAccount.canSignIn(act)) "Sign in or create the account" else "Create the account"), { showDialog(false) },
                        Modifier.fillMaxWidth(), style = PillStyle.PRIMARY)
                }
            }
            return
        }
        val busy = applyRunning
        Group(F.tf("Signed in as {0}", UnifiedAccount.getUsername(act)), note) {
            for (id in UnifiedAccount.SERVICES) Service(id, busy)
            Inside {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(tr("Change"), { showDialog(false) }, Modifier.weight(1f), enabled = !busy)
                    PillButton(tr("Apply again"), { apply(true, true) }, Modifier.weight(1f), enabled = !busy, busy = busy)
                }
                PillButton(tr("Forget the account"), { confirmForget() }, Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.OUTLINE, enabled = !busy)
            }
        }
    }

    /** One service: whether it took the account, and what to do when it did not. */
    @Composable
    private fun Service(id: String, busy: Boolean) {
        val svc = MediaServiceManager.getInstance(act).getService(id)
        if (id != "jellyfin" && svc?.isInstalled != true) return
        val st = UnifiedAccount.getStatus(act, id)
        val now = busy && id !in reportedThisRun && (applyForced || "ok" != st)
        val (color, text) = when {
            now -> Jx.accent to "Applying…"
            "ok" == st -> Jx.ok to "Applied"
            "failed" == st -> Jx.bad to "Failed"
            else -> Jx.warn to "Waiting"
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = LocalSide.current, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr(ServiceLooks.title(id)), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(ltr(ServiceLooks.program(id)), color = Jx.muted, fontSize = 13.sp)
                val message = UnifiedAccount.getMessage(act, id)
                if (!now && "ok" != st && !message.isNullOrEmpty()) SelectionContainer {
                    Text(tr(message), color = if ("failed" == st) Jx.bad else Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Badge(tr(text), color)
        }
        // a failed sign-in can always be done by hand on the service's own web page
        if (!now && "failed" == st && svc != null) Inside { PillButton(tr("Sign in by hand"), { host.openWeb(svc) }) }
    }

    private fun confirmForget() {
        val msg = UiKit.body(act, I18n.tr("Only the copy in this app is removed. The library and the services keep the name and password they have now; the downloads open without them after the next start."))
        Widgets.dialog(act, "Forget the account?", null, msg, "Forget", AppTheme.danger(), {
            UnifiedAccount.clear(act)
            render()
            host.refreshSecurity()
        }, "CANCEL", null)
    }

    private companion object {
        const val TAG = "UnifiedAccountUi"
    }
}
