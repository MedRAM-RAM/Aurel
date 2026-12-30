package com.medram.aurelserver.ui.home

import com.medram.aurelserver.services.Ports
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.medram.aurelserver.ui.F
import android.view.View
import com.medram.aurelserver.PasswordResetManager
import com.medram.aurelserver.ui.Widgets
import java.util.Locale

/**
 * The emergency reset card on Home: shown while a Jellyfin "forgot password" PIN is active (five minutes), with the
 * PIN, a countdown, and buttons to copy the PIN, open the reset page or dismiss it.
 */
class PasswordResetBanner(private val act: Activity) {

    private var shown by mutableStateOf(false)
    private var user by mutableStateOf("")
    private var pin by mutableStateOf("----")
    private var timer by mutableStateOf("Expires in 05:00")
    private val handler = Handler(Looper.getMainLooper())
    private var countdown: Runnable? = null
    private var listener: PasswordResetManager.ResetStateListener? = null

    fun build(): View = composeView(act) {
        if (shown) ResetCard(user, pin, timer,
            onCopy = { if (pin.isNotEmpty() && !pin.contains("-")) Widgets.copy(act, "Reset PIN", pin) },
            onOpen = {
                val url = "http://127.0.0.1:${Ports.jellyfin}/web/index.html#!/forgotpasswordpin.html"
                try {
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (t: Throwable) {
                    Widgets.copy(act, "Reset URL", url)
                }
            },
            onDismiss = {
                PasswordResetManager.clearActiveResetInfo()
                update(null)
            })
    }

    /** Listens for resets for as long as the activity lives. */
    fun start() {
        listener = PasswordResetManager.ResetStateListener { info ->
            act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) update(info) }
        }
        PasswordResetManager.registerListener(listener)
    }

    fun destroy() {
        stop()
        listener?.let { PasswordResetManager.unregisterListener(it) }
        listener = null
    }

    /** Stops the countdown (the activity is not visible); [update] restarts it. */
    fun stop() = handler.removeCallbacksAndMessages(null)

    fun update(info: PasswordResetManager.ActiveResetInfo?) {
        countdown?.let { handler.removeCallbacks(it) }
        countdown = null
        if (info == null || info.isExpired) {
            shown = false
            return
        }
        shown = true
        user = F.tf("Password reset requested for user: {0}", info.userName?.takeIf { it.isNotEmpty() } ?: "Administrator")
        pin = info.pin ?: "----"
        val tick = object : Runnable {
            override fun run() {
                val current = PasswordResetManager.getActiveResetInfo()
                if (current == null || current.isExpired) {
                    shown = false
                    return
                }
                val rem = current.remainingSeconds
                timer = F.tf("Expires in {0}:{1}", String.format(Locale.ROOT, "%02d", rem / 60), String.format(Locale.ROOT, "%02d", rem % 60))
                if (rem > 0) handler.postDelayed(this, 1000) else shown = false
            }
        }
        countdown = tick
        tick.run()
    }
}
