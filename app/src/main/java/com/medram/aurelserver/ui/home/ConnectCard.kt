package com.medram.aurelserver.ui.home

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.view.View
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.security.JellyarrSecurityManager
import com.medram.aurelserver.ui.Widgets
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

    private var addressRows by mutableStateOf<List<ConnectRow>>(emptyList())
    private var accountText by mutableStateOf("Checking...")
    private var accountOk by mutableStateOf(false)
    private var built = false

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var receiver: BroadcastReceiver? = null

    private fun alive() = !act.isFinishing && !act.isDestroyed

    fun build(): View {
        render(rawLanIp)
        return composeView(act) {
            val account = ConnectRow("ACCOUNT", accountText, accountOk, false) {
                // Only the loaded user list is copied; the label may be "Checking..." or translated.
                accountNames?.takeIf { it.isNotEmpty() }?.let { Widgets.copy(act, "Linked Account", it) }
            }
            ConnectView(addressRows + account)
        }
    }

    private fun signature(lan: String?): String {
        val a = activeLan
        return "$defaultIp|$lan|" + (if (a != null) "${a.label}/${a.ip}" else "-")
    }

    private fun render(lan: String?) {
        // Interface enumeration happens off the UI thread in refreshLan(); use its cached results.
        val defIp = defaultIp ?: "192.0.0.2"
        renderedSignature = signature(lan)
        val active = activeLan
        val (lanLabel, lanValue, operable) = when {
            active != null -> Triple(active.label.uppercase(Locale.ROOT), active.ip + ":8096", true)
            !lan.isNullOrEmpty() -> Triple("LAN", "$lan:8096", true)
            else -> Triple("LAN", "Wi-Fi not connected", false)
        }
        addressRows = listOf(
            ConnectRow("DEFAULT", "$defIp:8096", true, true) { Widgets.copy(act, "Default Endpoint", "http://$defIp:8096") },
            // Decided from state, not from the displayed (possibly translated) text.
            ConnectRow(lanLabel, lanValue, operable, operable) { if (operable) Widgets.copy(act, "$lanLabel Endpoint", "http://$lanValue") },
        )
        built = true
        refreshAccounts()
    }

    /** Reads the Jellyfin users and shows them next to ACCOUNT. */
    fun refreshAccounts() {
        Thread({
            val users = JellyarrSecurityManager.getRegisteredUsers(act)
            act.runOnUiThread {
                if (users.isNullOrEmpty()) {
                    accountNames = null
                    accountText = "No account configured"
                    accountOk = false
                } else {
                    accountNames = users.joinToString(", ") { it.username }
                    accountText = users.joinToString(", ") { it.username + if (it.isAdmin) " (Admin)" else "" }
                    accountOk = true
                }
            }
        }, "home-account").start()
    }

    /** Re-reads the addresses; rebuilds the rows only when something changed. */
    fun refreshLan() {
        // Fast path: render from the in-memory cache (skipped when nothing changed since the last render)
        if (!built || signature(rawLanIp) != renderedSignature) render(rawLanIp)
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
                    if (signature(raw) == renderedSignature && built) return@runOnUiThread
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
