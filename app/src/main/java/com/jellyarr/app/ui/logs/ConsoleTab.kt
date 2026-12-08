package com.jellyarr.app.ui.logs

import com.jellyarr.app.ThemedGradient
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.JellyfinBootstrapper
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.settings.SettingsKit
import com.jellyarr.app.ui.ServiceLooks
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The "System Console" tab: live logs of Jellyfin and every installed companion service, one service or all of
 * them, filtered by level and colorized by service. Logs are read and colorized off the UI thread.
 */
class ConsoleTab(private val act: Activity) {

    private var serviceChips: LinearLayout? = null
    private var levelChips: LinearLayout? = null
    private var output: TextView? = null
    private var scroll: ScrollView? = null
    private var status: TextView? = null
    private var autoScrollBtn: Button? = null

    private var selectedService = "ALL"
    private var selectedLevel = "ALL"
    private var autoScroll = true
    private val generation = AtomicInteger()

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private val controller: JellyfinController? get() = JellyfinController.getInstance()
    private val mgr get() = MediaServiceManager.getInstance(act)

    fun build(): View {
        val layout = UiKit.column(act).apply {
            setBackgroundColor(AppTheme.bg())
            setPadding(dp(16), dp(12), dp(16), dp(8))
            clipToPadding = false
        }
        layout.addView(UiKit.header(act, "System Console", "Live logs from every service", null))

        // Service selector chips (horizontally scrollable; tagged so the drawer swipe leaves it alone)
        val svcRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        serviceChips = svcRow
        refreshChips()
        layout.addView(UiKit.chipScroller(act, svcRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        // Level filters on their own row...
        val lvlRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        levelChips = lvlRow
        val levels = arrayOf("ALL" to "All", "ERROR" to "Errors", "WARNING" to "Warnings", "INFO" to "Info")
        for ((lvl, label) in levels) {
            val chip = UiKit.chip(act, label, lvl == selectedLevel)
            chip.tag = lvl   // logic reads the tag, never the (translated) label
            chip.setPadding(dp(12), dp(6), dp(12), dp(6))
            chip.setOnClickListener {
                selectedLevel = lvl
                styleLevelChips()
                refresh()
            }
            lvlRow.addView(chip, UiKit.chipLp(act))
        }
        layout.addView(UiKit.chipScroller(act, lvlRow), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        // ...and the three actions share one row with equal widths (nothing is squeezed or hidden).
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        fun compact(b: Button) = b.apply {
            textSize = 12f
            setSingleLine(true)
            setPadding(dp(6), 0, dp(6), 0)
        }
        val auto = compact(UiKit.button(act, I18n.tr("Auto-scroll"), AppTheme.card(), AppTheme.textSecondary(), AppTheme.outline(), null))
        autoScrollBtn = auto
        styleAutoScroll()
        auto.setOnClickListener {
            autoScroll = !autoScroll
            styleAutoScroll()
            if (autoScroll) scroll?.let { s -> s.post { s.fullScroll(View.FOCUS_DOWN) } }
        }
        actions.addView(auto, LinearLayout.LayoutParams(0, dp(40), 1f))

        val copy = compact(UiKit.outline(act, SettingsKit.buttonLabel("COPY"), null))
        copy.setOnClickListener {
            val content = output?.text?.toString().orEmpty()
            if (content.isNotEmpty()) {
                (act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.let { cm ->
                    cm.setPrimaryClip(ClipData.newPlainText("Jellyarr Console Logs", content))
                    Toast.makeText(act, I18n.tr("Logs copied ($selectedService)"), Toast.LENGTH_SHORT).show()
                }
            }
        }
        actions.addView(copy, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(8) })

        val clear = compact(UiKit.danger(act, SettingsKit.buttonLabel("CLEAR"), null))
        clear.setOnClickListener { clearSelected() }
        actions.addView(clear, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(8) })
        layout.addView(actions)

        // Monospace terminal box (takes the remaining height)
        val sv = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_INNER)
        }
        val tv = TextView(act).apply {
            setTextColor(AppTheme.text())
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextIsSelectable(true)
            // Log lines are English / machine text: keep them left-to-right even in the Arabic UI.
            textDirection = View.TEXT_DIRECTION_LTR
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.START
        }
        sv.addView(tv)
        scroll = sv
        output = tv
        layout.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        status = UiKit.caption(act, "").apply { setPadding(dp(4), dp(6), dp(4), 0) }
        layout.addView(status)

        styleServiceChips()
        styleLevelChips()
        refresh()
        return layout
    }

