package com.medram.aurelserver.ui.page

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.medram.aurelserver.services.ArrMessages
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.PosterCache
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.shell.HeaderAction
import com.termux.R
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Base of every service screen (Library, Sonarr, Radarr, Prowlarr, Transmission), drawn in Compose with the
 * pieces of the Downloads screen. A screen loads its data off the UI thread ([async]) and shows a [Page] ([show]);
 * the first [primaryCount] sections sit in a segmented bar, the others open from the "More" sheet (settings button
 * in the app header) under a back bar. Sheets and confirmations are Compose bottom sheets and dialogs.
 */
abstract class PageScreen<A : Any>(
    protected val act: Activity,
    protected val sectionNames: Array<String>,
    protected val primaryCount: Int = sectionNames.size,
) {
    protected val main = Handler(Looper.getMainLooper())

    var section by mutableIntStateOf(0)
        protected set

    /** Bumped on every navigation: async results from an older generation are dropped. */
    protected var gen = 0

    var screen by mutableStateOf(Page(listOf(Block.Loading("Loading…"))))
        private set
    internal val sheets = mutableStateListOf<Sheet>()
    var dialog by mutableStateOf<Dialog?>(null)
        internal set

    private var tickerOn = false
    private var lastOpenMs = 0L
    private var starting = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!tickerOn) return
            if (!wantsTick() || !isLive()) {
                stopTicker()
                return
            }
            onTick()
            main.postDelayed(this, tickMs)
        }
    }

    val root: FrameLayout = object : FrameLayout(act) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            syncTicker()
        }

        override fun onDetachedFromWindow() {
            stopTicker()
            onDetached()
            super.onDetachedFromWindow()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            syncTicker()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            syncTicker()
        }
    }

    init {
        root.setBackgroundColor(AppTheme.bg())
        val cv = ComposeView(act)
        cv.setContent { JxTheme { PageHost(this) } }
        root.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun getView(): View = root

    protected abstract fun api(): A

    /** Reloads what is on screen. */
    abstract fun refresh()

    /** Returns true when the back press was handled inside the screen. */
    abstract fun onBack(): Boolean

    /** Called before a new section is shown: drop detail / paging state. */
    protected open fun onLeaveSection() {}

    /** A detail page is open (the section bar is hidden and the back bar shows). */
    protected open fun inDetail(): Boolean = false

    protected open fun onDetached() {}

    // ================================================================== navigation

    /** Refresh, and "More" when some sections are not in the segmented bar. */
    open fun headerActions(): List<HeaderAction> {
        val a = arrayListOf(HeaderAction(R.drawable.ic_refresh, "Refresh", Runnable { refresh() }))
        if (primaryCount < sectionNames.size) a.add(HeaderAction(R.drawable.ic_tune, "More", Runnable { openMore() }))
        return a
    }

    /** Icon of a section in the "More" sheet. */
    protected open fun sectionIcon(i: Int): Int = R.drawable.ic_view_list

    /** Title of a section page; pages past [sectionNames] (opened from elsewhere) override it. */
    protected open fun sectionTitle(i: Int): String = sectionNames.getOrElse(i) { "" }

    fun openMore() {
        if (primaryCount >= sectionNames.size) return
        val s = Sheet("More")
        s.blocks = (primaryCount until sectionNames.size).map { i ->
            Block.Option(sectionIcon(i), sectionNames[i], selected = i == section && !inDetail()) {
                s.dismiss()
                go(i)
            }
        }
        s.show()
    }

    /** The back bar above a detail or secondary page. */
    open fun onBackBar() {
        onBack()
    }

    internal fun primaryLabels(): List<String> =
        if (primaryCount > 1 && section < primaryCount && !inDetail()) sectionNames.take(primaryCount) else emptyList()

    internal fun backTitle(): String? = if (section >= primaryCount && !inDetail()) sectionTitle(section) else null

    internal fun pickSection(i: Int) {
        if (i == section && !inDetail()) return
        go(i)
    }

    protected fun go(s: Int) {
        onLeaveSection()
        section = s
        refresh()
    }

    // ================================================================== pages

    protected fun show(blocks: List<Block>, summary: Block.Summary? = null, toolbar: Toolbar? = null, back: String? = null, key: Any? = null) {
        screen = Page(blocks, summary, toolbar, back, key ?: "s$section")
    }

    protected fun showLoading(what: String) = show(listOf(Block.Loading(what)))

    protected fun showEmpty(title: String, message: String?, icon: Int = 0) = show(listOf(Block.Empty(title, message, icon)))

    protected fun errorBlock(title: String, message: String?, retry: Boolean = true): Block =
        Block.Failure(title, message, if (retry) listOf(Act("Retry", PillStyle.OUTLINE) { refresh() }) else emptyList())

    /**
     * "Service is not running" with a Start button that starts it and reloads the screen once [isUp] answers
     * (polled for up to [timeoutMs]).
     */
    protected fun offlineBlock(serviceId: String, isUp: () -> Boolean, timeoutMs: Long = 120_000L): Block =
        Block.Failure(
            F.tf("{0} is off", ServiceLooks.fullName(serviceId)),
            "Start it here. This page opens as soon as it answers.",
            listOf(
                Act(if (starting) "Starting…" else "Start", PillStyle.PRIMARY, key = "start-$serviceId", enabled = !starting) {
                    startService(serviceId, isUp, timeoutMs)
                },
                Act("Retry", PillStyle.OUTLINE) { refresh() },
            ),
        )

    private fun startService(id: String, isUp: () -> Boolean, timeoutMs: Long) {
        if (starting) return
        starting = true
        busyKeys["start-$id"] = true
        try {
            MediaServiceManager.getInstance(act.applicationContext).startService(id)
        } catch (t: Throwable) {
            starting = false
            busyKeys.remove("start-$id")
            toast(F.firstLine(t))
            return
        }
        try {
            SLOW.execute {
                val end = System.currentTimeMillis() + timeoutMs
                var up = false
                while (System.currentTimeMillis() < end && !dead()) {
                    if (try { isUp() } catch (t: Throwable) { false }) {
                        up = true
                        break
                    }
                    try { Thread.sleep(1500) } catch (e: InterruptedException) { break }
                }
                if (up) try { Thread.sleep(1500) } catch (ignored: InterruptedException) {}
                main.post {
                    starting = false
                    busyKeys.remove("start-$id")
                    if (dead()) return@post
                    if (!up) toast(F.tf("{0} has not started yet. Its state is in Settings > Start & stop services.", F.tr(ServiceLooks.title(id))))
                    PosterCache.forgetFailures()
                    refresh()
                }
            }
        } catch (e: RejectedExecutionException) {
            starting = false
            busyKeys.remove("start-$id")
        }
    }

    /** Health panel (Sonarr, Radarr and Prowlarr report the same shape). */
    protected fun healthPanel(health: List<JSONObject>): Block.Panel {
        val rows = ArrayList<Block>()
        if (health.isEmpty()) rows.add(Block.Item("No problems detected".let { F.tr(it) }, tag = Tag("OK", AppTheme.success())))
        health.forEach { h ->
            val (label, color) = when (h.optString("type", "").lowercase(Locale.ROOT)) {
                "error" -> "Error" to AppTheme.danger()
                "warning" -> "Warning" to AppTheme.warning()
                else -> "Notice" to AppTheme.accent()
            }
            rows.add(Block.Item(ArrMessages.plain(h.optString("message", "")), tag = Tag(label, color), titleLines = 4))
        }
        return Block.Panel("Health", rows)
    }

    protected fun poster(key: String?, loader: (Int) -> Bitmap?): Poster = Poster(key, loader)

    // ================================================================== live ticker

    protected open val tickMs: Long = 5000L
    protected open fun wantsTick(): Boolean = false
    protected open fun onTick() {}

    /** On screen and in the foreground. */
    protected fun isLive(): Boolean =
        root.isAttachedToWindow && root.windowVisibility == View.VISIBLE && root.isShown && !dead()

    protected fun syncTicker() {
        if (wantsTick() && isLive()) {
            if (!tickerOn) {
                tickerOn = true
                main.removeCallbacks(ticker)
                main.postDelayed(ticker, tickMs)
            }
        } else {
            stopTicker()
        }
    }

    protected fun stopTicker() {
        tickerOn = false
        main.removeCallbacks(ticker)
    }

    // ================================================================== async

    protected fun dead(): Boolean = act.isFinishing || act.isDestroyed

    /**
     * Runs [job] off the UI thread and delivers the result on it (dropped when the activity is gone).
     * Errors go to [err], or to a toast. [slow] work (interactive search, add, delete) uses its own pool so it
     * never holds up screen loads.
     */
    protected fun <T> async(job: (A) -> T, err: ((Throwable) -> Unit)? = null, slow: Boolean = false, ok: (T) -> Unit) {
        val ex: ExecutorService = if (slow) SLOW else IO
        try {
            ex.execute {
                var res: T? = null
                var fail: Throwable? = null
                try {
                    res = job(api())
                } catch (t: Throwable) {
                    fail = t
                }
                main.post {
                    if (dead()) return@post
                    val f = fail
                    @Suppress("UNCHECKED_CAST")
                    if (f == null) ok(res as T) else if (err != null) err(f) else toast(errorText(f))
                }
            }
        } catch (e: RejectedExecutionException) {
            // shutting down
        }
    }

    /**
     * Runs a one-shot command; the button named [key] shows a spinner until it finishes (a second tap is ignored),
     * then the outcome is toasted.
     */
    protected fun action(key: String?, okMsg: String?, after: (() -> Unit)? = null, slow: Boolean = false, job: (A) -> Unit) {
        if (key != null) {
            if (busyKeys[key] == true) return
            busyKeys[key] = true
        }
        async({ api -> job(api) }, { t ->
            if (key != null) busyKeys.remove(key)
            toast(errorText(t))
        }, slow) {
            if (key != null) busyKeys.remove(key)
            if (okMsg != null) toast(okMsg)
            after?.invoke()
        }
    }

    protected fun isBusy(key: String): Boolean = busyKeys[key] == true

    protected fun setBusy(key: String, on: Boolean) {
        if (on) busyKeys[key] = true else busyKeys.remove(key)
    }

    /** Readable one-line message for a failure; screens refine it for their service. */
    protected open fun errorText(t: Throwable): String = F.firstLine(t)

    protected fun toast(s: String?) {
        if (s.isNullOrEmpty() || dead()) return
        val text = F.tr(s)
        Toast.makeText(act, text, if (text.length > 60) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /** Swallows a second tap that arrives while a sheet is opening. */
    protected fun debounce(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastOpenMs < 600) return true
        lastOpenMs = now
        return false
    }

    // ================================================================== sheets and dialogs

    /** A bottom sheet: title, optional subtitle, blocks and buttons. Its content can change while it is open. */
    inner class Sheet(val title: String?, val subtitle: String? = null) {
        var blocks by mutableStateOf<List<Block>>(emptyList())
        var buttons by mutableStateOf<List<Act>>(emptyList())
        /** Blocks above the list that stay in place while it scrolls (filters). */
        var header by mutableStateOf<List<Block>>(emptyList())
        private var dismissed: (() -> Unit)? = null

        val isShowing: Boolean get() = sheets.contains(this)

        fun show(): Sheet {
            if (!isShowing) sheets.add(this)
            return this
        }

        fun dismiss() {
            if (sheets.remove(this)) dismissed?.invoke()
        }

        fun onDismiss(r: () -> Unit): Sheet {
            dismissed = r
            return this
        }

        /** Cancel plus [positive]. */
        fun confirmButtons(positive: String, destructive: Boolean = false, key: String? = null, cancel: String = "Cancel", onYes: () -> Unit) {
            buttons = listOf(
                Act(cancel, PillStyle.OUTLINE) { dismiss() },
                Act(positive, if (destructive) PillStyle.DANGER else PillStyle.PRIMARY, key = key) { onYes() },
            )
        }
    }

    class Dialog(val title: String, val message: String, val positive: String, val destructive: Boolean, val onYes: (() -> Unit)?)

    protected fun confirm(title: String, message: String, positive: String, destructive: Boolean = false, onYes: () -> Unit) {
        dialog = Dialog(title, message, positive, destructive, onYes)
    }

    protected fun info(title: String, message: String) {
        dialog = Dialog(title, message, "Close", false, null)
    }

    /** Single-choice list; the current item is ticked. */
    protected fun choose(title: String, items: List<String>, selected: Int, cb: (Int) -> Unit) {
        val s = Sheet(title)
        s.blocks = items.mapIndexed { i, item ->
            Block.Option(if (i == selected) R.drawable.ic_check_all else R.drawable.ic_view_list, item, selected = i == selected) {
                s.dismiss()
                cb(i)
            }
        }
        s.show()
    }

    /** Multi-choice list with switches; [checked] is updated only when the user taps Done. */
    protected fun chooseMany(title: String, items: List<String>, checked: BooleanArray, onDone: () -> Unit) {
        val s = Sheet(title)
        val work = items.indices.map { mutableStateOf(checked[it]) }
        s.blocks = items.mapIndexed { i, item -> Block.Toggle(item, null, work[i]) }
        s.buttons = listOf(Act("Done", PillStyle.PRIMARY) {
            work.forEachIndexed { i, st -> checked[i] = st.value }
            s.dismiss()
            onDone()
        })
        s.show()
    }

    /** Action list: each entry is a label and what it does; destructive entries are red. */
    protected fun actions(title: String, subtitle: String?, items: List<Triple<String, Boolean, () -> Unit>>) {
        val s = Sheet(title, subtitle)
        s.blocks = items.map { (label, destructive, run) ->
            Block.Option(if (destructive) R.drawable.ic_trash else R.drawable.ic_bolt, label, danger = destructive) {
                s.dismiss()
                run()
            }
        }
        s.show()
    }

    protected fun copy(label: String, text: String) {
        try {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            toast("Copied")
        } catch (ignored: Throwable) {}
    }

    protected fun readClipboard(): String = try {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(act)?.toString()?.trim() ?: ""
    } catch (t: Throwable) {
        ""
    }

    companion object {
        private fun pool(name: String, n: Int): ThreadPoolExecutor =
            ThreadPoolExecutor(n, n, 20, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
                Thread(r, name).apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }

        /** Screen loads and quick commands. */
        private val IO: ThreadPoolExecutor = pool("screen-io", 4)

        /** Interactive search, adds, deletes, start-and-wait: never blocks the loads. */
        private val SLOW: ThreadPoolExecutor = pool("screen-slow", 3)

        /** Buttons whose job is running (by [Act.key]). */
        internal val busyKeys = mutableStateMapOf<String, Boolean>()
    }
}
