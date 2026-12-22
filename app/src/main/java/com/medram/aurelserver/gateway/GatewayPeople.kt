package com.medram.aurelserver.gateway

import android.content.Context
import com.medram.aurelserver.JellyfinAccountManager
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

/**
 * More people for the library. Jellyfin keeps what was watched per person, so whoever watches here with an account of their
 * own leaves no trace in anybody else's history, nor sees theirs. A new person sees the same libraries as the one who let
 * them in, and never gets that person's power over the server.
 */
object GatewayPeople {
    private const val MADE = "made_people"

    /** Nobody at home needs more, and a link that got around cannot fill the server. */
    private const val MOST = 30
    private const val LONGEST = 32

    class Failed(val reason: String) : Exception(reason)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("aurel_gateway", Context.MODE_PRIVATE)

    /** Whether somebody who came in as another person may go on as a person of their own. The owner decides. */
    fun open(ctx: Context): Boolean = sp(ctx).getBoolean("own_people", true)
    fun setOpen(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("own_people", on).apply()

    private fun made(ctx: Context): Set<String> = sp(ctx).getStringSet(MADE, emptySet()).orEmpty()

    /** Only people that were made here are taken away here; the owner's own accounts are not. */
    fun isMade(ctx: Context, userId: String) = GatewayLinks.plain(userId) in made(ctx)

    /** What Jellyfin takes as a name: letters of any script, digits, spaces and a few signs. */
    fun name(raw: String): String? = raw.filter { it.isLetterOrDigit() || it.category == CharCategory.NON_SPACING_MARK || it in " -'._@+" }
        .replace(Regex(" +"), " ").trim().take(LONGEST).trim().ifEmpty { null }

    /** [wanted], or the same with a number when somebody has that name already. */
    fun free(wanted: String, taken: Collection<String>): String =
        if (taken.none { it.equals(wanted, true) }) wanted else (2..99).map { "$wanted $it" }.first { n -> taken.none { it.equals(n, true) } }

    /** What a new person may do, after the [policy] of the one who let them in. */
    fun policy(policy: JSONObject): JSONObject = JSONObject(policy.toString())
        .put("IsAdministrator", false).put("IsDisabled", false)
        // Names of guests are not shown to everyone who opens a sign-in page at home.
        .put("IsHidden", true)
        .put("EnableContentDeletion", false).put("EnableContentDeletionFromFolders", JSONArray())
        .put("EnableRemoteControlOfOtherUsers", false).put("EnableCollectionManagement", false).put("EnableSubtitleManagement", false)
        .put("InvalidLoginAttemptCount", 0)

    /** Makes a person called [name] and their link. [like] is the person whose libraries they may see. */
    @Synchronized
    fun add(ctx: Context, name: String, like: String): GatewayLinks.Link {
        val wanted = name(name) ?: throw Failed("bad_name")
        if (made(ctx).size >= MOST) throw Failed("too_many")
        val users = JSONArray(GatewayLinks.asAdmin(ctx, "GET", "/Users") ?: throw Failed("off"))
        val all = (0 until users.length()).map(users::getJSONObject)
        val model = all.firstOrNull { GatewayLinks.plain(it.optString("Id")) == GatewayLinks.plain(like) }?.optJSONObject("Policy") ?: throw Failed("no_user")
        val called = free(wanted, all.map { it.optString("Name") })
        val password = ByteArray(18).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val user = JSONObject(GatewayLinks.asAdmin(ctx, "POST", "/Users/New", JSONObject().put("Name", called).put("Password", password)) ?: throw Failed("failed"))
        val id = user.optString("Id").ifEmpty { throw Failed("failed") }
        if (GatewayLinks.asAdmin(ctx, "POST", "/Users/$id/Policy", policy(model)) == null) {
            // Without its limits the account must not stay.
            GatewayLinks.asAdmin(ctx, "DELETE", "/Users/$id")
            throw Failed("failed")
        }
        sp(ctx).edit().putStringSet(MADE, made(ctx) + GatewayLinks.plain(id)).apply()
        JellyfinAccountManager.storeKnownPassword(ctx, called, password)
        return GatewayLinks.ensure(ctx, id, called)
    }

    /** Takes a person that was made here away, with their link and all they watched. */
    @Synchronized
    fun remove(ctx: Context, userId: String): Boolean {
        if (!isMade(ctx, userId)) return false
        if (GatewayLinks.asAdmin(ctx, "DELETE", "/Users/" + GatewayLinks.plain(userId)) == null) return false
        GatewayLinks.remove(ctx, userId)
        sp(ctx).edit().putStringSet(MADE, made(ctx) - GatewayLinks.plain(userId)).apply()
        return true
    }
}
