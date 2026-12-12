package com.medram.aurelserver

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles 'COPY PIN' action from the Aurel Server Jellyfin Password Reset system notification.
 * Copies the reset PIN to the Android system clipboard and cancels the alert notification.
 */
class CopyPinReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return

        val pin = intent.getStringExtra(EXTRA_PIN)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, PasswordResetManager.NOTIFICATION_ID)

        if (pin != null && pin.trim().isNotEmpty()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
            cm?.setPrimaryClip(ClipData.newPlainText("Jellyfin Password Reset PIN", pin.trim()))
            Toast.makeText(context, "Password Reset PIN copied: " + pin.trim(), Toast.LENGTH_LONG).show()
        }

        // Cancel the notification once copied
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager?
        nm?.cancel(notificationId)
    }

    companion object {
        const val ACTION_COPY_PIN = "com.medram.aurelserver.ACTION_COPY_PIN"
        const val EXTRA_PIN = "pin"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}
