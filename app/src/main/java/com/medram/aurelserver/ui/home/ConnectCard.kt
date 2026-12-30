package com.medram.aurelserver.ui.home

import com.medram.aurelserver.services.Ports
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
import com.medram.aurelserver.security.AurelSecurityManager
import com.medram.aurelserver.ui.Widgets

/**
 * How to reach the server: the address for other devices ([address], shown on the sign), the one for this phone and the
 * linked account, each with a copy button. The addresses are kept current by a network callback; interface scans run
 * off the UI thread.
 */
class ConnectCard(private val act: Activity) {

    /** The phone's LAN address as last scanned (services use it to build their links). */
    @Volatile
    var rawLanIp: String? = null
        private set

    @Volatile private var activeLan: NetworkUtils.LanEndpoint? = null
    @Volatile private var scanning = false
    @Volatile private var accountNames: String? = null
    private var renderedSignature: String? = null

    private var accountText by mutableStateOf("Checking...")
    private var accountOk by mutableStateOf(false)
    private var built = false

    /** Where other devices find the server ("192.168.1.20:8096"), or null without a network. */
    var address by mutableStateOf<String?>(null)
        private set

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var receiver: BroadcastReceiver? = null

    private fun alive() = !act.isFinishing && !act.isDestroyed

    fun build(): View {
        render(rawLanIp)
        return composeView(act) {
            ConnectView(listOf(
                ConnectRow("On this phone", "127.0.0.1:${Ports.jellyfin}", true, true) { Widgets.copy(act, "Address", "http://127.0.0.1:${Ports.jellyfin}") },
                ConnectRow("Account", accountText, accountOk, false) {
                    // Only the loaded user list is copied; the label may be "Checking..." or translated.
                    accountNames?.takeIf { it.isNotEmpty() }?.let { Widgets.copy(act, "Linked Account", it) }
                },
            ))
        }
    }

    fun copyAddress() {
        address?.let { Widgets.copy(act, "Address", "http://$it") }
    }

    private fun signature(lan: String?): String = "$lan|${Ports.jellyfin}|" + (activeLan?.ip ?: "-")

    private fun render(lan: String?) {
        renderedSignature = signature(lan)
        address = (activeLan?.ip ?: lan)?.takeIf { it.isNotEmpty() }?.let { "$it:${Ports.jellyfin}" }
        built = true
        refreshAccounts()
    }

    /** Reads the Jellyfin users and shows them next to ACCOUNT. */
    fun refreshAccounts() {
        Thread({
            val users = AurelSecurityManager.getRegisteredUsers(act)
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
