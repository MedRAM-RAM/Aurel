package com.jellyarr.app.ui.home

import com.jellyarr.app.Retheme
import com.jellyarr.app.ThemedGradient
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.NetworkUtils
import com.jellyarr.app.UiKit
import com.jellyarr.app.security.JellyarrSecurityManager
import com.jellyarr.app.ui.Widgets
import com.termux.R
import java.util.Locale

/**
 * The "Connect" card on Home: the addresses clients use to reach Jellyfin (default, LAN) and the linked account,
 * each with a copy button. The addresses are kept current by a network callback; interface scans run off the UI thread.
 */
class ConnectCard(private val act: Activity) {

    /** The phone's LAN address as last scanned (services use it to build their links). */
    @Volatile
    var rawLanIp: String? = null
        private set

    @Volatile private var defaultIp: String? = null
    @Volatile private var activeLan: NetworkUtils.LanEndpoint? = null
    @Volatile private var scanning = false
    @Volatile private var accountNames: String? = null
    private var renderedSignature: String? = null

    private var container: LinearLayout? = null
    private var accountValue: TextView? = null
    private var accountCopy: ImageView? = null
    private var accountRow: View? = null

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var receiver: BroadcastReceiver? = null

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private fun alive() = !act.isFinishing && !act.isDestroyed

    fun build(): View {
        val card = UiKit.card(act).apply { setPadding(dp(8), dp(12), dp(8), dp(6)) }
        card.addView(UiKit.overline(act, "Connect").apply { setPadding(dp(8), 0, dp(8), dp(2)) })
        container = UiKit.column(act).also { card.addView(it) }
        render(rawLanIp)
        return card
    }

    private fun signature(lan: String?): String {
        val a = activeLan
        return "$defaultIp|$lan|" + (if (a != null) "${a.label}/${a.ip}" else "-")
    }

