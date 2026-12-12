package com.medram.aurelserver.settings

import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.security.JellyarrSecurityManager
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel
import com.medram.aurelserver.ui.Widgets

/** Settings > Security & Identity: the Jellyfin accounts in jellyfin.db, with set and reset password. */
class SecuritySettings(private val kit: SettingsKit, private val host: Host) {
    interface Host {
        /** The unified account got a new password: push it to every service. */
        fun applyUnifiedAccount()
        fun refreshHomeAccounts()
    }

    private val act = kit.act
    private var users: LinearLayout? = null

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val content = UiKit.column(act)
        // the unified account and its sync status live in the Media tab
        content.addView(UiKit.caption(act, I18n.tr("Account sync (one username and password for all services) is in Settings > Sync."))
            .apply { setPadding(0, 0, 0, dp(12)) })

        val hdr = UiKit.row(act)
        hdr.setPadding(0, dp(2), 0, dp(8))
        hdr.addView(kit.sectionHeader("JELLYFIN ACCOUNTS").apply { setPaddingRelative(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(UiKit.text(act, buttonLabel("REFRESH"), 12.5f, AppTheme.accent(), UiKit.BOLD).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            background = UiKit.rowRipple(act)
            setOnClickListener { refresh() }
        })
        content.addView(hdr)
        users = UiKit.column(act).also { content.addView(it) }
        refresh()

        return Widgets.card(act, content)
    }

    private fun isUnified(username: String?): Boolean {
        if (username == null || !UnifiedAccount.isConfigured(act)) return false
        val u = UnifiedAccount.getUsername(act)
        return u != null && u.trim().equals(username.trim(), ignoreCase = true)
    }

    fun refresh() {
        if (users == null) return
        kit.runBg {
            val list = try {
                JellyarrSecurityManager.getRegisteredUsers(act) ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
            kit.ui {
                val box = users ?: return@ui
                if (!kit.isUiAlive) return@ui
                box.removeAllViews()
                if (list.isEmpty()) {
                    box.addView(UiKit.caption(act, "No Jellyfin users configured in jellyfin.db yet. Complete onboarding in Jellyfin Web client.")
                        .apply { setPadding(0, dp(4), 0, dp(4)) })
                    return@ui
                }
                list.forEach { box.addView(userRow(it)) }
            }
        }
    }

    private fun userRow(u: JellyarrSecurityManager.JellyfinUserRecord): View {
        val row = UiKit.inset(act)
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        row.addView(UiKit.singleLine(UiKit.subtitle(act, u.username)).apply { typeface = UiKit.BOLD })

        val badges = UiKit.row(act)
        badges.setPadding(0, dp(6), 0, 0)
        fun badge(label: String, color: Int, gap: Boolean) =
            badges.addView(UiKit.badge(act, I18n.tr(label), color), LinearLayout.LayoutParams(-2, -2).apply { if (gap) marginEnd = dp(6) })
        if (u.isAdmin) badge("ADMIN", AppTheme.accent(), true)
        if (isUnified(u.username)) badge("Unified account", AppTheme.accent(), true)
        val hasPass = u.hasPassword
        badge(if (hasPass) "PASSWORD SET" else "NO PASSWORD", if (hasPass) AppTheme.success() else AppTheme.warning(), false)
        row.addView(UiKit.chipScroller(act, badges))

        val set = UiKit.outline(act, buttonLabel("SET PASSWORD")) { showSetPassword(u.username) }
        val reset = UiKit.danger(act, buttonLabel("RESET TO BLANK")) { showResetPassword(u.username) }
        set.textSize = 12.5f
        reset.textSize = 12.5f
        row.addView(UiKit.buttonRow(act, set, reset))
        return row
    }

    private fun showSetPassword(username: String) {
        val unified = isUnified(username)
        val content = UiKit.column(act)
        content.addView(UiKit.body(act, "Enter the new password for '$username'. It will be securely hashed with PBKDF2-SHA512 directly into jellyfin.db.")
            .apply { setPadding(0, 0, 0, dp(12)) })
        if (unified) {
            content.addView(UiKit.caption(act, I18n.tr("This is the unified account: the new password is also applied to Sonarr, Radarr, Prowlarr and Transmission.")).apply {
                setTextColor(AppTheme.accent())
                setPadding(0, 0, 0, dp(12))
            })
        }
        val input = UiKit.input(act, "Enter new password")
        // visible while typing (no confirm field) but never learned by the keyboard
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        input.typeface = Typeface.MONOSPACE
        content.addView(input)

        Widgets.dialog(act, "Set Password", "User: $username", content, "SAVE PASSWORD", AppTheme.accent(), {
            val pass = input.text?.toString()?.trim().orEmpty()
            if (pass.isEmpty()) {
                kit.toast(I18n.tr("Password cannot be empty. Use 'RESET TO BLANK' if you want no password."))
                return@dialog
            }
            val unifiedName = if (unified) UnifiedAccount.getUsername(act) else null
            if (unified) {
                // the same password goes to every service, so it must pass their rules first
                val problem = UnifiedAccount.validate(unifiedName, pass)
                if (problem != null) {
                    kit.toast(I18n.tr(problem))
                    return@dialog
                }
            }
            val app = act.applicationContext
            kit.runBg {
                val ok = runCatching { JellyarrSecurityManager.setPassword(app, username, pass) }.getOrDefault(false)
                kit.ui {
                    if (ok && unified) {
                        UnifiedAccount.save(app, unifiedName, pass)
                        host.applyUnifiedAccount()
                    }
                    if (!kit.isUiAlive) return@ui
                    if (ok) {
                        kit.toast(I18n.tr("Password for '$username' saved successfully."))
                        refresh()
                        host.refreshHomeAccounts()
                    } else {
                        kit.toast(I18n.tr("Failed to save password. Is database locked?"))
                    }
                }
            }
        }, "CANCEL", null)
    }

    private fun showResetPassword(username: String) {
        val content = UiKit.column(act)
        content.addView(UiKit.body(act, "Are you sure you want to clear the password for '$username'?\n\nThis writes directly into jellyfin.db. You will immediately be able to log in by leaving the password field blank."))
        if (isUnified(username)) {
            content.addView(UiKit.caption(act, I18n.tr("This user is the unified account. Sonarr, Radarr, Prowlarr and Transmission keep the saved password; use Set Password to sync every service again.")).apply {
                setTextColor(AppTheme.warning())
                setPadding(0, dp(10), 0, 0)
            })
        }
        Widgets.dialog(act, "Reset Password to Blank?", "User: $username", content, "RESET TO BLANK", AppTheme.danger(), {
            val app = act.applicationContext
            kit.runBg {
                val ok = runCatching { JellyarrSecurityManager.resetPasswordToBlank(app, username) }.getOrDefault(false)
                kit.ui {
                    if (!kit.isUiAlive) return@ui
                    if (ok) {
                        kit.toast(I18n.tr("Password for '$username' reset to blank."))
                        refresh()
                        host.refreshHomeAccounts()
                    } else {
                        kit.toast(I18n.tr("Could not reset password. Is database locked?"))
                    }
                }
            }
        }, "CANCEL", null)
    }
}
