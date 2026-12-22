package com.medram.aurelserver.settings

import android.text.InputType
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.security.AurelSecurityManager
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/**
 * Settings > Account & linking: the one account of every service ([accountLines]), the people who can watch, and the
 * links between the services with their live result.
 */
class AccountSettings(private val kit: SettingsKit, private val accountLines: @Composable ColumnScope.() -> Unit, private val host: Host) {
    interface Host {
        /** The unified account got a new password: push it to every service. */
        fun applyUnifiedAccount()
        fun refreshHomeAccounts()
        /** The services were linked: whoever shows them reads them again. */
        fun onLinked()
    }

    private val act = kit.act
    private val mgr get() = MediaServiceManager.getInstance(act)

    private var users by mutableStateOf<List<AurelSecurityManager.JellyfinUserRecord>?>(null)
    private var linking by mutableStateOf(false)
    private var result by mutableStateOf<Pair<Boolean, String>?>(null)
    private val steps = mutableStateListOf<String>()
    private var built = false

    fun build(): View {
        built = true
        refresh()
        return kit.pages(SettingsPages.ACCOUNT,
            "Account" to { LinesPage(act) { accountLines(); People() }.build() },
            "Linking" to { LinesPage(act) { Linking() }.build() },
        )
    }

    /** Reads the library's users again. */
    fun refresh() {
        if (!built) return
        kit.runBg {
            val list = runCatching { AurelSecurityManager.getRegisteredUsers(act) }.getOrDefault(emptyList())
            kit.ui { users = list }
        }
    }

    // ---- people ---------------------------------------------------------------------------------

    @Composable
    private fun People() {
        val list = users
        Group("People who can watch", "Each person signs in to the library with their own name and password.") {
            when {
                list == null -> Inside { Text(tr("Loading…"), color = Jx.muted, fontSize = 14.sp) }
                list.isEmpty() -> Inside { Text(tr("Nobody yet. Create the account above first."), color = Jx.muted, fontSize = 14.sp) }
                else -> for (u in list) {
                    OpenLine(u.username, F.joinDot(if (u.isAdmin) tr("Administrator") else null,
                        tr(if (u.hasPassword) "Has a password" else "No password")), R.drawable.ic_key) { openUser(u) }
                }
            }
        }
    }

    private fun openUser(u: AurelSecurityManager.JellyfinUserRecord) {
        val items = listOf("Set a new password") + if (u.hasPassword) listOf("Remove the password") else emptyList()
        val d = ThemedAlert(act).setTitle(u.username)
            .setItems(items.map { I18n.tr(it) }.toTypedArray()) { _, i -> if (i == 0) askPassword(u.username) else askRemove(u.username) }
            .setNegativeButton(I18n.tr("Cancel"), null)
        kit.safeShow(d.create())
    }

    private fun isUnified(username: String): Boolean = UnifiedAccount.isConfigured(act) &&
        UnifiedAccount.getUsername(act)?.trim().equals(username.trim(), ignoreCase = true)

    private fun askPassword(username: String) {
        val unified = isUnified(username)
        val content = UiKit.column(act)
        if (unified) {
            content.addView(UiKit.body(act, I18n.tr("This is the account of every service: the new password is applied to all of them."))
                .apply { setPadding(0, 0, 0, kit.dp(12)) })
        }
        val input = UiKit.input(act, I18n.tr("New password"))
        // visible while typing (there is no second field) but never learned by the keyboard
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        input.typeface = UiKit.REGULAR
        content.addView(input)
        Widgets.dialog(act, I18n.tr("Set a new password"), username, content, I18n.tr("Save"), 0, {
            val pass = input.text?.toString()?.trim().orEmpty()
            // the same password goes to every service, so it must pass their rules first
            val problem = if (pass.isEmpty()) "Type a password first." else if (unified) UnifiedAccount.validate(UnifiedAccount.getUsername(act), pass) else null
            if (problem != null) kit.toast(I18n.tr(problem)) else savePassword(username, pass, unified)
        }, I18n.tr("Cancel"), null)
    }

    private fun savePassword(username: String, pass: String, unified: Boolean) {
        val app = act.applicationContext
        val name = if (unified) UnifiedAccount.getUsername(app) else null
        kit.runBg {
            val ok = runCatching { AurelSecurityManager.setPassword(app, username, pass) }.getOrDefault(false)
            kit.ui {
                if (ok && unified) {
                    UnifiedAccount.save(app, name, pass)
                    host.applyUnifiedAccount()
                }
                changed(ok, "The new password is saved.")
            }
        }
    }

