package com.medram.aurelserver.gateway

import java.io.InputStream
import java.util.Locale

/** One HTTP/1.x request or response head: the first line and the header fields, in order. */
class HttpHead(val startLine: String, val headers: MutableList<Pair<String, String>>) {

    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, true) }?.second

    fun remove(name: String) { headers.removeAll { it.first.equals(name, true) } }

    fun set(name: String, value: String) {
        remove(name)
        headers += name to value
    }

    fun encode(): ByteArray {
        val sb = StringBuilder(startLine).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        return sb.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1)
    }

    /** Request line parts: method, target, version. */
    val method: String get() = startLine.substringBefore(' ')
    val target: String get() = startLine.substringAfter(' ').substringBeforeLast(' ')

    /** Response status code, or 0. */
    val status: Int get() = startLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0

    val isUpgrade: Boolean get() = header("Upgrade")?.equals("websocket", true) == true

    companion object {
        private const val MAX_HEAD = 64 * 1024

        /**
         * Reads a head up to the blank line. Returns the head and the bytes read past it (the start of the body), or
         * null when the stream ends first or the head is too large.
         */
        fun read(input: InputStream): Pair<HttpHead, ByteArray>? {
            val buf = ByteArray(8192)
            val acc = java.io.ByteArrayOutputStream()
            while (true) {
                val n = input.read(buf)
                if (n <= 0) return null
                acc.write(buf, 0, n)
                val bytes = acc.toByteArray()
                val end = indexOfBlankLine(bytes)
                if (end >= 0) {
                    val head = parse(String(bytes, 0, end, Charsets.ISO_8859_1)) ?: return null
                    return head to bytes.copyOfRange(end + 4, bytes.size)
                }
                if (acc.size() > MAX_HEAD) return null
            }
        }

        fun parse(text: String): HttpHead? {
            val lines = text.split("\r\n")
            val first = lines.firstOrNull()?.trim().orEmpty()
            if (first.isEmpty()) return null
            val headers = ArrayList<Pair<String, String>>()
            for (l in lines.drop(1)) {
                val i = l.indexOf(':')
                if (i <= 0) continue
                headers += l.substring(0, i).trim() to l.substring(i + 1).trim()
            }
            return HttpHead(first, headers)
        }

        private fun indexOfBlankLine(b: ByteArray): Int {
            for (i in 0..b.size - 4) {
                if (b[i] == '\r'.code.toByte() && b[i + 1] == '\n'.code.toByte() && b[i + 2] == '\r'.code.toByte() && b[i + 3] == '\n'.code.toByte()) return i
            }
            return -1
        }
    }
}

/**
 * The pure parts of the gateway: which link a path belongs to, what a request becomes before it goes to Jellyfin,
 * and which Jellyfin calls a link may not make. No sockets here, so it is tested on the JVM.
 */
object GatewayHttp {
    /** What clients of a link get instead of a token; the gateway swaps in the real one. */
    const val PLACEHOLDER_TOKEN = "aurel-link"

    /** Where a request goes. */
    sealed class Route {
        /** No link in the path: a short "open the link from the app" page. */
        object Bare : Route()
        /** "/aurel/hello": who this is (server name and id, ports), so Aurel Player finds the server on the network. */
        object Hello : Route()
        /** "/k/<key>" without the slash: redirect so relative URLs resolve. */
        data class AddSlash(val key: String) : Route()
        /** A file of the web interface (index.html for the root). */
        data class Asset(val key: String, val file: String) : Route()
        /** The gateway's own JSON calls under "/aurel/api/". Without a [key] the caller shows a Jellyfin token instead. */
        data class Api(val key: String?, val name: String, val query: String) : Route()
        /** "/aurel/pair": a player on the network asks the owner of this phone to let it in. */
        object Pair : Route()
        /** Anything else: passed to Jellyfin with "/k/<key>" taken off. */
        data class Proxy(val key: String, val pathAndQuery: String) : Route()
    }

    /** Files of the web interface, served from assets/aurel-web. */
    val ASSETS = setOf("index.html", "main.aurel.bundle.js", "app.css", "logo.svg", "manifest.json", "hls.min.js")

    private val KEY = Regex("[A-Za-z0-9]{16,64}")

