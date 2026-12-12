package com.medram.aurelserver.settings

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinStorageActivity
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.ui.Widgets

/**
 * Settings > Permissions & Background Survival: storage, battery optimisation, notifications and the phone
 * maker's autostart screen, each with its state, plus a button that asks for the next missing one.
 */
class PermissionsSettings(private val kit: SettingsKit, private val requestBatteryExemption: Runnable) {
    private val act = kit.act

    private class Item(val badge: TextView, val action: TextView)

    private var storage: Item? = null
    private var battery: Item? = null
    private var notif: Item? = null
    private var grantAll: Button? = null

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val card = UiKit.column(act)
        card.addView(UiKit.text(act, "Verify critical Android permissions for uninterrupted streaming and multitasking survival.",
            12f, AppTheme.textSecondary(), null).apply { setPadding(0, 0, 0, dp(10)) })

        grantAll = Widgets.button(act, "GRANT ALL PERMISSIONS", AppTheme.accent(), AppTheme.onAccent()).apply {
            textSize = 10.5f
            setOnClickListener { AppPermissionManager.grantNextUngrantedPermission(act) }
        }.also { card.addView(it, LinearLayout.LayoutParams(-1, dp(36)).apply { bottomMargin = dp(12) }) }

        storage = item(card, "All Files & Media Storage",
            "Grants Jellyfin read access to movies, music, and shows on internal and external drives.") {
            if (AppPermissionManager.isStorageGranted(act)) kit.toast(I18n.tr("Storage access is already granted."), false)
            else AppPermissionManager.requestStorage(act)
        }
        card.addView(Widgets.outlineButton(act, "CONFIGURE MEDIA DRIVES & STORAGE", AppTheme.accent(), AppTheme.accent()).apply {
            textSize = 9.5f
            setOnClickListener { act.startActivity(Intent(act, JellyfinStorageActivity::class.java)) }
        }, LinearLayout.LayoutParams(-1, dp(32)).apply {
            topMargin = dp(6)
            bottomMargin = dp(4)
        })
        card.addView(kit.divider())

        battery = item(card, "Battery Optimization Exemption",
            "Prevents Android OS from pausing or terminating background playback services.") {
            if (AppPermissionManager.isBatteryOptimizationExempted(act)) kit.toast(I18n.tr("Battery optimization exemption is already active."), false)
            else requestBatteryExemption.run()
        }
        card.addView(kit.divider())

        notif = item(card, "Foreground Service Notifications",
            "Maintains persistent media server notification to protect background execution.") {
            if (AppPermissionManager.isNotificationGranted(act)) kit.toast(I18n.tr("Notification permission is already granted."), false)
            else AppPermissionManager.requestNotification(act)
        }
        card.addView(kit.divider())

        val oem = item(card, "Background Survival & Auto-Start",
            "Configure system battery management, autostart, and background execution to ensure 24/7 media streaming.") { openOemBatteryOptimization(act) }
        oem.badge.text = "CONFIGURE"
        oem.badge.setTextColor(AppTheme.warning())
        oem.badge.background = Widgets.rounded(act, AppTheme.warningContainer(), dp(8))
        oem.action.text = "Tap to open system power & autostart manager"
        oem.action.setTextColor(AppTheme.warning())

