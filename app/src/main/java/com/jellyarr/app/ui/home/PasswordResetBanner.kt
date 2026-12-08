package com.jellyarr.app.ui.home

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.PasswordResetManager
import com.jellyarr.app.UiKit
import com.jellyarr.app.ui.Widgets
import java.util.Locale

/**
 * The emergency reset card on Home: shown while a Jellyfin "forgot password" PIN is active (five minutes), with the
 * PIN, a countdown, and buttons to copy the PIN, open the reset page or dismiss it.
 */
class PasswordResetBanner(private val act: Activity) {

    private var banner: LinearLayout? = null
    private var user: TextView? = null
    private var pin: TextView? = null
    private var timer: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var countdown: Runnable? = null
    private var listener: PasswordResetManager.ResetStateListener? = null

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    private fun mono(text: String, size: Float, color: Int) = TextView(act).apply {
        this.text = text
        textSize = size
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        setTextColor(color)
    }

    fun build(): View {
        val b = UiKit.column(act).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.danger(), dp(1), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
            visibility = View.GONE // only while a reset is active
        }
        banner = b

        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(UiKit.text(act, "EMERGENCY PASSWORD RESET ACTIVE", 11f, AppTheme.danger(), UiKit.BOLD), LinearLayout.LayoutParams(0, -2, 1f))
        timer = mono("Expires in 05:00", 10f, AppTheme.danger()).apply {
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = Widgets.roundedBordered(act, AppTheme.dangerContainer(), AppTheme.danger(), dp(1), dp(4))
        }
        top.addView(timer)
        b.addView(top)

        user = TextView(act).apply {
            text = "Password reset requested on Jellyfin Web client."
            textSize = 11.5f
            setTextColor(AppTheme.text())
            setPadding(0, dp(6), 0, dp(6))
        }
        b.addView(user)

        val pinBox = UiKit.column(act).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = Widgets.roundedBordered(act, AppTheme.card(), AppTheme.danger(), dp(1), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(10) }
        }
        pinBox.addView(mono("ONE-TIME RESET PIN CODE", 9f, AppTheme.textSecondary()).apply { letterSpacing = 0.08f })
        pin = mono("----", 24f, AppTheme.danger()).apply {
            letterSpacing = 0.2f
            setPadding(0, dp(4), 0, dp(2))
        }
        pinBox.addView(pin)
        b.addView(pinBox)

        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun button(label: String, fill: Int, fg: Int, weight: Float, onClick: () -> Unit) {
            if (row.childCount > 0) row.addView(View(act), LinearLayout.LayoutParams(dp(8), 1))
            row.addView(Widgets.button(act, label, fill, fg).apply {
                textSize = 10f
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, dp(34), weight))
        }
        button("COPY PIN", AppTheme.danger(), Color.WHITE, 1f) {
            val p = pin?.text?.toString()?.trim().orEmpty()
            if (p.isNotEmpty() && !p.contains("-")) Widgets.copy(act, "Reset PIN", p)
        }
        button("OPEN RESET PAGE", AppTheme.outline(), Color.WHITE, 1f) {
            val url = "http://127.0.0.1:8096/web/index.html#!/forgotpasswordpin.html"
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (t: Throwable) {
                Widgets.copy(act, "Reset URL", url)
            }
        }
        button("DISMISS", AppTheme.inner(), AppTheme.textSecondary(), 0.8f) {
            PasswordResetManager.clearActiveResetInfo()
            update(null)
        }
        b.addView(row)
        return b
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
        val b = banner ?: return
        countdown?.let { handler.removeCallbacks(it) }
        countdown = null
        if (info == null || info.isExpired) {
            b.visibility = View.GONE
            return
        }
        b.visibility = View.VISIBLE
        user?.text = "Password reset requested for user: " + (info.userName?.takeIf { it.isNotEmpty() } ?: "Administrator")
        pin?.text = info.pin ?: "----"
        val tick = object : Runnable {
            override fun run() {
                val current = PasswordResetManager.getActiveResetInfo()
                if (current == null || current.isExpired) {
                    b.visibility = View.GONE
                    return
                }
                val rem = current.remainingSeconds
                timer?.text = String.format(Locale.ROOT, "Expires in %02d:%02d", rem / 60, rem % 60)
                if (rem > 0) handler.postDelayed(this, 1000) else b.visibility = View.GONE
            }
        }
        countdown = tick
        tick.run()
    }
}
