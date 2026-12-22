package com.medram.aurelserver.gateway

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ui.F
import com.termux.R
import org.json.JSONObject

/**
 * A player on the home network that shows a sign-in number asks for it here too: the owner gets a notification and lets it in
 * with two taps, instead of pointing the camera at the TV. Nothing is approved by itself: the notification opens the same
 * page as a scanned code, where the owner compares the number and chooses who watches there.
 */
internal object SignInAsk {
    private const val CHANNEL = "player_sign_in"
    private const val ID = 7097
    /** A number is worthless after some minutes. */
    private const val LASTS_MS = 5 * 60_000L

    data class Ask(val code: String, val device: String)

    /** Null for anything but a six-digit number and a readable device name: the text comes from anybody on the network. */
    fun parse(body: String): Ask? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val code = o.optString("code").takeIf { it.matches(Regex("[0-9]{6}")) } ?: return null
        val device = o.optString("device").filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim().take(40)
        return Ask(code, device.ifEmpty { "Aurel Player" })
    }

    private var last = ""
    private var lastAt = 0L

    /** True when the owner sees it. The same number is not announced twice, and others at most every few seconds. */
    @Synchronized
    fun show(ctx: Context, body: String): Boolean {
        val ask = parse(body) ?: return false
        val now = SystemClock.elapsedRealtime()
        if (ask.code == last && now - lastAt < LASTS_MS) return true
        if (lastAt > 0 && now - lastAt < 4_000) return false
        val nm = ContextCompat.getSystemService(ctx, NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        I18n.init(ctx)
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, I18n.tr("Players that want to sign in"), NotificationManager.IMPORTANCE_HIGH))
            Notification.Builder(ctx, CHANNEL).setTimeoutAfter(LASTS_MS)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_SOUND)
        }
        val open = Intent(ctx, PairCodeActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("aurel://pair/${ask.code}?server=" + GatewayInfo.publicInfo()?.optString("Id").orEmpty())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        nm.notify(
            ID,
            b.setSmallIcon(R.drawable.ic_tv).setContentTitle(F.tf("{0} wants to sign in", ask.device))
                .setContentText(F.tf("Number {0}. Allow it only if your player shows this number.", ask.code.take(3) + " " + ask.code.drop(3)))
                .setCategory(Notification.CATEGORY_CALL).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .build(),
        )
        last = ask.code
        lastAt = now
        return NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }

    fun clear(ctx: Context) = ContextCompat.getSystemService(ctx, NotificationManager::class.java)?.cancel(ID)
}
