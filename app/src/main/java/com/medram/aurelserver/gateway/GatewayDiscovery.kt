package com.medram.aurelserver.gateway

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log

/**
 * Announces the watch-link server on the home network as `_aurel._tcp` (port 8097), so Aurel Player on another phone
 * finds this server again after its address changed. The system's mDNS service answers; no lock is held here.
 */
object GatewayDiscovery {
    private const val TAG = "GatewayDiscovery"
    const val SERVICE_TYPE = "_aurel._tcp"

    private var listener: NsdManager.RegistrationListener? = null

    @Synchronized
    fun register(ctx: Context) {
        if (listener != null) return
        val nsd = nsd(ctx) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Aurel Server " + (Build.MODEL ?: "Android")
            serviceType = SERVICE_TYPE
            port = AurelGateway.PORT
            setAttribute("jellyfin", com.medram.aurelserver.services.Ports.jellyfin.toString())
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "announce failed: $error")
                synchronized(this@GatewayDiscovery) { if (listener === this) listener = null }
            }
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        } catch (t: Throwable) {
            Log.w(TAG, "announce: " + t.javaClass.simpleName)
        }
    }

    @Synchronized
    fun unregister(ctx: Context) {
        val l = listener ?: return
        listener = null
        try { nsd(ctx)?.unregisterService(l) } catch (_: Throwable) {}
    }

    private fun nsd(ctx: Context) = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
}
