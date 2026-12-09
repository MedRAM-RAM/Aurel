package com.jellyarr.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.Retheme
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiStyle
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.ui.shell.HeaderAction
import com.termux.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Base of every service browser tab (Library, Sonarr, Radarr, Prowlarr, Transmission).
 *
 * One layout for all of them, the same as the Downloads tab: the page title is the app header's, so a screen
 * starts with one status line (live subtitle, refresh button and an optional primary action), then a segmented
 * section bar (scrolling sideways when there are many sections) and a scrolling content column. One dialog style ([Sheet]), one set of
 * loading / empty / error / "service not running" states, one way to run network calls off the UI thread, and a
 * live ticker that only runs while the tab is on screen and the app is in the foreground.
 *
 * Threads: two small pools shared by all screens whose threads exit after 20 s idle, instead of two to four
 * permanent pools per tab.
 */
abstract class ServiceScreen<A : Any>(
    protected val act: Activity,
    title: String,
    private val defaultSubtitle: String,
    private val sectionNames: Array<String>,
    /**
     * How many of the sections (the first ones) sit in the segmented bar; the others are listed in the "More" sheet,
     * opened by the settings button in the app header, and open under a back row.
     */
    private val primaryCount: Int = sectionNames.size,
) {

    protected val main = Handler(Looper.getMainLooper())
    val root: LinearLayout
    protected val headerSub: TextView
    private val headerActions: LinearLayout
    private val navChips: List<TextView>
    private val navBar: View?
    private val backRow: LinearLayout
    private val backLabel: TextView
    private val body: FrameLayout
    private val toolbarHost: FrameLayout
    private var toolbarOffset = 0
    protected val scroll: ScrollView
    protected val content: LinearLayout

    /** Current section (index into the chip names). */
    protected var section = 0

    /** Bumped on every navigation: async results from an older generation are dropped. */
    protected var gen = 0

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

    init {
        root = object : LinearLayout(act) {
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
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(AppTheme.bg())

        headerActions = UiKit.row(act)
        val bar = UiKit.row(act)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(16), dp(8), dp(16), dp(8))
        headerSub = UiKit.singleLine(UiKit.caption(act, F.tr(defaultSubtitle)))
        bar.addView(headerSub, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(headerActions)
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        // Up to four sections share the width; more scroll sideways, each cell as wide as its label.
        val scrolling = primaryCount > 4
        val seg = UiKit.row(act)
        seg.setPadding(dp(16), 0, dp(16), dp(10))
        navChips = sectionNames.take(primaryCount).mapIndexed { i, name ->
            UiKit.segment(act, F.tr(name), i == section).also { c ->
                c.setOnClickListener { onChipTapped(i) }
                val lp = if (scrolling) LinearLayout.LayoutParams(-2, dp(40)) else LinearLayout.LayoutParams(0, dp(40), 1f)
                if (i > 0) lp.marginStart = dp(6)
                if (scrolling) c.minimumWidth = dp(76)
                seg.addView(c, lp)
            }
        }
        navBar = if (primaryCount > 1) (if (scrolling) UiKit.chipScroller(act, seg) else seg) else null
        if (navBar != null) root.addView(navBar, LinearLayout.LayoutParams(-1, -2))

        // Under a section from the "More" sheet: a back row with its name instead of the segmented bar.
        backRow = UiKit.row(act)
        backRow.gravity = Gravity.CENTER_VERTICAL
        backRow.setPadding(dp(8), 0, dp(16), dp(6))
        backRow.visibility = View.GONE
        val backIcon = ImageView(act)
        backIcon.setImageResource(R.drawable.ic_back)
        backIcon.scaleType = ImageView.ScaleType.CENTER
        backIcon.contentDescription = F.tr("Back")
        Retheme.tint(backIcon) { AppTheme.text() }
        backLabel = UiKit.text(act, "", 16f, AppTheme.text(), UiKit.BOLD)
        backRow.addView(backIcon, LinearLayout.LayoutParams(dp(44), dp(44)))
        backRow.addView(backLabel, LinearLayout.LayoutParams(0, -2, 1f))
        backRow.setOnClickListener { onBackRow() }
        root.addView(backRow, LinearLayout.LayoutParams(-1, -2))

        scroll = ScrollView(act)
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        content = UiKit.column(act)
        content.setPadding(dp(16), dp(2), dp(16), dp(28))
        scroll.addView(content, ViewGroup.LayoutParams(-1, -2))

        // The toolbar (search, view switch, filters) floats over the top of the list: it slides away while the list
        // scrolls down and returns as soon as it scrolls up.
        body = FrameLayout(act)
        body.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        toolbarHost = FrameLayout(act)
        toolbarHost.visibility = View.GONE
        body.addView(toolbarHost, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        toolbarHost.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (toolbarHost.visibility == View.VISIBLE) content.setPadding(dp(16), (bottom - top) + dp(4), dp(16), dp(28))
        }
        scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            val h = toolbarHost.height
            if (toolbarHost.visibility != View.VISIBLE || h == 0) return@setOnScrollChangeListener
            toolbarOffset = if (y <= 0) 0 else (toolbarOffset - (y - oldY)).coerceIn(-h, 0)
            toolbarHost.translationY = toolbarOffset.toFloat()
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Puts [v] (or nothing) in the floating toolbar over the list. */
    protected fun setToolbar(v: View?) {
        toolbarHost.removeAllViews()
        toolbarOffset = 0
        toolbarHost.translationY = 0f
        if (v == null) {
            toolbarHost.visibility = View.GONE
            content.setPadding(dp(16), dp(2), dp(16), dp(28))
            return
        }
        toolbarHost.setBackgroundColor(AppTheme.bg())
        toolbarHost.addView(v, FrameLayout.LayoutParams(-1, -2))
        toolbarHost.visibility = View.VISIBLE
        toolbarHost.requestLayout()
    }

    // ================================================================== contract

    fun getView(): View = root

    /** The service client; called on a background thread. */
    protected abstract fun api(): A

    /** Reloads what is on screen. */
    abstract fun refresh()

    /** The buttons this screen puts in the app header; refresh by default. */
    open fun headerActions(): List<HeaderAction> {
        val a = arrayListOf(HeaderAction(R.drawable.ic_refresh, "Refresh", Runnable { refresh() }))
        if (primaryCount < sectionNames.size) a.add(HeaderAction(R.drawable.ic_tune, "More", Runnable { openMore() }))
        return a
    }

    /** Icon of a section in the "More" sheet. */
    protected open fun sectionIcon(i: Int): Int = R.drawable.ic_view_list

    private fun openMore() {
        if (primaryCount >= sectionNames.size) return
        val s = Sheet("More")
        for (i in primaryCount until sectionNames.size) {
            val r = UiKit.row(act)
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding(dp(4), dp(10), dp(4), dp(10))
            r.background = UiKit.rowRipple(act)
            val ic = ImageView(act)
            ic.setImageResource(sectionIcon(i))
            Retheme.tint(ic) { AppTheme.accent() }
            ic.scaleType = ImageView.ScaleType.CENTER
            r.addView(ic, LinearLayout.LayoutParams(dp(40), dp(40)))
            r.addView(UiKit.text(act, F.tr(sectionNames[i]), 15f, AppTheme.text(), UiKit.MEDIUM),
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            r.setOnClickListener { s.dismiss(); go(i) }
            s.add(r)
        }
        s.show()
    }

    /** Returns true when the back press was handled inside the tab. */
    abstract fun onBack(): Boolean

    /** Called before a new section is shown: drop detail / paging state. */
    protected open fun onLeaveSection() {}

    /** Whether the current screen is a detail page (chip taps then return to the list). */
    protected open fun inDetail(): Boolean = false

    /** Drop references to views of the screen that is being replaced. */
    protected open fun clearRefs() {}

    protected open fun onDetached() {}

    // ================================================================== navigation

    private fun onChipTapped(i: Int) {
        if (i == section && !inDetail()) {
            scroll.smoothScrollTo(0, 0)
            return
        }
        go(i)
    }

    protected fun go(s: Int) {
        onLeaveSection()
        section = s
        scroll.scrollTo(0, 0)
        refresh()
    }

    /** Title of a section page; pages past [sectionNames] (opened from elsewhere) override it. */
    protected open fun sectionTitle(i: Int): String = sectionNames.getOrElse(i) { "" }

    /** The back row above a secondary section. */
    protected open fun onBackRow() = go(0)

    protected fun renderNav() {
        navChips.forEachIndexed { i, c -> UiKit.styleSegment(act, c, i == section) }
        val primary = section < primaryCount
        navBar?.visibility = if (primary) View.VISIBLE else View.GONE
        backRow.visibility = if (primary) View.GONE else View.VISIBLE
        if (!primary) setText(backLabel, F.tr(sectionTitle(section)))
        setToolbar(null)
    }

    /** Replaces the subtitle under the page title (falls back to the default one). */
    protected fun setSubtitle(s: String?) {
        setText(headerSub, if (s.isNullOrBlank()) F.tr(defaultSubtitle) else s)
    }

    /** Adds a primary action next to the refresh button (e.g. "Add movie"). */
    protected fun addHeaderAction(label: String, onClick: () -> Unit): Button {
        val b = compact(UiKit.tonal(act, F.tr(label)) { if (!debounce()) onClick() })
        val lp = LinearLayout.LayoutParams(-2, dp(38))
        lp.marginStart = dp(8)
        headerActions.addView(b, lp)
        return b
    }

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

    /** Runs a one-shot command with [trigger] disabled until it finishes, then toasts the outcome. */
    protected fun action(trigger: View?, okMsg: String?, after: (() -> Unit)? = null, slow: Boolean = false, job: (A) -> Unit) {
        if (trigger != null && !trigger.isEnabled) return
        setBusy(trigger, true)
        async({ api -> job(api) }, { t ->
            setBusy(trigger, false)
            toast(errorText(t))
        }, slow) {
            setBusy(trigger, false)
            if (okMsg != null) toast(okMsg)
            after?.invoke()
        }
    }

    /** Readable one-line message for a failure; screens refine it for their service. */
    protected open fun errorText(t: Throwable): String = F.firstLine(t)

    protected fun toast(s: String?) {
        if (s.isNullOrEmpty() || dead()) return
        val text = F.tr(s)
        Toast.makeText(act, text, if (text.length > 60) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /** Swallows a second tap that arrives while a dialog is opening. */
    protected fun debounce(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastOpenMs < 600) return true
        lastOpenMs = now
        return false
    }

    // ================================================================== states

    protected fun showState(v: View) {
        content.removeAllViews()
        clearRefs()
        content.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    protected fun showLoading(what: String) = showState(UiKit.loading(act, F.tr(what)))

    protected fun showEmpty(title: String, message: String?) = showState(UiKit.empty(act, F.tr(title), message?.let { F.tr(it) }))

    protected fun errorCard(title: String, message: String?, retry: Boolean = true): LinearLayout =
        UiKit.error(act, F.tr(title), message?.let { F.tr(it) }, F.tr("Retry"), if (retry) View.OnClickListener { refresh() } else null)
            as LinearLayout

    /**
     * "Service is not running" card with a Start button that starts it and reloads the screen once [isUp] answers
     * (polled for up to [timeoutMs]).
     */
    protected fun offlineCard(serviceId: String, name: String, isUp: () -> Boolean, timeoutMs: Long = 120_000L): View {
        val card = UiKit.error(act, F.tf("{0} is not running", name),
            F.tf("Start {0} here or from the Services tab. This screen loads as soon as it is up.", name), null, null)
            as LinearLayout
        val start = UiKit.primary(act, F.tr(if (starting) "Starting…" else F.tf("Start {0}", name)), null)
        if (starting) setBusy(start, true)
        start.setOnClickListener { startService(start, serviceId, name, isUp, timeoutMs) }
        card.addView(UiKit.buttonRow(act, start, UiKit.outline(act, F.tr("Retry")) { refresh() }))
        return card
    }

    private fun startService(b: Button, id: String, name: String, isUp: () -> Boolean, timeoutMs: Long) {
        if (starting) return
        starting = true
        setBusy(b, true)
        b.text = F.tr("Starting…")
        try {
            MediaServiceManager.getInstance(act.applicationContext).startService(id)
        } catch (t: Throwable) {
            starting = false
            setBusy(b, false)
            b.text = F.tf("Start {0}", name)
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
                    if (dead()) return@post
                    if (!up) toast(F.tf("{0} has not started yet. Check the Services tab.", name))
                    PosterCache.forgetFailures()
                    refresh()
                }
            }
        } catch (e: RejectedExecutionException) {
            starting = false
        }
    }

    // ================================================================== dialogs

    /** The one dialog style of the service screens: rounded card, title, optional subtitle, scrolling body. */
    inner class Sheet(title: String?, subtitle: String? = null) {
        val box: LinearLayout = UiKit.column(act)
        private val dialog: AlertDialog
        private var dismissed: (() -> Unit)? = null

        init {
            box.setPadding(dp(20), dp(18), dp(20), dp(16))
            if (title != null) {
                val t = UiKit.title(act, F.tr(title))
                t.maxLines = 3
                t.ellipsize = TextUtils.TruncateAt.END
                box.addView(t)
            }
            if (!subtitle.isNullOrEmpty()) {
                val st = UiKit.caption(act, subtitle)
                st.maxLines = 2
                st.ellipsize = TextUtils.TruncateAt.END
                st.setPadding(0, dp(2), 0, 0)
                box.addView(st)
            }
            if (title != null || !subtitle.isNullOrEmpty()) box.addView(UiKit.space(act, 10))
            val sv = ScrollView(act)
            sv.addView(box, ViewGroup.LayoutParams(-1, -2))
            dialog = AlertDialog.Builder(act).setView(I18n.attach(sv)).create()
            dialog.window?.setBackgroundDrawable(
                InsetDrawable(UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD), dp(16))
            )
            dialog.setOnDismissListener { dismissed?.invoke() }
        }

        fun add(v: View, lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)): Sheet {
            box.addView(v, lp)
            return this
        }

        fun onDismiss(r: () -> Unit): Sheet {
            dismissed = r
            return this
        }

        val isShowing: Boolean get() = dialog.isShowing

        fun show(): Sheet {
            if (!dead()) try { dialog.show() } catch (ignored: Throwable) {}
            return this
        }

        fun dismiss() {
            try { dialog.dismiss() } catch (ignored: Throwable) {}
        }

        /** Cancel / confirm buttons at the bottom of the sheet. */
        fun buttons(positive: String, destructive: Boolean = false, cancel: String = "Cancel", onYes: () -> Unit): Button {
            val no = UiKit.outline(act, F.tr(cancel)) { dismiss() }
            val l = View.OnClickListener { onYes() }
            val yes = if (destructive) UiKit.danger(act, F.tr(positive), l) else UiKit.primary(act, F.tr(positive), l)
            box.addView(UiKit.buttonRow(act, no, yes))
            return yes
        }
    }

    protected fun confirm(title: String, message: String, positive: String, destructive: Boolean = false, onYes: () -> Unit) {
        val s = Sheet(title)
        s.add(UiKit.body(act, F.tr(message)))
        s.buttons(positive, destructive) {
            s.dismiss()
            onYes()
        }
        s.show()
    }

    protected fun info(title: String, message: String) {
        val s = Sheet(title)
        val t = UiKit.body(act, message)
        t.setTextIsSelectable(true)
        s.add(t)
        s.box.addView(UiKit.buttonRow(act, UiKit.outline(act, F.tr("Close")) { s.dismiss() }))
        s.show()
    }

    /** Single-choice list; the current item is ticked. */
    protected fun choose(title: String, items: List<String>, selected: Int, cb: (Int) -> Unit) {
        val s = Sheet(title)
        items.forEachIndexed { i, item ->
            val sel = i == selected
            val row = UiKit.text(act, (if (sel) "✓  " else "") + F.tr(item), 14f,
                if (sel) AppTheme.accent() else AppTheme.text(), if (sel) UiKit.BOLD else UiKit.MEDIUM)
            row.setPadding(dp(12), dp(12), dp(12), dp(12))
            row.background = UiKit.rowRipple(act)
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener {
                s.dismiss()
                cb(i)
            }
            s.add(row)
        }
        s.show()
    }

    /** Multi-choice list with check boxes; [checked] is updated only when the user taps Done. */
    protected fun chooseMany(title: String, items: List<String>, checked: BooleanArray, onDone: () -> Unit) {
        val s = Sheet(title)
        val work = checked.clone()
        items.forEachIndexed { i, item ->
            val row = UiKit.text(act, "", 14f, AppTheme.text(), UiKit.MEDIUM)
            fun paint() {
                row.text = (if (work[i]) "☑  " else "☐  ") + F.tr(item)
                row.setTextColor(if (work[i]) AppTheme.accent() else AppTheme.text())
            }
            paint()
            row.setPadding(dp(12), dp(11), dp(12), dp(11))
            row.background = UiKit.rowRipple(act)
            row.isClickable = true
            row.setOnClickListener {
                work[i] = !work[i]
                paint()
            }
            s.add(row)
        }
        s.buttons("Done") {
            System.arraycopy(work, 0, checked, 0, checked.size)
            s.dismiss()
            onDone()
        }
        s.show()
    }

    /** Health card (Sonarr, Radarr, Prowlarr all report the same shape). */
    protected fun healthCard(health: List<org.json.JSONObject>): LinearLayout {
        val c = card()
        c.addView(overline("Health"))
        if (health.isEmpty()) {
            c.addView(UiKit.badge(act, F.tr("No problems detected"), AppTheme.success()), LinearLayout.LayoutParams(-2, -2))
        }
        health.forEachIndexed { i, h ->
            val (label, color) = when (h.optString("type", "").lowercase(java.util.Locale.ROOT)) {
                "error" -> "Error" to AppTheme.danger()
                "warning" -> "Warning" to AppTheme.warning()
                else -> "Notice" to AppTheme.accent()
            }
            val row = UiKit.column(act)
            row.setPadding(0, if (i == 0) 0 else dp(10), 0, 0)
            row.addView(UiKit.badge(act, F.tr(label), color), LinearLayout.LayoutParams(-2, -2))
            row.addView(UiKit.body(act, h.optString("message", "")).apply { setPadding(0, dp(4), 0, 0) })
            c.addView(row)
        }
        return c
    }

    /** Action list: each entry is a label and what it does; destructive entries are red. */
    protected fun actions(title: String, subtitle: String?, items: List<Triple<String, Boolean, () -> Unit>>) {
        val s = Sheet(title, subtitle)
        items.forEach { (label, destructive, run) ->
            val row = UiKit.text(act, F.tr(label), 14.5f, if (destructive) AppTheme.danger() else AppTheme.text(), UiKit.MEDIUM)
            row.setPadding(dp(12), dp(13), dp(12), dp(13))
            row.background = UiKit.rowRipple(act)
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener {
                s.dismiss()
                run()
            }
            s.add(row)
        }
        s.show()
    }

    // ================================================================== building blocks

    fun dp(v: Float): Int = UiKit.dp(act, v)
    fun dp(v: Int): Int = UiKit.dp(act, v.toFloat())

    protected fun card(): LinearLayout = UiKit.card(act)

    /** Card for a list of rows (rows bring their own padding). */
    protected fun listCard(): LinearLayout = UiKit.card(act).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }

    /** Tappable list row with a ripple. */
    protected fun listRow(): LinearLayout = UiKit.row(act).apply {
        setPadding(dp(12), dp(11), dp(12), dp(11))
        background = UiKit.rowRipple(act)
        isClickable = true
        isFocusable = true
    }

    protected fun separator(insetStartDp: Int = 12): View = View(act).apply {
        setBackgroundColor(AppTheme.outline())
        layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply {
            marginStart = dp(insetStartDp)
            marginEnd = dp(12)
        }
    }

    protected fun rowTitle(s: String?): TextView = UiKit.singleLine(UiKit.text(act, s ?: "", 14f, AppTheme.text(), UiKit.MEDIUM))

    protected fun rowMeta(s: String?): TextView =
        UiKit.singleLine(UiKit.caption(act, s ?: "")).apply { setPadding(0, dp(2), 0, 0) }

    protected fun textLp(start: Int = 12, end: Int = 8) = LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    protected fun posterLp(wDp: Int) = LinearLayout.LayoutParams(dp(wDp), dp(wDp * 1.5f))

    protected fun overline(s: String): TextView = UiKit.overline(act, F.tr(s))

    protected fun kv(key: String, value: String?): View = UiKit.kv(act, F.tr(key), F.orDash(value))

    protected fun kvMono(key: String, value: String?): View {
        val r = kv(key, value) as ViewGroup
        (r.getChildAt(1) as? TextView)?.apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }
        return r
    }

    protected fun compact(b: Button): Button {
        b.textSize = 12.5f
        b.minHeight = dp(32)
        b.minimumHeight = dp(32)
        b.setPadding(dp(12), 0, dp(12), 0)
        return b
    }

    /** Round outlined icon button (glyph), used for refresh and row menus. */
    protected fun iconButton(glyph: String, description: String, onClick: () -> Unit): TextView {
        val t = UiKit.text(act, glyph, 17f, AppTheme.text(), UiKit.BOLD)
        t.gravity = Gravity.CENTER
        t.includeFontPadding = false
        t.background = UiKit.pressable(act, AppTheme.card(), AppTheme.outline(), UiKit.R_PILL)
        t.contentDescription = description
        t.isClickable = true
        t.isFocusable = true
        t.setOnClickListener { onClick() }
        return t
    }

    /** Small "back" chip that starts detail pages. */
    protected fun backChip(label: String = "Back"): View {
        val back = UiKit.chip(act, "‹  " + F.tr(label), false)
        // through the activity, so a page opened from Discover goes back to Discover
        back.setOnClickListener { act.onBackPressed() }
        back.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) }
        return back
    }

    /** Search field that reports changes after a short pause (no re-render on every key). */
    protected fun searchField(hint: String, value: String, delayMs: Long = 180, onChange: (String) -> Unit): EditText {
        val e = UiKit.input(act, F.tr(hint))
        e.setText(value)
        e.setSelection(e.text.length)
        e.imeOptions = EditorInfo.IME_ACTION_DONE
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        var pending: Runnable? = null
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pending?.let { main.removeCallbacks(it) }
                val text = s?.toString() ?: ""
                val r = Runnable { onChange(text) }
                pending = r
                main.postDelayed(r, delayMs)
            }
        })
        return e
    }

    // ================================================================== list screens (same look as Downloads)

    protected class ListToolbar(val view: View, val segments: List<TextView>)

    /** A 44dp round icon button. */
    protected fun roundIcon(res: Int, desc: String, onClick: () -> Unit): ImageView {
        val b = ImageView(act)
        b.setImageResource(res)
        Retheme.tint(b) { AppTheme.textSecondary() }
        b.scaleType = ImageView.ScaleType.CENTER
        b.contentDescription = desc
        b.isClickable = true
        b.isFocusable = true
        b.background = UiKit.rowRipple(act)
        b.setOnClickListener { onClick() }
        return b
    }

    /** The card at the top of a list: a round icon, two big figures and a caption. */
    protected fun summaryCard(icon: Int, first: String, second: String, caption: String): View {
        val card = UiKit.card(act)
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        val disc = FrameLayout(act)
        disc.background = UiKit.shape(act, AppTheme.accentContainer(), 0, UiKit.R_PILL)
        val ic = ImageView(act)
        ic.setImageResource(icon)
        Retheme.tint(ic) { AppTheme.onAccentContainer() }
        disc.addView(ic, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        row.addView(disc, LinearLayout.LayoutParams(dp(52), dp(52)))
        val col = UiKit.column(act)
        val figures = UiKit.row(act)
        figures.addView(UiKit.singleLine(UiKit.text(act, first, 18f, AppTheme.text(), UiKit.BOLD).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }))
        figures.addView(UiKit.singleLine(UiKit.text(act, second, 18f, AppTheme.textSecondary(), UiKit.MEDIUM).apply { typeface = Typeface.MONOSPACE }),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
        col.addView(figures)
        col.addView(UiKit.singleLine(UiKit.caption(act, caption)).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        card.addView(row)
        return card
    }

    /**
     * What floats over a list: the search field, a sort button, the list / grid switch, and one segmented filter.
     * It slides away while the list scrolls down.
     */
    protected fun listToolbar(
        hint: String, query: String, onQuery: (String) -> Unit, onSort: (() -> Unit)?,
        grid: Boolean, onGrid: (() -> Unit)?, filters: Array<String> = emptyArray(), selected: () -> Int = { 0 },
        onPick: (Int) -> Unit = {},
    ): ListToolbar {
        val col = UiKit.column(act)
        col.setPadding(dp(16), dp(8), dp(16), dp(8))
        val bar = UiKit.row(act)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(searchField(hint, query, 180, onQuery), LinearLayout.LayoutParams(0, -2, 1f))
        if (onSort != null) {
            bar.addView(roundIcon(R.drawable.ic_sort, F.tr("Sort")) { onSort() }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(4) })
        }
        if (onGrid != null) {
            bar.addView(
                roundIcon(if (grid) R.drawable.ic_view_list else R.drawable.ic_view_grid, F.tr(if (grid) "List view" else "Grid view")) { onGrid() },
                LinearLayout.LayoutParams(dp(44), dp(44)).apply { if (onSort == null) marginStart = dp(4) },
            )
        }
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))
        val segRow = UiKit.row(act)
        segRow.setPadding(0, dp(8), 0, 0)
        val segs = ArrayList<TextView>()
        filters.forEachIndexed { i, l ->
            val c = UiKit.segment(act, F.tr(l), i == selected())
            c.setOnClickListener {
                if (selected() == i) return@setOnClickListener
                onPick(i)
                segs.forEachIndexed { j, x -> UiKit.styleSegment(act, x, j == selected()) }
            }
            segs.add(c)
            segRow.addView(c, LinearLayout.LayoutParams(0, dp(38), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        if (filters.isNotEmpty()) col.addView(segRow, LinearLayout.LayoutParams(-1, -2))
        return ListToolbar(col, segs)
    }

    /** Width in dp of one cell of a [gridOf] with [columns] columns. */
    protected fun gridCellDp(columns: Int = 3): Int {
        val m = act.resources.displayMetrics
        return ((m.widthPixels / m.density - 32f - 12f * (columns - 1)) / columns).toInt()
    }

    /** [cells] laid out in rows of [columns] equal cells. */
    protected fun gridOf(cells: List<View>, columns: Int = 3): View {
        val col = UiKit.column(act)
        for (chunk in cells.chunked(columns)) {
            val row = UiKit.row(act)
            chunk.forEachIndexed { i, v -> row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(12) }) }
            repeat(columns - chunk.size) { row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(12) }) }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        return col
    }

    /** A poster with its title and a line under it; [badge] sits in the poster's corner. */
    protected fun gridCell(img: ImageView, wDp: Int, title: String, sub: String, badge: View?, onClick: () -> Unit): View {
        val c = UiKit.column(act)
        val fl = FrameLayout(act)
        fl.addView(img, FrameLayout.LayoutParams(-1, dp(wDp * 1.5f)))
        if (badge != null) fl.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(6); marginEnd = dp(6)
        })
        c.addView(fl)
        c.addView(UiKit.singleLine(UiKit.text(act, title, 12.5f, AppTheme.text(), UiKit.MEDIUM)).apply { setPadding(0, dp(6), 0, 0) })
        c.addView(UiKit.singleLine(UiKit.caption(act, sub)))
        c.isClickable = true
        c.setOnClickListener { onClick() }
        return c
    }

    /** Row of filter chips; returns the chips so labels (counts) can be updated in place. */
    protected fun filterChips(parent: LinearLayout, labels: Array<String>, selected: () -> Int, onPick: (Int) -> Unit): List<TextView> {
        val row = UiKit.row(act)
        row.setPadding(0, dp(10), 0, dp(2))
        val chips = ArrayList<TextView>()
        labels.forEachIndexed { i, l ->
            val c = UiKit.chip(act, F.tr(l), i == selected())
            c.setOnClickListener {
                if (selected() == i) return@setOnClickListener
                onPick(i)
                chips.forEachIndexed { j, x -> UiKit.styleChip(act, x, j == i) }
            }
            chips.add(c)
            row.addView(c, UiKit.chipLp(act))
        }
        parent.addView(UiKit.chipScroller(act, row), LinearLayout.LayoutParams(-1, -2))
        return chips
    }

    /** Labelled text field appended to [parent]. */
    protected fun field(parent: LinearLayout, label: String, value: String?, mono: Boolean = false, inputType: Int = 0): EditText {
        val l = UiKit.caption(act, F.tr(label))
        l.setPadding(0, dp(12), 0, dp(6))
        parent.addView(l)
        val e = UiKit.input(act, "")
        e.setText(value ?: "")
        if (mono) e.typeface = Typeface.MONOSPACE
        if (inputType != 0) e.inputType = inputType
        parent.addView(e, LinearLayout.LayoutParams(-1, -2))
        return e
    }

    /** Label (+ hint) with a switch on the end, appended to [parent]. */
    protected fun switchRow(parent: LinearLayout, label: String, hint: String?, checked: Boolean): Switch {
        val row = UiKit.row(act)
        row.setPadding(0, dp(10), 0, dp(2))
        val tx = UiKit.column(act)
        tx.addView(UiKit.text(act, F.tr(label), 14f, AppTheme.text(), null))
        if (!hint.isNullOrEmpty()) {
            val h = UiKit.caption(act, F.tr(hint))
            h.setPadding(0, dp(2), 0, 0)
            tx.addView(h)
        }
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        val sw = UiStyle.newSwitch(act)
        sw.isChecked = checked
        UiStyle.styleSwitch(act, sw)
        row.addView(sw)
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        return sw
    }

    /** Value box that opens a choice list; [selected] holds the index and is updated. */
    protected fun pickField(parent: LinearLayout, label: String, options: List<String>, selected: IntArray, mono: Boolean = false, onPick: ((Int) -> Unit)? = null): TextView {
        val l = UiKit.caption(act, F.tr(label))
        l.setPadding(0, dp(12), 0, dp(6))
        parent.addView(l)
        val v = UiKit.text(act, options.getOrElse(selected[0]) { "—" } + "  ▾", 14f, AppTheme.text(), if (mono) Typeface.MONOSPACE else null)
        v.setPadding(dp(14), dp(11), dp(14), dp(11))
        v.background = UiKit.pressable(act, AppTheme.inner(), AppTheme.outline(), UiKit.R_INNER)
        v.isClickable = true
        v.setOnClickListener {
            choose(label, options, selected[0]) { i ->
                selected[0] = i
                v.text = options[i] + "  ▾"
                onPick?.invoke(i)
            }
        }
        parent.addView(v, LinearLayout.LayoutParams(-1, -2))
        return v
    }

    /** "Previous / page x of y / Next" bar. */
    protected fun pager(parent: LinearLayout, page: Int, totalRecords: Int, pageSize: Int, onPage: (Int) -> Unit) {
        val pages = maxOf(1, (totalRecords + pageSize - 1) / pageSize)
        if (pages <= 1) return
        val prev = UiKit.outline(act, F.tr("Previous")) { onPage(page - 1) }
        val next = UiKit.outline(act, F.tr("Next")) { onPage(page + 1) }
        prev.isEnabled = page > 1
        next.isEnabled = page < pages
        val label = UiKit.caption(act, F.tf("Page {0} of {1}", page, pages))
        label.gravity = Gravity.CENTER
        parent.addView(UiKit.buttonRow(act, prev, label, next))
    }

    /** Rounded 2:3 poster; [loader] runs off the UI thread through the shared [PosterCache]. */
    protected fun poster(key: String?, wDp: Int, loader: (Int) -> Bitmap?): ImageView {
        val iv = ImageView(act)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.background = UiKit.shape(act, AppTheme.inner(), 0, 8)
        iv.clipToOutline = true
        iv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (key.isNullOrEmpty()) return iv
        val px = dp(wDp) * 3 / 2
        val bucket = if (px <= 400) "s" else "l"
        PosterCache.bind(iv, "$bucket:$key") { loader(px) }
        return iv
    }

    protected fun copy(label: String, text: String) {
        try {
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            toast("Copied")
        } catch (ignored: Throwable) {}
    }

    /** Updates a [UiKit.progress] bar in place; returns the colour now applied. */
    protected fun updateProgress(track: View, percent: Double, color: Int, current: Int): Int {
        val l = track as? LinearLayout ?: return current
        if (l.childCount < 2) return current
        val fill = l.getChildAt(0)
        val rest = l.getChildAt(1)
        val a = fill.layoutParams as? LinearLayout.LayoutParams ?: return current
        val b = rest.layoutParams as? LinearLayout.LayoutParams ?: return current
        val p = percent.coerceIn(0.0, 100.0).toFloat()
        val wa = maxOf(p, 0.001f)
        val wb = maxOf(100f - p, 0.001f)
        if (Math.abs(a.weight - wa) > 0.01f || Math.abs(b.weight - wb) > 0.01f) {
            a.weight = wa
            b.weight = wb
            fill.layoutParams = a
            rest.layoutParams = b
        }
        if (color != current) fill.background = UiKit.shape(act, color, 0, UiKit.R_PILL)
        return color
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

        fun setBusy(v: View?, busy: Boolean) {
            if (v == null) return
            v.isEnabled = !busy
            v.alpha = if (busy) 0.5f else 1f
        }

        fun setText(v: TextView?, s: CharSequence?) {
            if (v == null) return
            val n = s?.toString() ?: ""
            if (!n.contentEquals(v.text)) v.text = n
        }
    }
}
