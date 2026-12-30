package com.medram.aurelserver.gateway

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.JellyfinServerService

/** Signs Aurel Player on this phone in: the link of one person on `127.0.0.1`, which needs no Wi-Fi and no typing. */
internal object LocalLink {
    /** What the player gets. Either [KEY] with the rest, or [ERROR]. */
    const val KEY = "key"
    const val USER = "user"
    const val PORT = "port"
    const val SERVER_ID = "serverId"
    const val ERROR = "error"

    /** Jellyfin is on its way: ask again in a moment. */
    const val STARTING = "starting"
    const val NO_USER = "no_user"
    const val OFF = "off"
    const val GATEWAY = "gateway"

    fun people(ctx: Context): List<JellyfinAccountManager.JellyfinUser> =
        runCatching { JellyfinAccountManager.getRegisteredUsers(ctx).filter { it.id.isNotBlank() } }.getOrDefault(emptyList())

    /** Null when the library answers. Otherwise it is started, and why the player has to wait or give up. */
    fun wake(ctx: Context): String? {
        if (!GatewayLinks.enabled(ctx)) return OFF
        AurelGateway.start(ctx)
        if (!AurelGateway.isRunning) return GATEWAY
        if (GatewayInfo.publicInfo(refresh = true)?.optString("Id").isNullOrBlank() || !answers()) {
            start(ctx)
            return STARTING
        }
        return null
    }

    /** [GatewayInfo.publicInfo] remembers what a server said that has stopped meanwhile. */
    private fun answers(): Boolean = runCatching {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", com.medram.aurelserver.services.Ports.jellyfin), 1_000) }
    }.isSuccess

    private val main = Handler(Looper.getMainLooper())

    /**
     * The player's question can be what starts this app. The start waits in the main thread's queue until the app is up: the
     * service has only a few seconds to show its notification, and a slow phone spent them before the service had its turn.
     */
    fun start(ctx: Context) {
        main.removeCallbacksAndMessages(null)
        main.post {
            val state = JellyfinController.getInstance().state
            if (state == JellyfinController.State.INITIALIZING || state == JellyfinController.State.STARTING) return@post
            val i = Intent(ctx, JellyfinServerService::class.java).setAction(JellyfinServerService.ACTION_START_JELLYFIN)
            runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }
    }

    /** The link of [user], signed in already, so the player's first page does not wait for that. */
    fun of(ctx: Context, user: JellyfinAccountManager.JellyfinUser): Bundle {
        wake(ctx)?.let { return failure(it) }
        val link = GatewayLinks.ensure(ctx, user.id, user.username)
        return Bundle().apply {
            putString(KEY, link.key)
            putString(USER, link.userName)
            putInt(PORT, AurelGateway.PORT)
            putString(SERVER_ID, GatewayInfo.publicInfo()?.optString("Id").orEmpty())
        }
    }

    fun failure(why: String) = Bundle().apply { putString(ERROR, why) }
}
