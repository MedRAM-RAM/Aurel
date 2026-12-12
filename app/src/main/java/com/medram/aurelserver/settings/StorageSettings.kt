package com.medram.aurelserver.settings

import com.medram.aurelserver.Retheme
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinStorageActivity
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.install.TaskProgressDialog
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.StorageDriveHelper
import com.medram.aurelserver.ui.Widgets
import com.termux.R
import com.termux.shared.termux.TermuxConstants
import java.io.File

/**
 * Settings > Storage: the app footprint as a segmented bar (runtimes, Jellyfin data, cache), itemized
 * breakdown dialogs for each part, and a card per connected external drive.
 */
class StorageSettings(private val kit: SettingsKit, private val onClearCache: Runnable) {
    private val act = kit.act

    private var headerTitle: TextView? = null
    private var headerSubtitle: TextView? = null
    private var bar: LinearLayout? = null
    private var legend: LinearLayout? = null
    private var external: LinearLayout? = null

    private fun dp(v: Int) = kit.dp(v)
    private fun fmt(b: Long): String = MediaStorageManager.formatBytes(b)
    private fun size(f: File?): Long = Widgets.dirSize(f)

    private val home: File get() = TermuxConstants.TERMUX_HOME_DIR
    private val prefix: File get() = TermuxConstants.TERMUX_PREFIX_DIR

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("AUREL SERVER STORAGE"))
        val card = kit.sectionCard()

        headerTitle = text("Aurel Server Storage", 20f, AppTheme.text(), bold = true).also { card.addView(it) }
        headerSubtitle = text("Calculating storage breakdown...", 11f, AppTheme.textMuted()).apply {
            setPadding(0, dp(2), 0, dp(10))
        }.also { card.addView(it) }

        bar = barContainer(10, 12).also { card.addView(it) }
        legend = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4))
        }.also { card.addView(it) }

        card.addView(kit.divider())
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(2))
        }
        val manage = Widgets.button(act, "MANAGE STORAGE", AppTheme.inner(), AppTheme.text()).apply {
            textSize = 10f
            setOnClickListener { openStorageManager() }
        }
        val clear = Widgets.button(act, "CLEAR CACHE", AppTheme.dangerContainer(), AppTheme.danger()).apply {
            textSize = 10f
            setOnClickListener { onClearCache.run() }
        }
        addPair(actions, manage, clear)
        card.addView(actions)
        section.addView(card)

        external = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }.also { section.addView(it) }
        return section
    }

    /** Recomputes the footprint and the external drives in the background, then redraws. */
    fun refresh() {
        if (bar == null) return
        Thread({
            try {
                val drives = MediaStorageManager.getConnectedExternalDrives(act)
                val dataAppDir = File(act.applicationInfo.dataDir)
                val apkBytes = apkBytes()
                val footprint = size(dataAppDir) + apkBytes

                var sysTotal = 0L
                var sysCache = 0L
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        val stats = act.getSystemService(Context.STORAGE_STATS_SERVICE) as? android.app.usage.StorageStatsManager
                        val sm = act.getSystemService(Context.STORAGE_SERVICE) as? android.os.storage.StorageManager
                        if (stats != null && sm != null) {
                            val s = stats.queryStatsForUid(sm.getUuidForPath(dataAppDir), android.os.Process.myUid())
                            sysCache = s.cacheBytes
                            sysTotal = s.appBytes + s.dataBytes + sysCache
                        }
                    } catch (_: Throwable) {
                    }
                }

                // runtimes: /usr plus the Servarr binaries under home/services
                val runtime = size(prefix) + size(File(home, "services"))
                // Jellyfin data and every config, plus the app package
                val data = size(File(home, ".local/share/jellyfin")) + size(File(home, ".config")) + apkBytes
                val systemCache = size(act.cacheDir) + size(File(home, ".cache"))
                val cache = maxOf(systemCache, sysCache, footprint - runtime - data)
                val total = maxOf(sysTotal, footprint, runtime + data + cache)

                kit.ui {
                    drawBar(total, data, runtime, cache)
                    drawExternal(drives)
                }
            } catch (t: Throwable) {
                Log.w("JellyarrStorage", "Storage breakdown failed: " + t.message)
            }
        }, "StorageBreakdownThread").start()
    }

    private fun apkBytes(): Long = try {
        act.packageCodePath?.let { File(it) }?.takeIf { it.exists() }?.length() ?: 0L
    } catch (_: Throwable) {
        0L
    }

    private fun openStorageManager() = act.startActivity(Intent(act, JellyfinStorageActivity::class.java))

    private fun drawBar(total: Long, data: Long, runtime: Long, cache: Long) {
        headerTitle?.text = fmt(total) + " App Footprint"
        headerSubtitle?.text = "Hardware storage • Companion runtimes, databases & cache"

        bar?.let { b ->
            b.removeAllViews()
            val t = if (total <= 0) 1 else total
            addSegment(b, runtime, t, AppTheme.warning())
            addSegment(b, data, t, VIOLET)
            addSegment(b, cache, t, AppTheme.danger())
        }

        legend?.let { l ->
            l.removeAllViews()
            l.addView(legendItem(AppTheme.warning(), "Companion Runtimes & Binaries",
                "Core packages (.NET 10, Python, FFmpeg, Servarr) • Tap for details", runtime, total) { showCompanionBreakdown() })
            l.addView(kit.divider())
            l.addView(legendItem(VIOLET, "Jellyfin Server & Databases",
                "SQLite metadata, posters, and user watch history • Tap for details", data, total) { showJellyfinBreakdown() })
            l.addView(kit.divider())
            l.addView(legendItem(AppTheme.danger(), "Cache, Transcodes & Logs",
                "FFmpeg transcoding buffer, HTTP cache, and logs • Tap for details", cache, total) { showCacheBreakdown() })
        }
    }

    private fun legendItem(color: Int, title: String, sub: String, bytes: Long, total: Long, onTap: () -> Unit): View =
        breakdownItem(color, title, sub, bytes, total).apply {
            isClickable = true
            isFocusable = true
            background = Widgets.roundedBordered(act, Color.TRANSPARENT, AppTheme.outline(), dp(1), dp(6))
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener { onTap() }
        }

    private fun drawExternal(drives: List<StorageDriveHelper.DriveInfo>?) {
        val box = external ?: return
        box.removeAllViews()
        if (drives.isNullOrEmpty()) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        box.addView(kit.sectionHeader("DETECTED EXTERNAL STORAGE"))
        for (drive in drives) {
            if (drive == null) continue
            box.addView(driveCard(drive))
        }
    }

    private fun driveCard(drive: StorageDriveHelper.DriveInfo): View {
        val card = kit.sectionCard()

        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_storage)
            Retheme.tint(this) { AppTheme.success() }
        }, LinearLayout.LayoutParams(dp(26), dp(26)))
        header.addView(View(act), LinearLayout.LayoutParams(dp(10), 1))
        val titles = UiKit.column(act)
        titles.addView(text(drive.name ?: "External Drive", 14.5f, AppTheme.text(), bold = true))
        titles.addView(text(drive.rootPath ?: "/storage", 11f, AppTheme.textMuted()))
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))

        val readOnly = Environment.MEDIA_MOUNTED_READ_ONLY.equals(drive.state, ignoreCase = true)
        header.addView(text(if (readOnly) "READ-ONLY" else "MOUNTED (RW)", 9.5f,
            if (readOnly) AppTheme.warning() else AppTheme.success(), bold = true).apply {
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = Widgets.rounded(act, if (readOnly) AppTheme.warningContainer() else AppTheme.successContainer(), dp(4))
        })
        card.addView(header)

        val total = drive.totalBytes
        val free = drive.freeBytes
        val used = maxOf(0L, total - free)
        val stats = if (total > 0) fmt(used) + " used of " + fmt(total) + " (" + fmt(free) + " free)"
        else "Storage capacity: Ready • Direct mount"
        card.addView(text(stats, 11.5f, AppTheme.textSecondary()).apply { setPadding(0, dp(10), 0, dp(6)) })

        if (total > 0) {
            val usage = barContainer(8, 10)
            addSegment(usage, used, total, AppTheme.success())
            card.addView(usage)
        }

        val shield = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Widgets.roundedBordered(act, AppTheme.successContainer(), AppTheme.successContainer(), dp(1), dp(8))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }
        shield.addView(text("ANTI-CORRUPTION GUARD ACTIVE", 10f, AppTheme.success(), bold = true))
        shield.addView(text("Buffered atomic writes protect FAT/exFAT tables. Safe Sync commits all buffers to disk.",
            10.5f, AppTheme.textSecondary()).apply { setPadding(0, dp(2), 0, 0) })
        card.addView(shield)

        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val sync = Widgets.button(act, "SAFE FLUSH & SYNC", AppTheme.successContainer(), AppTheme.success())
        sync.textSize = 10f
        sync.setOnClickListener {
            sync.isEnabled = false
            sync.text = "SYNCING..."
            Thread {
                val ok = MediaStorageManager.flushAndSyncStorage()
                kit.ui {
                    sync.isEnabled = true
                    sync.text = "SAFE FLUSH & SYNC"
                    kit.toast(I18n.tr(if (ok) "Storage buffers synced safely! Safe to unmount when idle." else "Storage sync completed."), false)
                }
            }.start()
        }
        val manage = Widgets.button(act, "MANAGE DRIVE", AppTheme.inner(), AppTheme.text()).apply {
            textSize = 10f
            setOnClickListener { openStorageManager() }
        }
        addPair(row, sync, manage)
        card.addView(row)
        return card
    }

    // ---- breakdown dialogs ----------------------------------------------------------------------

    private class Part(val color: Int, val title: String, val sub: String, val bytes: Long)

    /** Runs [compute] off the UI thread behind a progress dialog, then shows the itemized result. */
    private fun analyze(progressTitle: String, progressMsg: String, failure: String, compute: () -> Unit) {
        val progress = TaskProgressDialog.show(act, progressTitle, progressMsg, true)
        Thread {
            try {
                compute()
                kit.ui { progress.dismiss() }
            } catch (t: Throwable) {
                kit.ui {
                    progress.dismiss()
                    kit.toast(I18n.tr(failure + t.message), false)
                }
            }
        }.start()
    }

    private fun showBreakdown(title: String, subtitle: String, totalLabel: String, totalColor: Int,
                              parts: List<Part>, extra: ((LinearLayout) -> Unit)? = null) {
        val total = parts.sumOf { it.bytes }
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        content.addView(text("$totalLabel: " + fmt(total), 11f, totalColor, bold = true).apply {
            setPadding(0, dp(2), 0, dp(12))
        })
        val shown = parts.filter { it.bytes > 0 }
        shown.forEachIndexed { i, p ->
            content.addView(breakdownItem(p.color, p.title, p.sub, p.bytes, total))
            if (i < shown.size - 1 || extra != null) content.addView(kit.divider())
        }
        extra?.invoke(content)
        Widgets.dialog(act, title, subtitle, content, null, 0, null, "CLOSE", null)
    }

    private fun showCompanionBreakdown() = analyze("ANALYZING RUNTIMES",
        "Calculating itemized companion breakdown...", "Failed to analyze storage: ") {
        val services = File(home, "services")
        val usr = size(prefix)
        val dotnet = size(File(prefix, "lib/dotnet"))
        val jfBin = size(File(prefix, "lib/jellyfin"))
        val py = File(prefix, "lib").listFiles()?.filter { it.name.startsWith("python3") }?.sumOf { size(it) } ?: 0L
        val ffmpeg = size(File(prefix, "opt/jellyfin")) +
            File(prefix, "bin/ffmpeg").let { if (it.exists()) it.length() else 0L } +
            File(prefix, "bin/ffprobe").let { if (it.exists()) it.length() else 0L }
        val baseSys = maxOf(0L, usr - dotnet - jfBin - py - ffmpeg)
        val bak = File(services, "radarr.bak")
        val bakBytes = if (bak.exists()) size(bak) else 0L
        val parts = listOf(
            Part(Color.parseColor("#512BD4"), ".NET 10 Runtime Engine", "Cross-platform CLR host (/usr/lib/dotnet)", dotnet),
            Part(Color.parseColor("#AB03A9"), "Jellyfin Server Core Binaries", "Server assembly DLLs & assets (/usr/lib/jellyfin)", jfBin),
            Part(Color.parseColor("#3776AB"), "Python 3 Runtime & Standard Libs", "Automation & FlareSolverr runtime (/usr/lib/python3.*)", py),
            Part(Color.parseColor("#007808"), "FFmpeg Transcoding Engine", "Media encoding libraries & binaries (/usr/opt/jellyfin)", ffmpeg),
            Part(AppTheme.textMuted(), "Base Linux System & Packages", "Shell tools, shared libraries & utilities (/usr)", baseSys),
            Part(AppTheme.warning(), "Radarr (Movies Manager)", "/services/radarr", size(File(services, "radarr"))),
            Part(AppTheme.success(), "Sonarr (TV Shows Manager)", "/services/sonarr", size(File(services, "sonarr"))),
            Part(AppTheme.warning(), "Prowlarr (Indexer Proxy)", "/services/prowlarr", size(File(services, "prowlarr"))),
            Part(AppTheme.danger(), "Radarr Backup (.bak)", "Old installation backup file/folder", bakBytes),
        )
        kit.ui {
            showBreakdown("Companion Runtimes & Binaries", "Itemized breakdown of installed packages and services",
                "Total Companion & Runtime Footprint", AppTheme.warning(), parts,
                if (bakBytes <= 0) null else { content -> content.addView(reclaimBakButton(bak, bakBytes), wideLp()) })
        }
    }

    private fun reclaimBakButton(bak: File, bytes: Long) =
        Widgets.outlineButton(act, "RECLAIM " + fmt(bytes) + " (DELETE .BAK)", AppTheme.danger(), AppTheme.danger()).apply {
            textSize = 10f
            setOnClickListener {
                Thread {
                    MediaServiceManager.deleteRecursive(bak)
                    kit.ui {
                        kit.toast(I18n.tr("Cleaned backup files! " + fmt(bytes) + " reclaimed."))
                        refresh()
                    }
                }.start()
            }
        }

    private fun showJellyfinBreakdown() = analyze("ANALYZING DATABASES",
        "Calculating itemized Jellyfin server breakdown...", "Failed to analyze databases: ") {
        val share = File(home, ".local/share/jellyfin")
        val parts = listOf(
            Part(VIOLET, "SQLite Databases & User State", "jellyfin.db, library.db, users.db, watch states & playback progress", size(File(share, "data"))),
            Part(Color.parseColor("#A78BFA"), "Metadata & Poster Artwork", "Movie covers, TV backdrops, actor portraits & chapter images", size(File(share, "metadata"))),
            Part(Color.parseColor("#C4B5FD"), "Installed Plugins & Assemblies", "Community plugin DLLs, manifests, and package configurations", size(File(share, "plugins"))),
            Part(Color.parseColor("#6366F1"), "Server XML Configurations", "system.xml, encoding.xml, network.xml, transcoding rules", size(File(home, ".config/jellyfin"))),
            Part(Color.parseColor("#818CF8"), "Virtual Library Links", "Folder mapping links connecting your media libraries", size(File(share, "root"))),
            Part(AppTheme.textMuted(), "App Package & Native Engines", "Base Android APK and bundled native architecture libraries", apkBytes()),
        )
        kit.ui {
            showBreakdown("Jellyfin Server & Databases", "Itemized breakdown of Jellyfin server core data and databases",
                "Total Jellyfin Server & Database Footprint", VIOLET, parts)
        }
    }

    private fun showCacheBreakdown() = analyze("ANALYZING CACHE",
        "Calculating cache and transcoding buffer...", "Failed to analyze cache: ") {
        val cache = File(home, ".cache/jellyfin")
        val transcodes = size(File(cache, "transcodes"))
        val web = maxOf(0L, size(cache) - transcodes)
        val parts = listOf(
            Part(AppTheme.danger(), "Active Transcoding Buffer", "Temporary HLS video fragments, transcoded audio & video chunks", transcodes),
            Part(AppTheme.danger(), "Web & Metadata API Cache", "Cached TheMovieDB / Fanart.tv requests & Web UI assets", web),
            Part(AppTheme.danger(), "Server Execution Logs", "Jellyfin runtime logs tracking playback sessions and system events", size(File(home, ".local/share/jellyfin/log"))),
            Part(AppTheme.danger(), "Internal App WebView Cache", "Android WebView cache, temporary thumbnail rendering cache", size(act.cacheDir)),
        )
        val total = parts.sumOf { it.bytes }
        kit.ui {
            showBreakdown("Cache, Transcodes & Logs", "Itemized breakdown of temporary cache and transcodes",
                "Total Temporary & Cache Footprint", AppTheme.danger(), parts) { content ->
                val purge = Widgets.outlineButton(act, "PURGE TEMPORARY CACHE (" + fmt(total) + ")", AppTheme.danger(), AppTheme.danger())
                purge.textSize = 10.5f
                purge.setOnClickListener { onClearCache.run() }
                content.addView(purge, wideLp())
            }
        }
    }

    // ---- small builders -------------------------------------------------------------------------

    private fun wideLp() = LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(8) }

    private fun addPair(row: LinearLayout, a: View, b: View) {
        row.addView(a, LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(View(act), LinearLayout.LayoutParams(dp(8), 1))
        row.addView(b, LinearLayout.LayoutParams(0, dp(36), 1f))
    }

    private fun barContainer(heightDp: Int, bottomDp: Int) = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        background = Widgets.rounded(act, AppTheme.inner(), dp(5))
        setPadding(dp(2), dp(2), dp(2), dp(2))
        layoutParams = LinearLayout.LayoutParams(-1, dp(heightDp)).apply { bottomMargin = dp(bottomDp) }
    }

    private fun addSegment(parent: LinearLayout, bytes: Long, total: Long, color: Int) {
        if (bytes <= 0) return
        val weight = maxOf(0.02f, bytes.toFloat() / total)
        parent.addView(View(act).apply {
            setBackgroundColor(color)
            layoutParams = LinearLayout.LayoutParams(0, -1, weight).apply { marginEnd = dp(1) }
        })
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(act).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = UiKit.BOLD
    }

    private fun breakdownItem(color: Int, title: String, sub: String?, bytes: Long, total: Long): LinearLayout {
        val item = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        item.addView(View(act).apply { background = Widgets.rounded(act, color, dp(4)) },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })

        val texts = UiKit.column(act)
        texts.addView(text(title, 13f, AppTheme.text(), bold = true))
        if (!sub.isNullOrEmpty()) texts.addView(text(sub, 10.5f, AppTheme.textMuted()).apply { setPadding(0, dp(1), 0, 0) })
        item.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        val values = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        values.addView(text(fmt(bytes), 12.5f, AppTheme.text(), bold = true))
        val pct = if (total > 0) Math.round(bytes * 100.0 / total).toInt() else 0
        values.addView(text("$pct%", 10f, AppTheme.textMuted()))
        item.addView(values)
        return item
    }

    private companion object {
        val VIOLET = Color.parseColor("#8B5CF6")
    }
}
