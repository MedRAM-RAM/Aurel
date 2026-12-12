package com.medram.aurelserver.services

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.medram.aurelserver.model.ServiceState
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Per-service "Wi-Fi only" policy.
 *
 * Android gives every Aurel Server child process the same UID, so traffic of one service cannot be
 * blocked on its own. Instead, a service marked "Wi-Fi only" is stopped while the active network is
 * mobile data and started again automatically when Wi-Fi (or Ethernet) returns. Going offline never
 * stops anything, because no mobile data is consumed.
 */
class NetworkPolicyEnforcer private constructor(ctx: Context, private val manager: MediaServiceManager) {

    private val appContext: Context = ctx.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Aurel Server-NetworkPolicy").also { it.isDaemon = true }
    }
    private var pending: ScheduledFuture<*>? = null

    private fun register() {
        val cm = cm ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { scheduleEvaluate(DEBOUNCE_MS) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { scheduleEvaluate(DEBOUNCE_MS) }
                override fun onLost(network: Network) { scheduleEvaluate(DEBOUNCE_MS) }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register network callback: ${t.message}")
        }
    }

    @Synchronized
    private fun scheduleEvaluate(delayMs: Long) {
        pending?.cancel(false)
        pending = executor.schedule({
            try {
                evaluate()
            } catch (t: Throwable) {
                Log.w(TAG, "Policy evaluation failed: ${t.message}")
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun evaluate() {
        val mobile = isOnMobileData(appContext)
        val wifi = isOnWifiOrEthernet(appContext)

        if (mobile) {
            for (ms in manager.allServices) {
                val id = ms.id
                if (!AutomationPrefs.isWifiOnly(appContext, id)) continue
                if (!isActiveState(ms.state)) continue
                val key = id.lowercase(Locale.ROOT)
                Log.i(TAG, "Mobile data active: stopping Wi-Fi only service $id")
                ms.appendLog("[Wi-Fi only] Mobile data detected - stopping until Wi-Fi returns.")
                selfStopping.add(key)
                try {
                    manager.stopService(id, null)
                } finally {
                    selfStopping.remove(key)
                }
                AutomationPrefs.addWifiPaused(appContext, id)
            }
        } else if (wifi) {
            for (id in AutomationPrefs.getWifiPaused(appContext)) {
                val ms = manager.getService(id)
                if (ms == null || !AutomationPrefs.isWifiOnly(appContext, id)) {
                    AutomationPrefs.removeWifiPaused(appContext, id)
                    continue
                }
                AutomationPrefs.removeWifiPaused(appContext, id)
                if (isActiveState(ms.state)) continue
                Log.i(TAG, "Wi-Fi available: resuming service $id")
                ms.appendLog("[Wi-Fi only] Wi-Fi available - resuming service.")
                manager.startService(id, appContext, null)
            }
        }

        // A switch turned off must not leave a stale pause behind.
        for (id in AutomationPrefs.getWifiPaused(appContext)) {
            if (!AutomationPrefs.isWifiOnly(appContext, id)) AutomationPrefs.removeWifiPaused(appContext, id)
        }
    }

    companion object {
        private const val TAG = "NetworkPolicyEnforcer"
        private const val DEBOUNCE_MS = 3000L

        // ConcurrentHashMap.newKeySet() is missing from the desugared core library on some devices.
        private val selfStopping: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
        @Volatile private var instance: NetworkPolicyEnforcer? = null

        @JvmStatic
        @Synchronized
        fun start(ctx: Context?, manager: MediaServiceManager?) {
            if (instance != null || ctx == null || manager == null) return
            val e = NetworkPolicyEnforcer(ctx, manager)
            instance = e
            e.register()
            e.scheduleEvaluate(1000L)
        }

        /** Re-evaluates the policy now (called after the user changes a Wi-Fi only switch). */
        @JvmStatic
        fun reevaluate() {
            instance?.scheduleEvaluate(0L)
        }

        /**
         * Called at the top of stopService(): a manual stop must cancel a pending automatic resume,
         * but the enforcer's own stops must not.
         */
        @JvmStatic
        fun onStopRequested(ctx: Context?, serviceId: String?) {
            if (ctx == null || serviceId == null) return
            if (selfStopping.contains(serviceId.lowercase(Locale.ROOT))) return
            AutomationPrefs.removeWifiPaused(ctx, serviceId)
        }

        /** True when starting this service is currently allowed by its Wi-Fi only setting. */
        @JvmStatic
        fun isStartAllowed(ctx: Context?, serviceId: String?): Boolean {
            if (ctx == null || !AutomationPrefs.isWifiOnly(ctx, serviceId)) return true
            return !isOnMobileData(ctx)
        }

        private fun capabilities(ctx: Context): NetworkCapabilities? {
            val c = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val n = c.activeNetwork ?: return null
            return c.getNetworkCapabilities(n)
        }

        @JvmStatic
        fun isOnMobileData(ctx: Context): Boolean = try {
            val caps = capabilities(ctx)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Throwable) {
            false
        }

        @JvmStatic
        fun isOnWifiOrEthernet(ctx: Context): Boolean = try {
            val caps = capabilities(ctx)
            caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        } catch (_: Throwable) {
            false
        }

        private fun isActiveState(s: ServiceState?): Boolean =
            s == ServiceState.STARTING || s == ServiceState.PROCESS_READY || s == ServiceState.SOCKET_READY ||
                s == ServiceState.API_READY || s == ServiceState.RUNNING || s == ServiceState.UNHEALTHY || s == ServiceState.RECOVERING
    }
}
