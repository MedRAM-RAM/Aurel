package com.medram.aurelserver.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.medram.aurelserver.MediaStorageManager

/**
 * Kotlin permission manager providing status checks and unified grant sequencing
 * for Setup and Settings screens.
 */
object AppPermissionManager {

    data class PermissionStatus(
        val storageGranted: Boolean,
        val notificationGranted: Boolean,
        val batteryExempted: Boolean,
        val allEssentialGranted: Boolean
    )

    @JvmStatic
    fun getStatus(context: Context): PermissionStatus {
        val s = isStorageGranted(context)
        val n = isNotificationGranted(context)
        val b = isBatteryOptimizationExempted(context)
        return PermissionStatus(
            storageGranted = s,
            notificationGranted = n,
            batteryExempted = b,
            allEssentialGranted = s && n && b
        )
    }

    @JvmStatic
    fun isStorageGranted(context: Context): Boolean =
        // Reading videos (READ_MEDIA_*) is not enough: the services create and move files in the media folders.
        MediaStorageManager.getInstance(context).hasStoragePermission()

    @JvmStatic
    fun isNotificationGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    @JvmStatic
    fun isBatteryOptimizationExempted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            return pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        }
        return true
    }

    @JvmStatic
    fun requestStorage(activity: Activity) {
        MediaStorageManager.getInstance(activity).requestStoragePermission(activity)
    }

    @JvmStatic
    fun requestNotification(activity: Activity) {
        val prefs = activity.getSharedPreferences("aurel_permissions", Context.MODE_PRIVATE)
        // Android shows its dialog at most twice; once it was asked before and the answer was no, the only way left is
        // the app's notification settings.
        val askedBefore = prefs.getBoolean("notification_asked", false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedBefore) {
            prefs.edit().putBoolean("notification_asked", true).apply()
            notificationAskedAt = SystemClock.elapsedRealtime()
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATION)
        } else {
            openNotificationSettings(activity)
        }
    }

    /** Android was asked before. It shows its dialog twice at most, so the setup does not ask again by itself. */
    fun wasNotificationAsked(c: Context): Boolean =
        c.getSharedPreferences("aurel_permissions", Context.MODE_PRIVATE).getBoolean("notification_asked", false)

    const val REQUEST_NOTIFICATION = 101
    private var notificationAskedAt = 0L

    /** Android can answer "no" for this app without showing its dialog: then nothing happened on screen, so open the settings. */
    fun onNotificationAnswer(activity: Activity, granted: Boolean) {
        if (!granted && SystemClock.elapsedRealtime() - notificationAskedAt < 600) openNotificationSettings(activity)
    }

    private fun openNotificationSettings(activity: Activity) {
        val intent = Intent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent.action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        } else {
            intent.action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            intent.data = Uri.parse("package:" + activity.packageName)
        }
        try {
            activity.startActivity(intent)
        } catch (_: Throwable) {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private val CLOSES_APPS = listOf("xiaomi", "redmi", "poco", "vivo", "iqoo", "oppo", "realme", "oneplus", "huawei", "honor",
        "samsung", "infinix", "tecno", "itel", "meizu", "asus", "lenovo")

    /** Makers whose own power manager closes background apps whatever Android's battery setting says. */
    fun needsAutostart(manufacturer: String = Build.MANUFACTURER.orEmpty(), brand: String = Build.BRAND.orEmpty()): Boolean =
        CLOSES_APPS.any { manufacturer.contains(it, ignoreCase = true) || brand.contains(it, ignoreCase = true) }

    @JvmStatic
    fun requestBatteryOptimizationExemption(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:" + activity.packageName)
                }
                activity.startActivity(intent)
            } catch (_: Throwable) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Throwable) {
                    activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }
    }
}