    fun route(target: String): Route {
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        if (path == "/aurel/hello") return Route.Hello
        if (path == "/aurel/pair") return Route.Pair
        if (path.startsWith("/aurel/api/")) return Route.Api(null, path.removePrefix("/aurel/api/"), query)
        if (!path.startsWith("/k/")) return Route.Bare
        val afterK = path.substring(3)
        val key = afterK.substringBefore('/')
        if (!KEY.matches(key)) return Route.Bare
        if (!afterK.contains('/')) return Route.AddSlash(key)
        val rest = afterK.substring(key.length) // starts with "/"
        if (rest == "/" || rest.equals("/web", true) || rest.equals("/web/", true)) return Route.Asset(key, "index.html")
        val file = rest.removePrefix("/").let { if (it.startsWith("web/", true)) it.substring(4) else it }
        if (file in ASSETS) return Route.Asset(key, file)
        if (rest.startsWith("/aurel/api/")) return Route.Api(key, rest.removePrefix("/aurel/api/"), query)
        return Route.Proxy(key, rest + (if (query.isNotEmpty()) "?$query" else ""))
    }

    /** Query parameters that carry a Jellyfin token; the gateway drops them and signs with a header instead. */
    private val TOKEN_PARAMS = setOf("api_key", "apikey", "x-emby-token", "x-mediabrowser-token")

    fun stripTokenParams(pathAndQuery: String): String {
        val q = pathAndQuery.substringAfter('?', "")
        if (q.isEmpty()) return pathAndQuery
        val kept = q.split('&').filter { it.isNotEmpty() && it.substringBefore('=').lowercase(Locale.ROOT) !in TOKEN_PARAMS }
        val path = pathAndQuery.substringBefore('?')
        return if (kept.isEmpty()) path else path + "?" + kept.joinToString("&")
    }

    /** The app behind a request, in the words of its own sign-in header. The values stay encoded as they came. */
    data class Who(val id: String, val device: String, val client: String, val version: String)

    private val AUTH_FIELD = Regex("(\\w+)=(?:\"([^\"]*)\"|([^,\"\\s]+))")

    private fun signIn(client: HttpHead): Map<String, String>? {
        val raw = client.header("Authorization") ?: client.header("X-Emby-Authorization") ?: return null
        val header = String(raw.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        return AUTH_FIELD.findAll(header).associate { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2].ifEmpty { it.groupValues[3] } }
    }

    /** The Jellyfin token an app shows in its sign-in header. The placeholder of a link is none. */
    fun token(client: HttpHead): String? =
        signIn(client)?.get("token")?.takeIf { it.isNotBlank() && it.length <= 200 && it != PLACEHOLDER_TOKEN }

    /** Who asks: every app names its device in the Authorization header. Null when it does not (the watch page). */
    fun who(client: HttpHead): Who? {
        val said = signIn(client) ?: return null
        // A cut id would be the id of another device.
        val id = said["deviceid"]?.takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
        fun name(field: String, other: String) = said[field]?.take(120)?.ifBlank { null } ?: other
        return Who(id, name("device", "Player"), name("client", "Jellyfin app"), name("version", "1.0"))
    }

