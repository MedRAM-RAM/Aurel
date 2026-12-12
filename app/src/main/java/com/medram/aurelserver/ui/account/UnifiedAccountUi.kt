package com.medram.aurelserver.ui.account

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Log
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.settings.SettingsKit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.ui.design.Badge
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.SectionLabel
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.page.Block
import com.medram.aurelserver.ui.Widgets
import java.io.File

/**
 * One username and password for every service: the first-run flow (restore a backup, then sign in or create the
 * account, then pick optional services), the account dialog, the background apply and the "Account sync" card.
 */
class UnifiedAccountUi(private val act: Activity, private val host: Host) {

    interface Host {
        fun showOptionalServices()
        fun restoreBackup(file: File)
        fun openWeb(svc: ManagedService)
        fun refreshSecurity()
    }

    private var version by mutableIntStateOf(0)
    private var firstRunShowing = false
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
    private fun prefs() = act.getSharedPreferences("fishbowl", Context.MODE_PRIVATE)
    private fun bg(r: () -> Unit) = Thread(r, "unified-account").start()

    /** Called from onResume: first-run restore + account dialogs, then silent apply of pending services. */
    fun maybeRunFirstRunFlow() {
        try {
            if (!alive()) return
            if (!UnifiedAccount.isFirstRunDone(act) && !firstRunShowing) {
                if (UnifiedAccount.isConfigured(act)) {
                    UnifiedAccount.setFirstRunDone(act)
                    return
                }
                firstRunShowing = true
                // a fresh install: once Jellyfin is ready, ask which optional services to add
                prefs().edit().putBoolean("services_choice_pending", true).apply()
                val restorePrompted = prefs().getBoolean("first_run_restore_prompted", false)
                // Backup discovery scans storage: keep it off the UI thread.
                bg {
                    val newest = if (restorePrompted) null else runCatching {
                        BackupRestoreManager.listExistingBackups(act.applicationContext)
                    }.getOrNull().orEmpty().maxByOrNull { it.lastModified() }
                    act.runOnUiThread {
                        if (!alive()) {
                            firstRunShowing = false
                        } else if (newest != null) showRestoreDialog(newest) else showDialog(true)
                    }
                }
                return
            }
            if (!firstRunShowing && JellyfinBootstrapper.isInitialized(act) && prefs().getBoolean("services_choice_pending", false)) {
                prefs().edit().putBoolean("services_choice_pending", false).apply()
                host.showOptionalServices()
            }
            if (com.medram.aurelserver.services.AutomationPrefs.isAccountAutoSync(act) && UnifiedAccount.hasDue(act) &&
                !firstRunShowing && System.currentTimeMillis() - lastAutoApply > 45000L) {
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

    private fun showRestoreDialog(backup: File) {
        val d = androidx.activity.ComponentDialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCancelable(false)
        val root = dialogRoot()
        root.addView(UiKit.title(act, label("RESTORE A BACKUP?")))
        root.addView(UiKit.body(act, I18n.tr("A Aurel Server backup was found on this phone. Restore it to bring back your settings, accounts and library."))
            .apply { setPadding(0, dp(6), 0, dp(12)) })
        val fileBox = UiKit.inset(act)
        fileBox.addView(UiKit.mono(act, backup.name).apply { textDirection = View.TEXT_DIRECTION_LTR })
        fileBox.addView(UiKit.caption(act, DateFormat.format("yyyy-MM-dd HH:mm", backup.lastModified()).toString() +
            "  •  " + Formatter.formatShortFileSize(act, backup.length())).apply { setPadding(0, dp(4), 0, 0) })
        root.addView(fileBox)

        val skip = UiKit.outline(act, label("SKIP")) {
            prefs().edit().putBoolean("first_run_restore_prompted", true).apply()
            d.dismiss()
            showDialog(true)
        }
        val restore = UiKit.primary(act, label("RESTORE")) {
            prefs().edit().putBoolean("first_run_restore_prompted", true).apply()
            firstRunShowing = false
            d.dismiss()
            host.restoreBackup(backup)
        }
        root.addView(buttons(skip, restore))
        d.setContentView(I18n.attach(root))
        Widgets.applyDialogWindow(d, 0.92f)
        if (!Widgets.safeShow(act, d)) firstRunShowing = false
    }

    private fun input(hint: String, password: Boolean): EditText = UiKit.input(act, I18n.tr(hint)).apply {
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // the field keeps the UI font; password variation would otherwise switch it to monospace
        typeface = Typeface.DEFAULT
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    /** Sign in / create account dialog. firstRun = true shows SKIP FOR NOW instead of CANCEL. */
    fun showDialog(firstRun: Boolean) {
        if (!alive()) {
            if (firstRun) firstRunShowing = false
            return
        }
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
        root.addView(modes)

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
            firstRunShowing = false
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
                    firstRunShowing = false
                    d.dismiss()
                    applyNow()
                }
            }
        }
        root.addView(buttons(later, go))
        d.setContentView(I18n.attach(sv))
        Widgets.applyDialogWindow(d, 0.92f)
        if (!Widgets.safeShow(act, d) && firstRun) firstRunShowing = false
    }

    /** The user asked for it (Settings or the Media tab): apply to every service and say how it went. */
    fun applyNow() {
        lastAutoApply = System.currentTimeMillis()
        apply(true, true)
    }

    /** SYNC ACCOUNTS (Settings > Sync): apply the saved account, or ask for one. */
    fun syncOrAsk() {
        if (UnifiedAccount.isConfigured(act)) apply(true, true) else showDialog(false)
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
                    Toast.makeText(act, "$ok / ${UnifiedAccount.SERVICES.size} " + I18n.tr("services updated"), Toast.LENGTH_LONG).show()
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

    /** The account sync card (Settings > Sync). */
    val block: Block get() = Block.Custom { Card() }

    /** Redraws the card (it reads the account and the per-service results when it is composed). */
    private fun render() {
        version++
    }

    /**
     * Header ("Signed in as ..." + what is kept in sync), then one row per service: name and status badge
     * on one line, the error (if any) as a full-width selectable caption below. Buttons are disabled and a
     * progress line is shown while an apply runs.
     */
    @Composable
    private fun Card() {
        version // read: a change redraws the card
        val busy = applyRunning
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            SectionLabel("ACCOUNT SYNC")
            JxCard(Modifier.fillMaxWidth()) {
                if (!UnifiedAccount.isConfigured(act)) {
                    Text(tr("No unified account yet. One username and password for all services."), color = Jx.text2, fontSize = 14.sp)
                    PillButton(label("SIGN IN / CREATE") ?: "", { showDialog(false) }, Modifier.padding(top = 12.dp), style = PillStyle.PRIMARY)
                } else {
                    Signed(busy)
                }
            }
        }
    }

    @Composable
    private fun Signed(busy: Boolean) {
        Text(tr("Signed in as") + " " + UnifiedAccount.getUsername(act), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Caption(tr("This account is kept in sync for Jellyfin, Sonarr, Radarr, Prowlarr and Transmission."),
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        if (busy) {
            Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Jx.accent)
                Spacer(Modifier.width(8.dp))
                Text(tr("Syncing…"), color = Jx.accent, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
        }

        val labels = arrayOf("Jellyfin", "Sonarr", "Radarr", "Prowlarr", "Transmission")
        Column(Modifier.fillMaxWidth().clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
            for (i in 0 until minOf(labels.size, UnifiedAccount.SERVICES.size)) {
                val id = UnifiedAccount.SERVICES[i]
                val st = UnifiedAccount.getStatus(act, id)
                val msg = UnifiedAccount.getMessage(act, id)
                val syncingRow = busy && id !in reportedThisRun && (applyForced || "ok" != st)
                val (color, text) = when {
                    syncingRow -> Jx.accent to tr("Syncing…")
                    "ok" == st -> Jx.ok to tr("Applied")
                    "failed" == st -> Jx.bad to tr("Failed")
                    else -> Jx.warn to tr("Pending")
                }
                if (i > 0) JxDivider(Modifier.padding(vertical = 6.dp))
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(labels[i], color = Jx.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        modifier = Modifier.weight(1f))
                    Badge(text, color)
                }
                if (!syncingRow && !msg.isNullOrEmpty() && "ok" != st) {
                    SelectionContainer {
                        Text(tr(msg), color = if ("failed" == st) Jx.bad else Jx.muted, fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
                    }
                }
                // A failed sign-in can always be done by hand in the service's own web page.
                if (!syncingRow && "failed" == st) {
                    PillButton(label("OPEN WEB TO SIGN IN") ?: "", {
                        val svc = MediaServiceManager.getInstance(act).getService(id)
                        if (svc != null) host.openWeb(svc)
                        else Toast.makeText(act, I18n.tr("Service not installed"), Toast.LENGTH_SHORT).show()
                    }, Modifier.padding(top = 4.dp), compact = true)
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(label("CHANGE") ?: "", { showDialog(false) }, Modifier.weight(1f), style = PillStyle.PRIMARY, enabled = !busy)
            PillButton(if (busy) tr("Syncing…") else label("APPLY NOW") ?: "", { apply(true, true) }, Modifier.weight(1f),
                style = PillStyle.OUTLINE, enabled = !busy)
            PillButton(label("FORGET") ?: "", { confirmForget() }, Modifier.weight(1f), style = PillStyle.DANGER, enabled = !busy)
        }
    }

    private fun confirmForget() {
        val msg = UiKit.body(act, I18n.tr("Only the copy stored in this app is removed. Sonarr, Radarr, Prowlarr and Jellyfin keep their current login; Transmission stops requiring a login the next time it starts."))
        Widgets.dialog(act, I18n.tr("Forget the saved account?"), null, msg, "FORGET", AppTheme.danger(), {
            UnifiedAccount.clear(act)
            render()
            host.refreshSecurity()
        }, "CANCEL", null)
    }

    private companion object {
        const val TAG = "UnifiedAccountUi"
    }
}
