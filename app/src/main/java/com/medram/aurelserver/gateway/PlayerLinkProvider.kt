package com.medram.aurelserver.gateway

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * The quiet way in for Aurel Player on this phone. It asks here without leaving its own page, so nothing depends on one app
 * being allowed to open a window of the other, and it can ask again while the library starts. Only the real player gets an
 * answer (see [PlayerTrust]).
 *
 * `people` lists who has an account, `link` (with the id of one of them) gives that person's link.
 */
class PlayerLinkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context?.applicationContext ?: return null
        // The system vouches for the uid; the name of the package is only looked up from it.
        val callers = ctx.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if (callers.none { PlayerTrust.isPlayer(ctx, it) }) return LocalLink.failure("caller")
        // What follows starts services and reads files, which is this app's own right and not the caller's.
        val identity = Binder.clearCallingIdentity()
        return try {
            when (method) {
                "people" -> {
                    val waits = LocalLink.wake(ctx)
                    val all = LocalLink.people(ctx)
                    val list = JSONArray(all.map { JSONObject().put("id", it.id).put("name", it.username).put("admin", it.isAdmin) })
                    Bundle().apply {
                        putString("people", list.toString())
                        (waits ?: LocalLink.NO_USER.takeIf { all.isEmpty() })?.let { putString(LocalLink.ERROR, it) }
                    }
                }
                "link" -> LocalLink.people(ctx).firstOrNull { it.id == arg }?.let { LocalLink.of(ctx, it) } ?: LocalLink.failure(LocalLink.NO_USER)
                else -> null
            }
        } catch (_: Exception) {
            LocalLink.failure("failed")
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
