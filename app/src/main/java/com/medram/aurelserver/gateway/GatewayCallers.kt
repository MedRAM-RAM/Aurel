package com.medram.aurelserver.gateway

import android.content.Context
import android.os.SystemClock
import java.security.MessageDigest
import org.json.JSONObject

/** Who calls the gateway's API. [admin] may also change what others asked for, [mayAsk] may ask for titles at all. */
data class Caller(val userId: String, val userName: String, val admin: Boolean, val mayAsk: Boolean)

/** Tells who a call comes from: the user of a link, or the account whose Jellyfin token an app shows. Jellyfin is the judge. */
internal object GatewayCallers {
    private const val FRESH_MS = 5 * 60_000L

    private class Known(val user: JSONObject, val at: Long)

    /** By link key or by the hash of a token: a token is not kept in the clear. */
    private val known = object : LinkedHashMap<String, Known>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Known>) = size > 64
    }

    fun ofLink(ctx: Context, link: GatewayLinks.Link, who: GatewayHttp.Who?): Caller {
        val user = remembered("link " + link.key) { GatewayLinks.me(ctx, link, who) }
        return Caller(link.userId, link.userName, isAdmin(user), GatewayLinks.mayAsk(ctx, link.userId))
    }

    /** Null when the request shows no token, or one Jellyfin does not take. */
    fun ofAccount(ctx: Context, head: HttpHead): Caller? {
        val token = GatewayHttp.token(head) ?: return null
        val who = GatewayHttp.who(head) ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        val user = remembered(hash) { GatewayLinks.get("/Users/Me", GatewayHttp.authHeader(who, token)) } ?: return null
        val id = user.optString("Id").ifEmpty { return null }
        return Caller(id, user.optString("Name"), isAdmin(user), GatewayLinks.mayAsk(ctx, id))
    }

    private fun isAdmin(user: JSONObject?) = user?.optJSONObject("Policy")?.optBoolean("IsAdministrator") == true

    private fun remembered(slot: String, ask: () -> String?): JSONObject? {
        val now = SystemClock.elapsedRealtime()
        synchronized(known) { known[slot]?.takeIf { now - it.at < FRESH_MS }?.let { return it.user } }
        val user = runCatching { JSONObject(ask() ?: return null) }.getOrNull() ?: return null
        synchronized(known) { known[slot] = Known(user, now) }
        return user
    }

    /** After a change of rights, and between tests. */
    fun forget() = synchronized(known) { known.clear() }
}
