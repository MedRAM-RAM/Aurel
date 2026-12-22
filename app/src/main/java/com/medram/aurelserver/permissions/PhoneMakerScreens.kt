package com.medram.aurelserver.permissions

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** The autostart / battery screens phone makers add beside Android's own. */
object PhoneMakerScreens {
    /** Opens the maker's autostart or power screen, else Android's battery optimisation settings. */
    @JvmStatic
    fun open(a: Activity) {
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