    private fun clearSelected() {
        when {
            "ALL".equals(selectedService, ignoreCase = true) -> {
                controller?.clearDisplayedLogs()
                mgr.allServices.forEach { it.clearLogs() }
            }
            "JELLYFIN".equals(selectedService, ignoreCase = true) -> controller?.clearDisplayedLogs()
            else -> mgr.getService(selectedService.lowercase(Locale.ROOT))?.clearLogs()
        }
        output?.text = "--- No logs recorded for [$selectedService] ---"
        refresh()
        Toast.makeText(act, I18n.tr("Cleared $selectedService logs"), Toast.LENGTH_SHORT).show()
    }

    /** The tab became visible. */
    fun onShown() {
        refreshChips()
        styleLevelChips()
        refresh()
        scroll?.let { s -> if (autoScroll) s.postDelayed({ s.fullScroll(View.FOCUS_DOWN) }, 30) }
    }

    /** A service started, stopped, was installed or removed. */
    fun onServicesChanged() {
        refreshChips()
        refresh()
    }

    /** New log lines arrived: refresh, and follow them only if the user was already at the bottom. */
    fun onLogAppended() {
        val s = scroll ?: return
        val atBottom = s.getChildAt(0)?.let { it.bottom - (s.height + s.scrollY) <= dp(60) } ?: true
        refresh()
        if (autoScroll && atBottom) s.post { s.fullScroll(View.FOCUS_DOWN) }
    }

    fun refreshChips() {
        val row = serviceChips ?: return
        val ids = ArrayList<String>()
        ids.add("ALL")
        if (JellyfinBootstrapper.isInitialized(act)) ids.add("JELLYFIN")
        for (s in mgr.allServices) {
            if (s == null || !s.isInstalled) continue
            if (s.manifest.isCore || "jellyfin".equals(s.id, ignoreCase = true)) continue
            ids.add(s.id.uppercase(Locale.ROOT))
        }
        if (ids.none { it.equals(selectedService, ignoreCase = true) }) selectedService = "ALL"

        // Same set of chips as shown already: only restyle (keeps the row's scroll position, no flicker).
        val shown = (0 until row.childCount).mapNotNull { row.getChildAt(it).tag as? String }
        if (shown == ids) {
            styleServiceChips()
            return
        }
        row.removeAllViews()
        for (id in ids) {
            val label = when (id) {
                "ALL" -> "All"
                "JELLYFIN" -> "Jellyfin"
                else -> displayName(id.lowercase(Locale.ROOT))
            }
            val chip = UiKit.chip(act, label, id.equals(selectedService, ignoreCase = true))
            chip.tag = id   // selection logic reads the tag, never the (translated) label
            chip.setPadding(dp(12), dp(6), dp(12), dp(6))
            chip.setOnClickListener {
                selectedService = id
                styleServiceChips()
                refresh()
            }
            row.addView(chip, UiKit.chipLp(act))
        }
        styleServiceChips()
    }

