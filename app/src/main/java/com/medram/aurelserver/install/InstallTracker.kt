package com.medram.aurelserver.install

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The service install that is running now, if any. The progress dialog can be hidden while the install goes on;
 * the top bar (next to the update bar) reads this, and an app update cannot be installed until it is over.
 * Written from any thread, listeners run on the main thread.
 */
object InstallTracker {
    class Snapshot(val title: String, val message: String, val percent: Int)

    @Volatile var current: Snapshot? = null
        private set
    @Volatile private var cancelAction: Runnable? = null
    private val listeners = CopyOnWriteArrayList<Runnable>()
    private val main = Handler(Looper.getMainLooper())

    val active: Boolean get() = current != null

    fun addListener(l: Runnable) { listeners.addIfAbsent(l) }
    fun removeListener(l: Runnable) { listeners.remove(l) }

    private fun changed() { main.post { listeners.forEach { runCatching { it.run() } } } }

    fun begin(title: String, cancel: Runnable?) {
        cancelAction = cancel
        current = Snapshot(title, "", 0)
        changed()
    }

    fun update(title: String? = null, message: String? = null, percent: Int? = null) {
        val c = current ?: return
        val next = Snapshot(title ?: c.title, message ?: c.message, percent ?: c.percent)
        // the bar only redraws when something it shows changed
        if (next.title == c.title && next.message == c.message && next.percent == c.percent) return
        current = next
        changed()
    }

    fun end() {
        if (current == null) return
        current = null
        cancelAction = null
        changed()
    }

    fun cancel() { cancelAction?.run() }
}
