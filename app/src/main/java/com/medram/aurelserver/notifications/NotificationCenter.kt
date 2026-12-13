package com.medram.aurelserver.notifications

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The app's notification list (the bell at the top of every screen). Anything in the app can [post] from any
 * thread; screens listen for changes and re-read the list on the main thread.
 */
object NotificationCenter {
    const val DOWNLOAD = "download"
    const val IMPORT = "import"
    const val SERVICE = "service"
    const val UPDATE = "update"
    const val NETWORK = "network"

    private var store: NoticeStore? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    private fun store(ctx: Context): NoticeStore =
        store ?: NoticeStore(File(ctx.applicationContext.filesDir, "notifications.json")).also { store = it }

    /** [title] is an English UI string (translated when shown); [text] is a name or detail, shown as it is. */
    @JvmStatic
    @JvmOverloads
    fun post(ctx: Context, kind: String, title: String, text: String = "") {
        if (kind != UPDATE) return
        val added = try { store(ctx).add(kind, title, text, System.currentTimeMillis()) } catch (_: Throwable) { null }
        if (added != null) changed()
    }

    @JvmStatic fun all(ctx: Context): List<Notice> {
        val now = System.currentTimeMillis()
        val notices = store(ctx).all()
        notices.filter { it.kind != UPDATE || now - it.timeMs >= 86_400_000L }.forEach { store(ctx).remove(it.id) }
        return store(ctx).all()
    }
    @JvmStatic fun unread(ctx: Context): Int = all(ctx).count { !it.read }

    @JvmStatic fun markAllRead(ctx: Context) { store(ctx).markAllRead(); changed() }
    @JvmStatic fun markRead(ctx: Context, id: Long) { store(ctx).markRead(id); changed() }
    @JvmStatic fun remove(ctx: Context, id: Long) { store(ctx).remove(id); changed() }
    @JvmStatic fun clear(ctx: Context) { store(ctx).clear(); changed() }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        main.post { for (l in listeners) runCatching { l() } }
    }
}
