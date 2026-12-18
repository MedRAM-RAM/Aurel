package com.medram.aurelserver.ui.logs

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.design.EmptyCard
import com.medram.aurelserver.ui.design.FilterBar
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The "Activity" tab: live logs of Jellyfin and every installed companion service, one service or all of them,
 * filtered by level and colorized by service, in the same cards and filter bars as the Downloads tab. Logs are read
 * and parsed off the UI thread.
 */
class ConsoleTab(private val act: Activity) {

    /** One parsed log line. */
    class Line(val tag: String, val tagColor: Int, val text: String, val color: Int)

    private var serviceIds by mutableStateOf(listOf("ALL"))
    private var running by mutableStateOf(emptySet<String>())
    private var lines by mutableStateOf(emptyList<Line>())
    private var message by mutableStateOf<String?>(null)
    private var status by mutableStateOf("")
    private var tick by mutableStateOf(0)

    private var selectedService by mutableStateOf("ALL")
    private var selectedLevel by mutableStateOf("ALL")
    private var autoScroll by mutableStateOf(true)
    private val generation = AtomicInteger()
    private var built: ComposeView? = null
    private var frozen = false

    private val controller: JellyfinController? get() = JellyfinController.getInstance()
    private val mgr get() = MediaServiceManager.getInstance(act)

    fun build(): View {
        val v = ComposeView(act).apply {
            setContent {
                JxTheme {
                    // Service messages are often English: each paragraph takes the direction of its own text.
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(
                            textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                    ) { ConsoleScreen() }
                }
            }
        }
        built = v
        refreshChips()
        refresh()
        return v
    }