    /** The Authorization value Jellyfin gets: the app as it named itself, with the link user's token in place of its own. */
    fun authHeader(who: Who, token: String?): String {
        fun clean(s: String) = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                if (c == '"'.code || c < 0x20 || c == 0x7F) continue
                // Jellyfin decodes these values, and a header holds plain characters only.
                if (c < 0x7F) append(c.toChar()) else append("%%%02X".format(Locale.ROOT, c))
            }
        }
        val sb = StringBuilder("MediaBrowser Client=\"").append(clean(who.client)).append("\", Device=\"").append(clean(who.device))
            .append("\", DeviceId=\"").append(clean(who.id)).append("\", Version=\"").append(clean(who.version)).append('"')
        if (token != null) sb.append(", Token=\"").append(clean(token)).append('"')
        return sb.toString()
    }

    private val AUTH_HEADERS = listOf("Authorization", "X-Emby-Authorization", "X-Emby-Token", "X-MediaBrowser-Token")
    private val HOP_HEADERS = listOf("Connection", "Keep-Alive", "Proxy-Connection", "Proxy-Authorization", "TE", "Trailer", "Host")

    /** The request head sent to Jellyfin: path without the link, the link's token in a header, one request per connection. */
    fun upstreamRequest(client: HttpHead, pathAndQuery: String, auth: String, upstreamHost: String): HttpHead {
        val version = client.startLine.substringAfterLast(' ').ifEmpty { "HTTP/1.1" }
        val out = HttpHead("${client.method} ${stripTokenParams(pathAndQuery)} $version", ArrayList(client.headers))
        val upgrade = client.isUpgrade
        AUTH_HEADERS.forEach { out.remove(it) }
        HOP_HEADERS.forEach { out.remove(it) }
        out.remove("X-Forwarded-For")
        out.remove("X-Real-IP")
        out.set("Host", upstreamHost)
        out.set("Authorization", auth)
        if (upgrade) out.set("Connection", "Upgrade") else out.set("Connection", "close")
        return out
    }

    /** The response head sent back: redirects kept under the link, one response per connection. */
    fun downstreamResponse(upstream: HttpHead, key: String): HttpHead {
        val out = HttpHead(upstream.startLine, ArrayList(upstream.headers))
        out.header("Location")?.let { loc -> if (loc.startsWith("/") && !loc.startsWith("//")) out.set("Location", "/k/$key$loc") }
        if (upstream.status != 101) {
            out.remove("Keep-Alive")
            out.set("Connection", "close")
        }
        return out
    }

    /** Sign-in calls the gateway answers itself: the link is the credential, so they succeed as the link's user. */
    enum class Local { NONE, SIGN_IN, QC_ENABLED, QC_INITIATE, QC_STATE }

    /**
     * A Jellyfin app given a link still shows its own sign-in (user name and password, or Quick Connect). Whatever is
     * typed signs in as the link's user, at once, and the app gets the placeholder token, never the real one.
     */
    fun localCall(method: String, pathAndQuery: String): Local {
        val p = pathAndQuery.substringBefore('?').lowercase(Locale.ROOT).trimEnd('/')
        val m = method.uppercase(Locale.ROOT)
        return when {
            m == "POST" && (p == "/users/authenticatebyname" || p == "/users/authenticatewithquickconnect") -> Local.SIGN_IN
            p == "/quickconnect/enabled" -> Local.QC_ENABLED
            p == "/quickconnect/initiate" -> Local.QC_INITIATE
            p == "/quickconnect/connect" -> Local.QC_STATE
            else -> Local.NONE
        }
    }

    /** What the gateway does with a Jellyfin call before passing it on. */
    enum class Guard { PASS, FAKE_OK, FORBID }

    /**
     * Calls a watch link never passes to Jellyfin. Logging out would end the link's own session (the Jellyfin app sends
     * it when the user switches server), so it is answered here. Server administration is left to the Aurel Server app.
     */
    fun guard(method: String, pathAndQuery: String): Guard {
        val p = pathAndQuery.substringBefore('?').lowercase(Locale.ROOT).trimEnd('/')
        val m = method.uppercase(Locale.ROOT)
        if (p == "/sessions/logout") return Guard.FAKE_OK
        if (p.startsWith("/auth/") || p.startsWith("/startup") || p.startsWith("/system/restart") || p.startsWith("/system/shutdown")) return Guard.FORBID
        if (p.startsWith("/system/configuration") && m != "GET") return Guard.FORBID
        if (p.startsWith("/users/") && (p.endsWith("/password") || p.endsWith("/policy") || p.endsWith("/configuration") && m != "GET")) return Guard.FORBID
        if (p == "/users/new" || (m == "DELETE" && p.startsWith("/users/"))) return Guard.FORBID
        if (p.startsWith("/users/authenticate") || p.startsWith("/quickconnect/authorize")) return Guard.FORBID
        if (p.startsWith("/plugins") && m != "GET") return Guard.FORBID
        if (p.startsWith("/packages") && m != "GET") return Guard.FORBID
        if (p.startsWith("/library/virtualfolders") && m != "GET") return Guard.FORBID
        if (m == "DELETE" && p.startsWith("/items/")) return Guard.FORBID
        return Guard.PASS
    }

    fun contentType(file: String): String = when (file.substringAfterLast('.').lowercase(Locale.ROOT)) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "svg" -> "image/svg+xml"
        "json" -> "application/json; charset=utf-8"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }
}
