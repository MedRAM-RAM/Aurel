package com.medram.aurelserver.gateway

import android.content.Context
import android.content.Intent

/** Aurel Player on this phone, for opening a title there. */
object PlayerApp {
    /** Opens the page of a title of the library (extra "item", its Jellyfin id). Aurel Player knows it since 2.7.0. */
    private const val ACTION_WATCH = "com.medram.aurelplayer.action.WATCH"

    private fun intent(item: String = "") = Intent(ACTION_WATCH).setPackage(PlayerLinkActivity.PLAYER_PACKAGE)
        .putExtra("item", item).putExtra("server", GatewayInfo.publicInfo()?.optString("Id").orEmpty()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun canOpen(ctx: Context): Boolean = Intent(ACTION_WATCH).setPackage(PlayerLinkActivity.PLAYER_PACKAGE).resolveActivity(ctx.packageManager) != null

    /** Blocks for a moment when the server's id is not known yet: call it off the main thread. */
    fun open(ctx: Context, item: String): Boolean = runCatching { ctx.startActivity(intent(item)) }.isSuccess
}