    private fun circle(color: Int) = ThemedGradient().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun divider() = View(act).apply {
        setBackgroundColor(AppTheme.outline())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun setCopyState(icon: ImageView?, row: View?, dot: View?, operable: Boolean) {
        icon?.apply {
            isEnabled = operable
            Retheme.tint(this) { if (operable) AppTheme.text() else AppTheme.textMuted() }
            alpha = if (operable) 1f else 0.45f
        }
        row?.isEnabled = operable
        dot?.background = circle(if (operable) AppTheme.success() else AppTheme.textMuted())
    }

    private fun row(tag: String, label: String, value: TextView, copy: ImageView, onCopy: () -> Unit): View {
        val r = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(12))
            isClickable = true
            isFocusable = true
            background = UiKit.rowRipple(act)
        }
        r.addView(View(act).apply {
            this.tag = "dot_$tag"
            background = circle(AppTheme.textMuted())
        }, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(12) })
        r.addView(TextView(act).apply {
            text = label
            textSize = 11.5f
            typeface = UiKit.BOLD
            letterSpacing = 0.06f
            isAllCaps = true
            setSingleLine(true)
            setTextColor(AppTheme.textSecondary())
        }, LinearLayout.LayoutParams(dp(84), -2))
        value.apply {
            textSize = 13f
            // addresses are monospace; the account row shows names, so it uses the UI font
            typeface = if (tag == "account") UiKit.MEDIUM else Typeface.MONOSPACE
            setTextColor(AppTheme.text())
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        r.addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        copy.apply {
            setImageResource(R.drawable.ic_copy)
            Retheme.tint(this) { AppTheme.textMuted() }
            isEnabled = false
            alpha = 0.45f
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = UiKit.rowRipple(act)
            contentDescription = "Copy"
        }
        r.addView(copy, LinearLayout.LayoutParams(dp(32), dp(32)))
        r.setOnClickListener { if (copy.isEnabled) onCopy() }
        copy.setOnClickListener { if (copy.isEnabled) onCopy() }
        return r
    }

    private fun render(lan: String?) {
        val box = container ?: return
        box.removeAllViews()
        // Interface enumeration happens off the UI thread in refreshLan(); use its cached results.
        val defIp = defaultIp ?: "192.0.0.2"
        renderedSignature = signature(lan)

        // 1. Default endpoint (carrier default)
        val defCopy = ImageView(act)
        val defRow = row("default", "DEFAULT", TextView(act).apply { text = "$defIp:8096" }, defCopy) {
            Widgets.copy(act, "Default Endpoint", "http://$defIp:8096")
        }
        setCopyState(defCopy, defRow, defRow.findViewWithTag("dot_default"), true)
        box.addView(defRow)
        box.addView(divider())

        // 2. The active Wi-Fi / mobile / LAN endpoint
        val active = activeLan
        val (lanLabel, lanValue, operable) = when {
            active != null -> Triple(active.label.uppercase(Locale.ROOT), active.ip + ":8096", true)
            !lan.isNullOrEmpty() -> Triple("LAN", "$lan:8096", true)
            else -> Triple("LAN", "Wi-Fi not connected", false)
        }
        val lanCopy = ImageView(act)
        val lanRow = row("lan", lanLabel, TextView(act).apply { text = lanValue }, lanCopy) {
            // Decided from state, not from the displayed (possibly translated) text.
            if (operable) Widgets.copy(act, "$lanLabel Endpoint", "http://$lanValue")
        }
        setCopyState(lanCopy, lanRow, lanRow.findViewWithTag("dot_lan"), operable)
        box.addView(lanRow)
        box.addView(divider())

        // 3. The linked account
        val value = TextView(act).apply { text = "Checking..." }
        val copy = ImageView(act)
        val accRow = row("account", "ACCOUNT", value, copy) {
            // Only the loaded user list is copied; the label may be "Checking..." or translated.
            accountNames?.takeIf { it.isNotEmpty() }?.let { Widgets.copy(act, "Linked Account", it) }
        }
        setCopyState(copy, accRow, accRow.findViewWithTag("dot_account"), false)
        box.addView(accRow)
        accountValue = value
        accountCopy = copy
        accountRow = accRow
        refreshAccounts()
    }

    /** Reads the Jellyfin users and shows them next to ACCOUNT. */
    fun refreshAccounts() {
        if (accountValue == null) return
        Thread({
            val users = JellyarrSecurityManager.getRegisteredUsers(act)
            act.runOnUiThread {
                val value = accountValue ?: return@runOnUiThread
                val dot = accountRow?.findViewWithTag<View>("dot_account")
                if (users.isNullOrEmpty()) {
                    accountNames = null
                    value.text = "No account configured"
                    value.setTextColor(AppTheme.textMuted())
                    setCopyState(accountCopy, accountRow, dot, false)
                } else {
                    accountNames = users.joinToString(", ") { it.username }
                    value.text = users.joinToString(", ") { it.username + if (it.isAdmin) " (Admin)" else "" }
                    value.setTextColor(AppTheme.text())
                    setCopyState(accountCopy, accountRow, dot, true)
                }
            }
        }, "home-account").start()
    }

    /** Re-reads the addresses; rebuilds the rows only when something changed. */
    fun refreshLan() {
        val box = container
        // Fast path: render from the in-memory cache (skipped when nothing changed since the last render)
        if (box == null || box.childCount == 0 || signature(rawLanIp) != renderedSignature) render(rawLanIp)
        if (scanning) return
        scanning = true
        Thread({
            try {
                val raw = NetworkUtils.getRawLanIp()
                defaultIp = NetworkUtils.getDefaultIp()
                activeLan = NetworkUtils.getActiveLanEndpoint()
                rawLanIp = raw
                act.runOnUiThread {
                    if (!alive()) return@runOnUiThread
                    val b = container
                    if (signature(raw) == renderedSignature && b != null && b.childCount > 0) return@runOnUiThread
                    render(raw)
                }
            } finally {
                scanning = false
            }
        }, "home-lan-scan").start()
    }

    /** Starts following the network (call once, from onCreate). */
    fun startMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val cm = act.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) = act.runOnUiThread { refreshLan() }
                override fun onLost(n: Network) = act.runOnUiThread { refreshLan() }
                override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) = act.runOnUiThread { refreshLan() }
            }
            callback = cb
            try {
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build()
                cm.registerNetworkCallback(req, cb)
            } catch (ignored: Exception) {
            }
        } else {
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) = refreshLan()
            }
            receiver = r
            @Suppress("DEPRECATION")
            act.registerReceiver(r, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION))
        }
    }

    fun stopMonitor() {
        callback?.let { cb ->
            (act.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.let {
                try { it.unregisterNetworkCallback(cb) } catch (ignored: Exception) {}
            }
        }
        callback = null
        receiver?.let { try { act.unregisterReceiver(it) } catch (ignored: Exception) {} }
        receiver = null
    }
}