        refresh()
        return Widgets.card(act, card)
    }

    private fun item(card: LinearLayout, name: String, desc: String, onClick: () -> Unit): Item {
        val row = UiKit.row(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val col = UiKit.column(act)
        col.addView(UiKit.text(act, name, 13f, AppTheme.text(), UiKit.BOLD))
        col.addView(UiKit.text(act, desc, 11f, AppTheme.textSecondary(), null).apply { setPadding(0, dp(2), 0, dp(2)) })
        val action = UiKit.text(act, "", 11f, AppTheme.textSecondary(), null).also { col.addView(it) }
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        val badge = UiKit.text(act, "", 11f, AppTheme.text(), UiKit.BOLD).apply { setPadding(dp(10), dp(4), dp(10), dp(4)) }
        row.addView(badge, LinearLayout.LayoutParams(-2, -2))
        card.addView(row, LinearLayout.LayoutParams(-1, -2))
        return Item(badge, action)
    }

    /** Redraws every state from what Android reports now. */
    fun refresh() {
        val s = AppPermissionManager.getStatus(act)
        paint(storage, s.storageGranted, "GRANTED", AppTheme.danger(), "Storage access granted", "Tap to grant storage access")
        paint(battery, s.batteryExempted, "EXEMPT", AppTheme.warning(), "Unrestricted background execution", "Tap to disable battery restrictions")
        paint(notif, s.notificationGranted, "GRANTED", AppTheme.danger(), "Foreground notifications active", "Tap to enable notifications")
        paintGrantAll(act, grantAll, s)
    }

    private fun paint(item: Item?, ok: Boolean, okLabel: String, badColor: Int, okText: String, badText: String) {
        item ?: return
        paintBadge(act, item.badge, ok, okLabel, badColor, 8)
        item.action.text = if (ok) okText else badText
        item.action.setTextColor(if (ok) AppTheme.success() else badColor)
    }

    companion object {
        /** A GRANTED / REQUIRED style badge (also used by the first-run setup screen). */
        @JvmStatic
        fun paintBadge(c: Activity, badge: TextView?, ok: Boolean, okLabel: String, badColor: Int, radiusDp: Int) {
            badge ?: return
            val color = if (ok) AppTheme.success() else badColor
            badge.text = if (ok) okLabel else "REQUIRED"
            badge.setTextColor(color)
            badge.background = Widgets.roundedBordered(c, Widgets.withAlpha(color, 45), Widgets.withAlpha(color, 120),
                UiKit.dp(c, 1f), UiKit.dp(c, radiusDp.toFloat()))
        }

        /** The "grant all" button: names the next missing permission, or shows that all are granted. */
        @JvmStatic
        fun paintGrantAll(c: Activity, btn: Button?, s: AppPermissionManager.PermissionStatus) {
            btn ?: return
            val r = UiKit.dp(c, 10f)
            val one = UiKit.dp(c, 1f)
            btn.visibility = View.VISIBLE
            btn.isEnabled = !s.allEssentialGranted
            if (s.allEssentialGranted) {
                btn.text = "ALL PERMISSIONS GRANTED ✓"
                btn.background = Widgets.roundedBordered(c, AppTheme.successContainer(), AppTheme.success(), one, r)
                btn.setTextColor(AppTheme.success())
            } else {
                btn.text = when {
                    !s.storageGranted -> "GRANT STORAGE ACCESS"
                    !s.notificationGranted -> "GRANT FOREGROUND NOTIFICATIONS"
                    else -> "DISABLE BATTERY RESTRICTIONS"
                }
                btn.background = Widgets.roundedBordered(c, AppTheme.accent(), Widgets.withAlpha(AppTheme.onAccent(), 45), one, r)
                btn.setTextColor(AppTheme.onAccent())
            }
        }

        /** Opens the phone maker's autostart / power screen, else Android's battery optimisation settings. */
        @JvmStatic
        fun openOemBatteryOptimization(a: Activity) {
            val pkg = a.packageName
            fun comp(p: String, cls: String) = Intent().setComponent(ComponentName(p, cls))
            val intents = listOf(
                // Vivo / iQOO / OriginOS
                comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
                comp("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingActivity"),
                comp("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
                comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity").putExtra("packagename", pkg),
                // Xiaomi MIUI / HyperOS
                comp("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                comp("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
                // Samsung
                comp("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                comp("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                // Oppo / Realme / OnePlus
                comp("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                comp("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                comp("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
                comp("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                // Huawei / Honor
                comp("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                comp("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                // Transsion / Infinix / Tecno
                comp("com.transsion.phonemaster", "com.transsion.phonemaster.AutoStartActivity"),
                // standard Android screens
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$pkg")),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$pkg")),
            )
            for (i in intents) {
                try {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    a.startActivity(i)
                    return
                } catch (_: Throwable) {
                }
            }
        }
    }
}
