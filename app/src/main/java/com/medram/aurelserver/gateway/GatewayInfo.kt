package com.medram.aurelserver.gateway

import com.medram.aurelserver.services.Ports
import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The gateway's own answers: `/aurel/hello` and the sign-in calls a link answers for its user. */
object GatewayInfo {
    @Volatile private var info: JSONObject? = null
    @Volatile private var infoAt = 0L

    /** Jellyfin's public info (name, id), kept a minute; null while Jellyfin is not answering. */
    fun publicInfo(refresh: Boolean = false): JSONObject? {
        val cached = if (refresh) null else info
        if (!refresh && cached != null && System.currentTimeMillis() - infoAt < 60_000) return cached
        return try {
            val c = URL("http://127.0.0.1:${Ports.jellyfin}/System/Info/Public").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 1500
                c.readTimeout = 4000
                if (c.responseCode != 200) return cached
                JSONObject(c.inputStream.bufferedReader().use { it.readText() }).also {
                    info = it
                    infoAt = System.currentTimeMillis()
                }
            } finally {
                c.disconnect()
            }
        } catch (_: Throwable) {
            cached
        }
    }

    fun hello(): String {
        val i = publicInfo()
        return JSONObject()
            .put("Service", "Aurel Server")
            .put("Name", i?.optString("ServerName").orEmpty().ifEmpty { "Aurel Server" })
            .put("Id", i?.optString("Id").orEmpty())
            .put("Version", AurelGateway.VERSION)
            .put("GatewayPort", AurelGateway.PORT)
            .put("JellyfinPort", Ports.jellyfin)
            // Every app on a link is a device of its own, so they can find and steer each other (5.3.01).
            .put("Devices", true)
            // The calls under /aurel/api, and /aurel/pair (5.3.02).
            .put("Api", GatewayApi.LEVEL)
            .toString()
    }

    /** Status and JSON body for a sign-in call [who] made through [link] (see [GatewayHttp.localCall]). */
    fun answer(ctx: Context, link: GatewayLinks.Link, who: GatewayHttp.Who, call: GatewayHttp.Local, pathAndQuery: String): Pair<Int, String> = when (call) {
        GatewayHttp.Local.QC_ENABLED -> 200 to "true"
        GatewayHttp.Local.QC_INITIATE -> 200 to quickConnect(who, randomSecret()).toString()
        GatewayHttp.Local.QC_STATE -> {
            val secret = query(pathAndQuery, "secret").ifEmpty { randomSecret() }
            200 to quickConnect(who, secret).toString()
        }
        GatewayHttp.Local.SIGN_IN -> {
            val me = GatewayLinks.me(ctx, link, who)
            if (me == null) 503 to "{\"error\":\"Jellyfin is not running, or this user could not be signed in.\"}"
            else 200 to JSONObject()
                .put("User", JSONObject(me))
                .put("AccessToken", GatewayHttp.PLACEHOLDER_TOKEN)
                .put("ServerId", publicInfo()?.optString("Id").orEmpty())
                .toString()
        }
        GatewayHttp.Local.NONE -> 404 to "{}"
    }

    /** A Quick Connect request that is already approved: the link stands for the user. */
    private fun quickConnect(who: GatewayHttp.Who, secret: String): JSONObject {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return JSONObject()
            .put("Authenticated", true)
            .put("Secret", secret)
            .put("Code", "000000")
            .put("DeviceId", who.id)
            .put("DeviceName", "Aurel link")
            .put("AppName", "Aurel Web")
            .put("AppVersion", AurelGateway.VERSION)
            .put("DateAdded", fmt.format(Date()))
    }

    private fun randomSecret(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun query(pathAndQuery: String, name: String): String =
        pathAndQuery.substringAfter('?', "").split('&').firstOrNull { it.substringBefore('=').equals(name, true) }
            ?.substringAfter('=', "").orEmpty()
}