    private fun askRemove(username: String) {
        val text = I18n.tr("Anyone on your Wi-Fi can then sign in as this person without a password.") +
            if (isUnified(username)) "\n\n" + I18n.tr("The other services keep the saved password.") else ""
        Widgets.dialog(act, I18n.tr("Remove the password?"), username, UiKit.body(act, text), I18n.tr("Remove"), AppTheme.danger(), {
            val app = act.applicationContext
            kit.runBg {
                val ok = runCatching { AurelSecurityManager.resetPasswordToBlank(app, username) }.getOrDefault(false)
                kit.ui { changed(ok, "The password is removed.") }
            }
        }, I18n.tr("Cancel"), null)
    }

    private fun changed(ok: Boolean, done: String) {
        if (!kit.isUiAlive) return
        kit.toast(I18n.tr(if (ok) done else "Nothing was changed: the library is busy. Try again in a moment."))
        if (!ok) return
        refresh()
        host.refreshHomeAccounts()
    }

    // ---- linking --------------------------------------------------------------------------------

    /** Screenshot tests: show a finished run without starting one. */
    internal fun preview(log: List<String>, ok: Boolean, message: String) {
        steps.clear()
        steps.addAll(log)
        result = ok to message
    }

    private fun link() {
        if (linking) return
        linking = true
        result = null
        steps.clear()
        mgr.autoWireStack({ ok, message ->
            linking = false
            result = ok to message
            host.onLinked()
        }, { line -> steps.add(line) })
    }

    @Composable
    private fun Linking() {
        val installed = listOf("radarr", "sonarr", "transmission", "prowlarr").mapNotNull { id ->
            runCatching { mgr.getService(id) }.getOrNull()?.takeIf { it.isInstalled }
        }
        Group("Link the services", "Only services that are on take part. The setup and new installs do this by themselves.") {
            Inside {
                Text(tr("They share the same folders, search sites and sign-in, so a title you ask for ends up in the library."),
                    color = Jx.text2, fontSize = 14.sp)
            }
            if (installed.isEmpty()) Inside { Text(tr("No other service is installed."), color = Jx.muted, fontSize = 14.sp) }
            for (svc in installed) SpecLine(ServiceLooks.title(svc.id), if (svc.isRunning) "On" else "Off", plain = true)
            Inside {
                PillButton(tr(if (linking) "Linking…" else "Link now"), { link() }, Modifier.fillMaxWidth(), style = PillStyle.PRIMARY,
                    icon = R.drawable.ic_sync, enabled = !linking && installed.isNotEmpty(), busy = linking)
            }
            result?.let { (ok, message) ->
                ResultLine(if (ok) "The services are linked" else "Some links are missing",
                    if (ok) "" else message, ok)
            }
            if (steps.isNotEmpty()) Steps()
        }
        Group("By itself") {
            var links by remember { mutableStateOf(AutomationPrefs.isStackAutoSync(act)) }
            var account by remember { mutableStateOf(AutomationPrefs.isAccountAutoSync(act)) }
            SwitchLine("Link again when a service starts or stops", "In the background, without asking.", links) {
                links = it
                AutomationPrefs.setStackAutoSync(act, it)
            }
            SwitchLine("Sign services in with the account", "A service that is not signed in yet gets the account by itself.", account) {
                account = it
                AutomationPrefs.setAccountAutoSync(act, it)
            }
        }
    }

    /** What was done, line by line: the services' own English messages, folded away and kept left to right. */
    @Composable
    private fun Steps() {
        FigureLine("Technical details", null, steps.size.toString()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        for (l in steps) Text(l, color = when {
                            l.startsWith("✓") -> Jx.ok
                            l.startsWith("✗") -> Jx.bad
                            else -> Jx.text2
                        }, fontSize = 13.sp, fontWeight = FontWeight.Normal, modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
            }
        }
    }

    companion object {
        fun summary(c: android.content.Context): String =
            if (UnifiedAccount.isConfigured(c)) F.tf("Signed in as {0}", UnifiedAccount.getUsername(c)) else F.tr("No account yet")
    }
}