    @Composable
    private fun ConsoleScreen() {
        val levelKeys = LEVELS.map { it.first }
        val atEnd = remember { mutableStateOf(true) }
        val listState = rememberLazyListState()
        val nearEnd by remember { derivedStateOf { listState.layoutInfo.let { i -> i.totalItemsCount == 0 || (i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 3 } } }
        atEnd.value = nearEnd
        LaunchedEffect(lines, tick) {
            if (autoScroll && lines.isNotEmpty() && (atEnd.value || tick > 0)) listState.scrollToItem(lines.size - 1)
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp)) {
            FilterBar(serviceIds.map { id -> (if (id in running) "● " else "") + tr(serviceLabel(id)) },
                serviceIds.indexOfFirst { it.equals(selectedService, true) }.coerceAtLeast(0),
                { i -> selectedService = serviceIds[i]; refresh() })
            Spacer(Modifier.height(10.dp))
            FilterBar(LEVELS.map { tr(it.second) }, levelKeys.indexOf(selectedLevel).coerceAtLeast(0), { i -> selectedLevel = levelKeys[i]; refresh() })
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(tr("Auto-scroll"), { autoScroll = !autoScroll; if (autoScroll) tick++ },
                    Modifier.weight(1f), if (autoScroll) PillStyle.TONAL else PillStyle.OUTLINE, compact = true)
                PillButton(tr("Copy"), { copyLogs() }, Modifier.weight(1f), PillStyle.OUTLINE, R.drawable.ic_copy, compact = true)
                PillButton(tr("Clear"), { clearSelected() }, Modifier.weight(1f), PillStyle.DANGER, R.drawable.ic_trash, compact = true)
            }
            Spacer(Modifier.height(10.dp))
            if (lines.isEmpty()) {
                EmptyCard(tr("No logs yet"), message?.let { tr(it) } ?: tr("Nothing has been logged for this filter."), R.drawable.ic_activity)
            } else {
                JxCard(Modifier.weight(1f).fillMaxWidth(), padding = 0.dp) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                        itemsIndexed(lines, key = { i, _ -> i }) { _, l -> LogLine(l) }
                    }
                }
            }
            if (status.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                androidx.compose.material3.Text(status, color = Jx.muted, fontSize = 11.sp, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun LogLine(l: Line) {
        // Log lines are English / machine text: keep them left-to-right even in the Arabic UI.
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            androidx.compose.material3.Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = ComposeColor(l.tagColor), fontWeight = FontWeight.Bold)) { append("[" + l.tag + "] ") }
                    withStyle(SpanStyle(color = ComposeColor(l.color))) { append(l.text) }
                },
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, lineHeight = 15.sp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
            )
        }
    }

    internal fun preview(ids: List<String>, on: Set<String>, rows: List<Line>) {
        frozen = true
        generation.incrementAndGet()
        serviceIds = ids
        running = on
        lines = rows
        status = "[ALL] - ${rows.size} lines (ALL)"
    }

    /** Line tag of a service: the download slot is tagged by the client that runs in it. */
    private fun tagOf(id: String): String =
        if (id.equals("transmission", true) && com.medram.aurelserver.services.QBit.activeSlot()) "QBITTORRENT"
        else id.uppercase(Locale.ROOT)

    private fun serviceLabel(id: String) = when (id) {
        "ALL" -> "All"
        "JELLYFIN" -> "Jellyfin"
        else -> displayName(id.lowercase(Locale.ROOT))
    }

    private fun copyLogs() {
        if (lines.isEmpty()) return
        val content = lines.joinToString("\n") { "[" + it.tag + "] " + it.text }
        (act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.let { cm ->
            cm.setPrimaryClip(ClipData.newPlainText("Aurel Server Console Logs", content))
            Toast.makeText(act, I18n.tr("Logs copied ($selectedService)"), Toast.LENGTH_SHORT).show()
        }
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
        lines = emptyList()
        refresh()
        Toast.makeText(act, I18n.tr("Cleared $selectedService logs"), Toast.LENGTH_SHORT).show()
    }

    /** The tab became visible. */
    fun onShown() {
        refreshChips()
        refresh()
        tick++
    }

    /** A service started, stopped, was installed or removed. */
    fun onServicesChanged() {
        refreshChips()
        refresh()
    }

    /** New log lines arrived: refresh; the list follows them only when it is already at the end. */
    fun onLogAppended() = refresh()

    fun refreshChips() {
        val ids = ArrayList<String>()
        ids.add("ALL")
        if (JellyfinBootstrapper.isInitialized(act)) ids.add("JELLYFIN")
        for (s in mgr.allServices) {
            if (s == null || !s.isInstalled) continue
            if (s.manifest.isCore || "jellyfin".equals(s.id, ignoreCase = true)) continue
            ids.add(s.id.uppercase(Locale.ROOT))
        }
        if (ids.none { it.equals(selectedService, ignoreCase = true) }) selectedService = "ALL"
        if (ids != serviceIds) serviceIds = ids
        val on = HashSet<String>()
        for (id in ids) {
            val up = when {
                "ALL".equals(id, ignoreCase = true) -> false
                "JELLYFIN".equals(id, ignoreCase = true) -> controller?.state == JellyfinController.State.RUNNING
                else -> mgr.getService(id.lowercase(Locale.ROOT))?.isRunning == true
            }
            if (up) on.add(id)
        }
        if (on != running) running = on
    }

    private fun displayName(id: String): String =
        runCatching { mgr.getService(id)?.displayName }.getOrNull()
            ?: id.replaceFirstChar { it.titlecase(Locale.ROOT) }

    private class Result(val lines: List<Line>, val message: String?, val subtitle: String?)

    /** Reads and parses logs off the main thread, then applies the result on the UI thread. */
    fun refresh() {
        if (built == null || frozen) return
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
                if (act.isFinishing || gen != generation.get()) return@runOnUiThread
                lines = out.lines
                message = out.message
                status = out.subtitle ?: ""
            }
        }, "console-logs").start()
    }

    /** Jellyfin's log file, or its in-memory buffer when the file is empty. */
    private fun jellyfinLog(c: JellyfinController): String? = c.diskLogs?.takeIf { it.isNotEmpty() } ?: c.logs

    private fun compute(service: String, level: String): Result {
        val out = ArrayList<Line>()
        fun add(raw: List<String>, tag: String) {
            for (l in raw) parseLine(l, tag, level)?.let { out.add(it) }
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
                    add(logs.split("\n"), tagOf(s.id))
                }
            }
            "JELLYFIN".equals(service, ignoreCase = true) -> {
                if (!JellyfinBootstrapper.isInitialized(act)) {
                    return Result(emptyList(), "Jellyfin server runtime is not installed", "[JELLYFIN] - Not installed")
                }
                if (c != null) {
                    jellyfinLog(c)?.takeIf { it.isNotEmpty() }?.let { add(it.split("\n").takeLast(250), "JELLYFIN") }
                    if (out.isEmpty() && c.preservedErrorCount > 0) {
                        c.preservedErrorLogs?.takeIf { it.isNotEmpty() }?.let { add(it.split("\n"), "JELLYFIN") }
                    }
                }
            }
            else -> {
                val s = mgr.getService(service.lowercase(Locale.ROOT))
                if (s == null || !s.isInstalled) {
                    return Result(emptyList(), "This service is not installed", "[$service] - Not installed")
                }
                val raw = s.getRecentLogs(250)
                if (!raw.isNullOrEmpty() && !raw.startsWith("--- No logs")) add(raw.split("\n"), tagOf(service))
            }
        }
        val subtitle = "[$service] - ${out.size} lines ($level)"
        return Result(out, if (out.isEmpty()) "Nothing has been logged for this filter." else null, subtitle)
    }

    private fun parseLine(raw: String?, defaultTag: String, level: String): Line? {
        if (raw.isNullOrBlank()) return null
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
            "ERROR" -> if (badge != "ERR") return null
            "WARNING" -> if (badge != "WRN" && badge != "ERR") return null
            "INFO" -> if (badge != "INF") return null
        }
        val tagColor = if ("ALL".equals(tag, ignoreCase = true)) AppTheme.text() else ServiceLooks.brandColor(tag.lowercase(Locale.ROOT))
        // Shorten the noisy Microsoft / Emby namespaces
        var clean = line
        for ((from, to) in NAMESPACES) clean = clean.replace(from, to)
        val msgColor = when (badge) {
            "ERR" -> AppTheme.danger()
            "WRN" -> AppTheme.warning()
            else -> AppTheme.text()
        }
        return Line(tag, tagColor, clean, msgColor)
    }

    private companion object {
        const val TAG = "ConsoleTab"
        val LEVELS = listOf("ALL" to "All", "ERROR" to "Errors", "WARNING" to "Warnings", "INFO" to "Info")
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