    private fun displayName(id: String): String =
        runCatching { mgr.getService(id)?.displayName }.getOrNull()
            ?: id.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /** Selected chip uses the accent container; running services get a small green dot before the name. */
    private fun styleServiceChips() {
        val row = serviceChips ?: return
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i) as? TextView ?: continue
            val key = chip.tag as? String ?: continue
            val running = when {
                "ALL".equals(key, ignoreCase = true) -> false
                "JELLYFIN".equals(key, ignoreCase = true) -> controller?.state == JellyfinController.State.RUNNING
                else -> mgr.getService(key.lowercase(Locale.ROOT))?.isRunning == true
            }
            UiKit.styleChip(act, chip, key.equals(selectedService, ignoreCase = true))
            if (running) {
                val dot = ThemedGradient().apply {
                    shape = GradientDrawable.OVAL
                    setColor(AppTheme.success())
                    setSize(dp(6), dp(6))
                }
                chip.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
                chip.compoundDrawablePadding = dp(6)
            } else {
                chip.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
            }
        }
    }

    private fun styleLevelChips() {
        val row = levelChips ?: return
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i) as? TextView ?: continue
            UiKit.styleChip(act, chip, chip.tag == selectedLevel)
        }
    }

    private fun styleAutoScroll() {
        val b = autoScrollBtn ?: return
        b.text = I18n.tr(if (autoScroll) "Auto-scroll on" else "Auto-scroll off")
        b.setTextColor(if (autoScroll) AppTheme.onAccentContainer() else AppTheme.textSecondary())
        b.background = UiKit.pressable(act, if (autoScroll) AppTheme.accentContainer() else AppTheme.card(),
            if (autoScroll) 0 else AppTheme.outline(), UiKit.R_INNER)
    }

    private class Result(val text: CharSequence, val color: Int, val subtitle: String?)

    /** Reads and colorizes logs off the main thread, then applies the result on the UI thread. */
    fun refresh() {
        if (output == null) return
        val gen = generation.incrementAndGet()
        val service = selectedService
        val level = selectedLevel
        Thread({
            val out = try {
                compute(service, level)
            } catch (t: Throwable) {
                Log.w(TAG, "Unified logs compute failed: " + t.message)
                return@Thread
            }
            act.runOnUiThread {
                val tv = output
                if (act.isFinishing || gen != generation.get() || tv == null) return@runOnUiThread
                tv.text = out.text
                tv.setTextColor(out.color)
                out.subtitle?.let { status?.text = it }
                val s = scroll
                if (autoScroll && s != null) {
                    s.postDelayed({
                        val child = s.getChildAt(0)
                        if (child == null || child.bottom - (s.height + s.scrollY) <= dp(140)) s.fullScroll(View.FOCUS_DOWN)
                    }, 40)
                }
            }
        }, "console-logs").start()
    }

    /** Jellyfin's log file, or its in-memory buffer when the file is empty. */
    private fun jellyfinLog(c: JellyfinController): String? = c.diskLogs?.takeIf { it.isNotEmpty() } ?: c.logs

    private fun compute(service: String, level: String): Result {
        val ssb = SpannableStringBuilder()
        var count = 0
        fun add(lines: List<String>, tag: String) {
            for (l in lines) {
                appendLine(ssb, l, tag, level)
                count++
            }
        }
        val c = controller
        when {
            "ALL".equals(service, ignoreCase = true) -> {
                if (c != null && JellyfinBootstrapper.isInitialized(act)) {
                    jellyfinLog(c)?.takeIf { it.isNotEmpty() }?.let { add(it.split("\n").takeLast(120), "JELLYFIN") }
                }
                for (s in mgr.allServices) {
                    if (s == null || !s.isInstalled) continue
                    if (s.manifest.isCore || "jellyfin".equals(s.id, ignoreCase = true)) continue
                    val logs = s.getRecentLogs(50)
                    if (logs.isNullOrBlank() || logs.startsWith("--- No logs")) continue
                    add(logs.split("\n"), s.id.uppercase(Locale.ROOT))
                }
            }
            "JELLYFIN".equals(service, ignoreCase = true) -> {
                if (!JellyfinBootstrapper.isInitialized(act)) {
                    return Result("--- Jellyfin server runtime is not installed ---", AppTheme.textMuted(), "[JELLYFIN] - Not installed")
                }
                if (c != null) {
                    jellyfinLog(c)?.takeIf { it.isNotEmpty() }?.let { add(it.split("\n").takeLast(250), "JELLYFIN") }
                    if (count == 0 && c.preservedErrorCount > 0) {
                        c.preservedErrorLogs?.takeIf { it.isNotEmpty() }?.let { add(it.split("\n"), "JELLYFIN") }
                    }
                }
            }
            else -> {
                val s = mgr.getService(service.lowercase(Locale.ROOT))
                if (s == null || !s.isInstalled) {
                    return Result("--- Service [$service] is not installed ---", AppTheme.textMuted(), "[$service] - Not installed")
                }
                val raw = s.getRecentLogs(250)
                if (!raw.isNullOrEmpty() && !raw.startsWith("--- No logs")) add(raw.split("\n"), service)
            }
        }
        val subtitle = "[$service] - $count lines ($level) - Auto-scroll: " + if (autoScroll) "ON" else "OFF"
        return if (ssb.isEmpty()) Result("--- No logs recorded for [$service] with filter [$level] ---", AppTheme.textMuted(), subtitle)
        else Result(ssb, Color.parseColor("#D4D4D8"), subtitle)
    }

    private fun appendLine(ssb: SpannableStringBuilder, raw: String?, defaultTag: String, level: String) {
        if (raw.isNullOrBlank()) return
        var line = raw.trim()
        var tag = defaultTag
        if (KNOWN_TAGS.any { line.startsWith(it) }) {
            val end = line.indexOf(']')
            if (end > 0) {
                tag = line.substring(1, end).uppercase(Locale.ROOT)
                line = line.substring(end + 1).trim()
            }
        }
        val lower = line.lowercase(Locale.ROOT)
        val badge = when {
            ERROR_MARKS.any { lower.contains(it) } -> "ERR"
            lower.contains("[wrn]") || lower.contains("[warn]") || lower.contains("warning:") -> "WRN"
            lower.contains("[dbg]") || lower.contains("[debug]") -> "DBG"
            else -> "INF"
        }
        when (level) {
            "ERROR" -> if (badge != "ERR") return
            "WARNING" -> if (badge != "WRN" && badge != "ERR") return
            "INFO" -> if (badge != "INF") return
        }

        val tagColor = if ("ALL".equals(tag, ignoreCase = true)) AppTheme.text() else ServiceLooks.brandColor(tag.lowercase(Locale.ROOT))
        val tagStart = ssb.length
        ssb.append("[").append(tag).append("] ")
        ssb.setSpan(ForegroundColorSpan(tagColor), tagStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ssb.setSpan(StyleSpan(Typeface.BOLD), tagStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        // Shorten the noisy Microsoft / Emby namespaces
        var clean = line
        for ((from, to) in NAMESPACES) clean = clean.replace(from, to)
        val lineStart = ssb.length
        ssb.append(clean).append("\n")
        val msgColor = when (badge) {
            "ERR" -> AppTheme.danger()
            "WRN" -> AppTheme.warning()
            else -> AppTheme.text()
        }
        ssb.setSpan(ForegroundColorSpan(msgColor), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private companion object {
        const val TAG = "ConsoleTab"
        val KNOWN_TAGS = listOf("[JELLYFIN]", "[RADARR]", "[SONARR]", "[PROWLARR]", "[TRANSMISSION]")
        val ERROR_MARKS = listOf("[err]", "[error]", "error:", "fail", "exception", "[ftl]", "fatal")
        val NAMESPACES = listOf(
            "Microsoft.Hosting.Lifetime: " to "",
            "Jellyfin.Server.Implementations.ApplicationHost: " to "App: ",
            "Emby.Server.Implementations.HttpServer.HttpListenerHost: " to "Http: ",
            "Emby.Server.Implementations.IO.LibraryMonitor: " to "Library: ",
            "Emby.Server.Implementations.ScheduledTasks.TaskManager: " to "Task: ",
        )
    }
}
