package com.jellyarr.app.ui.account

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
import com.jellyarr.app.AppTheme
import com.jellyarr.app.BackupRestoreManager
import com.jellyarr.app.I18n
import com.jellyarr.app.JellyfinBootstrapper
import com.jellyarr.app.UiKit
import com.jellyarr.app.UnifiedAccount
import com.jellyarr.app.model.ManagedService
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.settings.SettingsKit
import com.jellyarr.app.ui.Widgets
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

    private var body: LinearLayout? = null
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
            if (UnifiedAccount.hasDue(act) && !firstRunShowing && System.currentTimeMillis() - lastAutoApply > 45000L) {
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
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCancelable(false)
        val root = dialogRoot()
        root.addView(UiKit.title(act, label("RESTORE A BACKUP?")))
        root.addView(UiKit.body(act, I18n.tr("A Jellyarr backup was found on this phone. Restore it to bring back your settings, accounts and library."))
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
        val d = Dialog(act)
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

    /** SYNC ACCOUNTS in the Media tab: apply the saved account, or ask for one. */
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

    /** The account sync card in the Media tab (hidden until SYNC ACCOUNTS is tapped). */
    fun buildCard(): View {
        val card = UiKit.column(act).apply { setPadding(0, 0, 0, dp(16)) }
        card.addView(UiKit.text(act, "ACCOUNT SYNC", 11f, AppTheme.textMuted(), UiKit.BOLD).apply {
            letterSpacing = 0.08f
            setPadding(0, dp(2), 0, dp(10))
        })
        body = UiKit.column(act).also { card.addView(it) }
        render()
        return card
    }

    /**
     * Header ("Signed in as ..." + what is kept in sync), then one row per service: name and status badge
     * on one line, the error (if any) as a full-width selectable caption below. Buttons are disabled and a
     * progress line is shown while an apply runs.
     */
    private fun render() {
        val body = body ?: return
        body.removeAllViews()
        val busy = applyRunning
        if (!UnifiedAccount.isConfigured(act)) {
            body.addView(UiKit.body(act, I18n.tr("No unified account yet. One username and password for all services.")))
            body.addView(UiKit.buttonRow(act, UiKit.primary(act, label("SIGN IN / CREATE")) { showDialog(false) }))
            return
        }
        body.addView(UiKit.subtitle(act, I18n.tr("Signed in as") + " " + UnifiedAccount.getUsername(act)).apply { typeface = UiKit.BOLD })
        body.addView(UiKit.caption(act, I18n.tr("This account is kept in sync for Jellyfin, Sonarr, Radarr, Prowlarr and Transmission."))
            .apply { setPadding(0, dp(4), 0, dp(10)) })

        if (busy) {
            val prog = UiKit.row(act).apply { setPadding(0, 0, 0, dp(10)) }
            prog.addView(ProgressBar(act).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(AppTheme.accent())
            }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
            prog.addView(UiKit.text(act, I18n.tr("Syncing…"), 12.5f, AppTheme.accent(), UiKit.MEDIUM))
            body.addView(prog)
        }

        val list = UiKit.inset(act)
        val labels = arrayOf("Jellyfin", "Sonarr", "Radarr", "Prowlarr", "Transmission")
        for (i in 0 until minOf(labels.size, UnifiedAccount.SERVICES.size)) {
            val id = UnifiedAccount.SERVICES[i]
            val st = UnifiedAccount.getStatus(act, id)
            val msg = UnifiedAccount.getMessage(act, id)
            val syncingRow = busy && id !in reportedThisRun && (applyForced || "ok" != st)
            val (color, text) = when {
                syncingRow -> AppTheme.accent() to I18n.tr("Syncing…")
                "ok" == st -> AppTheme.success() to I18n.tr("Applied")
                "failed" == st -> AppTheme.danger() to I18n.tr("Failed")
                else -> AppTheme.warning() to I18n.tr("Pending")
            }
            if (i > 0) {
                val div = UiKit.divider(act)
                (div.layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(6); bottomMargin = dp(6) }
                list.addView(div)
            }
            val r = UiKit.row(act).apply { setPadding(0, dp(2), 0, dp(2)) }
            r.addView(UiKit.singleLine(UiKit.subtitle(act, labels[i])), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(UiKit.badge(act, text, color))
            list.addView(r)

            if (!syncingRow && !msg.isNullOrEmpty() && "ok" != st) {
                list.addView(UiKit.caption(act, I18n.tr(msg)).apply {
                    setTextColor(if ("failed" == st) AppTheme.danger() else AppTheme.textMuted())
                    setTextIsSelectable(true)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(4), 0, dp(2))
                }, LinearLayout.LayoutParams(-1, -2))
            }
            // A failed sign-in can always be done by hand in the service's own web page.
            if (!syncingRow && "failed" == st) {
                val web = UiKit.tonal(act, label("OPEN WEB TO SIGN IN")) {
                    val svc = MediaServiceManager.getInstance(act).getService(id)
                    if (svc != null) host.openWeb(svc)
                    else Toast.makeText(act, I18n.tr("Service not installed"), Toast.LENGTH_SHORT).show()
                }
                web.textSize = 12.5f
                list.addView(web, LinearLayout.LayoutParams(-2, dp(36)).apply { topMargin = dp(4) })
            }
        }
        body.addView(list)

        val edit = UiKit.primary(act, label("CHANGE")) { showDialog(false) }
        val apply = UiKit.outline(act, if (busy) I18n.tr("Syncing…") else label("APPLY NOW")) { apply(true, true) }
        val forget = UiKit.danger(act, label("FORGET")) { confirmForget() }
        for (b in arrayOf<Button>(edit, apply, forget)) {
            b.isEnabled = !busy
            b.alpha = if (busy) 0.5f else 1f
        }
        body.addView(UiKit.buttonRow(act, edit, apply, forget))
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
