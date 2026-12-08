package com.jellyarr.app.ui.downloads

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.MediaStorageManager.DownloadLifecycleState
import com.jellyarr.app.MediaStorageManager.TorrentInfo
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.TransmissionHistory
import com.jellyarr.app.ui.Widgets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The download center card in the Transmission tab: every torrent with its state, progress, speed and ETA, and
 * pause / force start / recheck / remove; plus the clear and history dialogs. Rows are updated in place while the
 * list of torrents stays the same, so the card does not flicker on each poll.
 */
class DownloadCenter(private val act: Activity) {

    private var items: LinearLayout? = null
    private var summary: TextView? = null

    /** True when the last poll saw a torrent moving: the caller polls faster then. */
    @Volatile
    var hasActive = false
        private set

    val isShown: Boolean get() = items?.isShown == true

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private fun msm() = MediaStorageManager.getInstance(act)
    private fun toast(msg: String) = Toast.makeText(act, I18n.tr(msg), Toast.LENGTH_SHORT).show()

    private class Holder(val id: Int, val name: TextView, val pill: TextView, val progress: ProgressBar, val meta: TextView,
                         val toggle: TextView) {
        var status = 0
    }

    private fun smallButton(text: String, fg: Int, fill: Int, stroke: Int, onClick: () -> Unit) = TextView(act).apply {
        this.text = text
        textSize = 9.5f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setTextColor(fg)
        gravity = Gravity.CENTER
        background = Widgets.roundedBordered(act, fill, stroke, dp(1), dp(4))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun gap(w: Int) = View(act).apply { layoutParams = LinearLayout.LayoutParams(dp(w), 1) }

    fun build(): View {
        val card = UiKit.column(act).apply {
            setPadding(0, dp(14), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        }
        card.addView(View(act).apply { setBackgroundColor(AppTheme.outline()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { bottomMargin = dp(12) })

        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(UiKit.text(act, "DOWNLOAD CENTER", 11f, AppTheme.textMuted(), UiKit.BOLD).apply { letterSpacing = 0.08f },
            LinearLayout.LayoutParams(0, -2, 1f))
        summary = TextView(act).apply {
            text = "0 Active"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(AppTheme.textMuted())
        }
        header.addView(summary)
        header.addView(gap(8))
        header.addView(smallButton("HISTORY", AppTheme.accent(), AppTheme.accentContainer(), AppTheme.accent()) { showHistory() })
        header.addView(gap(6))
        header.addView(smallButton("REFRESH", AppTheme.text(), AppTheme.outline(), Color.argb(40, 255, 255, 255)) {
            toast("Refreshing downloads...")
            refresh()
        })
        header.addView(gap(6))
        header.addView(smallButton("CLEAR", AppTheme.danger(), AppTheme.dangerContainer(), AppTheme.danger()) { showClear() })
        card.addView(header)

        card.addView(TextView(act).apply {
            text = "Target: /storage/emulated/0/JellyarrMedia/Downloads"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(AppTheme.textMuted())
            setPadding(0, dp(4), 0, dp(8))
        })
        items = UiKit.column(act).also { card.addView(it) }
        refresh()
        return card
    }

    fun refresh() {
        Thread({
            val torrents = msm().queryTransmissionTorrents()
            act.runOnUiThread { render(torrents) }
        }, "download-center").start()
    }

    private fun render(torrents: List<TorrentInfo>) {
        val list = items ?: return
        val active = torrents.count { it.isActive }
        hasActive = active > 0
        summary?.apply {
            text = "$active Active / ${torrents.size} Total"
            setTextColor(if (active > 0) AppTheme.success() else AppTheme.textMuted())
        }

        if (torrents.isEmpty()) {
            if (list.childCount == 1 && list.getChildAt(0).tag == EMPTY_TAG) return
            list.removeAllViews()
            list.addView(TextView(act).apply {
                tag = EMPTY_TAG
                text = "No active or queued downloads in Transmission."
                textSize = 11f
                setTextColor(AppTheme.textMuted())
                setPadding(0, dp(6), 0, dp(6))
            })
            return
        }

        // Same torrents in the same order: update the rows in place.
        val sameRows = list.childCount == torrents.size &&
            torrents.indices.all { (list.getChildAt(it).tag as? Holder)?.id == torrents[it].id }
        if (!sameRows) {
            list.removeAllViews()
            torrents.forEach { list.addView(row(it)) }
        }
        torrents.forEachIndexed { i, t -> bind(list.getChildAt(i).tag as Holder, t) }
    }

    private fun pillColor(t: TorrentInfo): Int = when (t.lifecycleState) {
        DownloadLifecycleState.DOWNLOADING -> AppTheme.accent()
        DownloadLifecycleState.WAITING_FINAL_PIECES -> AppTheme.warning()
        DownloadLifecycleState.SEEDING, DownloadLifecycleState.COMPLETE -> AppTheme.success()
        DownloadLifecycleState.STALLED, DownloadLifecycleState.ERROR -> AppTheme.danger()
        else -> AppTheme.textMuted()
    }

    private fun meta(t: TorrentInfo): String {
        val parts = ArrayList<String>()
        if (t.sizeWhenDone > 0) {
            parts.add(MediaStorageManager.formatBytes(Math.round(t.sizeWhenDone * t.percentDone)) + " / " +
                MediaStorageManager.formatBytes(t.sizeWhenDone))
        }
        if (t.rateDownload > 0) parts.add("↓ " + MediaStorageManager.formatBytes(t.rateDownload) + "/s")
        if (t.rateUpload > 0) parts.add("↑ " + MediaStorageManager.formatBytes(t.rateUpload) + "/s")
        if (t.eta > 0) parts.add("ETA: ${t.eta / 60}m ${t.eta % 60}s")
        return if (parts.isEmpty()) String.format(Locale.US, "%.1f%% complete", t.percentDone * 100) else parts.joinToString(" • ")
    }

    private fun bind(h: Holder, t: TorrentInfo) {
        h.name.text = t.name ?: "Torrent #${t.id}"
        h.pill.text = t.statusString
        val c = pillColor(t)
        h.pill.setTextColor(c)
        h.pill.background = Widgets.roundedBordered(act, Widgets.withAlpha(c, 20), Widgets.withAlpha(c, 50), dp(1), dp(4))
        h.progress.progress = Math.round(t.percentDone * 1000).toInt()
        h.status = t.status
        h.toggle.text = if (t.status == 0) "PLAY" else "PAUSE"
        h.meta.text = meta(t)
    }

    private fun actionButton(label: String, color: Int, onClick: () -> Unit) = TextView(act).apply {
        text = label
        textSize = 9.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(5), dp(4), dp(5))
        background = Widgets.roundedBordered(act, Widgets.withAlpha(color, 20), Widgets.withAlpha(color, 60), dp(1), dp(4))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun row(t: TorrentInfo): View {
        val item = UiKit.column(act).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Widgets.roundedBordered(act, AppTheme.bg(), AppTheme.outline(), dp(1), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        }
        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val name = TextView(act).apply {
            textSize = 12f
            typeface = UiKit.BOLD
            setTextColor(AppTheme.text())
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val pill = TextView(act).apply {
            textSize = 8.5f
            typeface = UiKit.BOLD
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        top.addView(pill)
        top.addView(gap(8))
        top.addView(TextView(act).apply {
            text = "DEL"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(AppTheme.danger())
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = Widgets.roundedBordered(act, AppTheme.dangerContainer(), AppTheme.danger(), dp(1), dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener { showRemove(t) }
        })
        item.addView(top)

        val pb = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            setPadding(0, dp(6), 0, dp(6))
        }
        item.addView(pb)

        val meta = TextView(act).apply {
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            setTextColor(AppTheme.textSecondary())
            setPadding(0, dp(2), 0, 0)
        }
        item.addView(meta)

        val id = t.id
        lateinit var holder: Holder
        val toggle = actionButton("PAUSE", AppTheme.accent()) {
            if (holder.status == 0) run("Resumed.") { msm().resumeTransmissionTorrent(id) }
            else run("Paused.") { msm().pauseTransmissionTorrent(id) }
        }
        val force = actionButton("FORCE START", AppTheme.success()) { run("Force started.") { msm().forceStartTransmissionTorrent(id) } }
        val recheck = actionButton("RECHECK", AppTheme.warning()) { run("Recheck started.") { msm().recheckTransmissionTorrent(id) } }
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        actions.addView(toggle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        actions.addView(force, LinearLayout.LayoutParams(0, -2, 1.3f).apply { marginEnd = dp(6) })
        actions.addView(recheck, LinearLayout.LayoutParams(0, -2, 1f))
        item.addView(actions)

        holder = Holder(id, name, pill, pb, meta, toggle)
        item.tag = holder
        return item
    }

    private fun run(okMessage: String, action: () -> Boolean) {
        Thread({
            val ok = runCatching { action() }.getOrDefault(false)
            act.runOnUiThread {
                toast(if (ok) okMessage else "Transmission did not accept the command.")
                refresh()
            }
        }, "Jellyarr-TorrentAction").start()
    }

    /** Runs [work] off the UI thread, then shows its message and refreshes the list. */
    private fun background(start: String, work: () -> String) {
        toast(start)
        Thread({
            val msg = work()
            act.runOnUiThread {
                toast(msg)
                refresh()
            }
        }, "download-center-action").start()
    }

    private fun optionTile(title: String, subtitle: String, color: Int, onClick: () -> Unit) = UiKit.column(act).apply {
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.outline(), dp(1), dp(8))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        isClickable = true
        isFocusable = true
        addView(TextView(act).apply {
            text = title
            textSize = 12.5f
            typeface = UiKit.BOLD
            setTextColor(color)
        })
        addView(TextView(act).apply {
            text = subtitle
            textSize = 10.5f
            setTextColor(AppTheme.textSecondary())
            setPadding(0, dp(2), 0, 0)
        })
        setOnClickListener { onClick() }
    }

    /** A dialog of option tiles; each tile closes it before running. */
    private fun options(title: String, subtitle: String, vararg tiles: Triple<String, String, Pair<Int, () -> Unit>>) {
        val content = UiKit.column(act)
        var d: Dialog? = null
        for ((t, sub, colorAndAction) in tiles) {
            content.addView(optionTile(t, sub, colorAndAction.first) {
                d?.dismiss()
                colorAndAction.second()
            })
        }
        d = Widgets.dialog(act, title, subtitle, content, null, 0, null, "CANCEL", null)
    }

    private fun showClear() = options(
        "Clear Downloads", "Select an action for active and completed tasks",
        Triple("Clear Completed Tasks", "Removes finished and inactive torrents • Retains downloaded files", AppTheme.success() to {
            background("Clearing completed downloads...") { "Cleared ${msm().clearCompletedTransmissionTorrents(false)} item(s)." }
        }),
        Triple("Remove All from Queue", "Clears all downloads from list • Keeps media files on disk", AppTheme.accent() to {
            background("Clearing queue items...") { "Cleared ${msm().clearAllTransmissionTorrents(false)} item(s)." }
        }),
        Triple("Erase All & Delete Files", "Permanently purges torrents and deletes all downloaded files from storage", AppTheme.danger() to {
            background("Purging downloads and disk storage...") { "Purged ${msm().clearAllTransmissionTorrents(true)} download(s)." }
        }),
    )

    private fun showRemove(t: TorrentInfo) = options(
        "Remove Download", t.name ?: "Torrent #${t.id}",
        Triple("Remove from Queue", "Removes task from Transmission • Retains downloaded files on disk", AppTheme.accent() to {
            background("Removing...") { if (msm().removeTransmissionTorrent(t.id, false)) "Removed from queue." else "Failed to remove." }
        }),
        Triple("Delete Files from Disk", "Permanently deletes task and all downloaded files from storage", AppTheme.danger() to {
            background("Deleting files...") { if (msm().removeTransmissionTorrent(t.id, true)) "Deleted files and task." else "Failed to delete." }
        }),
    )

    private fun showHistory() {
        val entries = TransmissionHistory.read(act, 300)
        val list = UiKit.column(act).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val sv = ScrollView(act)
        sv.addView(list)
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
        if (entries.isEmpty()) {
            list.addView(TextView(act).apply {
                text = "No downloads logged yet. Events are recorded while Transmission is running."
                textSize = 11.5f
                setTextColor(AppTheme.textSecondary())
            })
        }
        for (e in entries) {
            val color = when (e.event) {
                "COMPLETED", "RECOVERED" -> AppTheme.success()
                "FAILED" -> AppTheme.danger()
                "CANCELLED", "REMOVED" -> AppTheme.warning()
                "ADDED" -> AppTheme.accent()
                "AUTO-RECHECK", "AUTO-CLEANUP" -> Color.parseColor("#C084FC")
                else -> AppTheme.textSecondary()
            }
            list.addView(TextView(act).apply {
                text = fmt.format(Date(e.timeMs)) + "  " + e.event
                textSize = 10.5f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(color)
                setPadding(0, dp(8), 0, 0)
            })
            list.addView(TextView(act).apply {
                text = e.name + if (!e.detail.isNullOrEmpty()) "\n" + e.detail else ""
                textSize = 11f
                setTextColor(AppTheme.text())
            })
        }
        Widgets.dialog(act, "Download History", "${entries.size} event(s), newest first", sv, "CLEAR LOG", AppTheme.danger(), {
            TransmissionHistory.clear(act)
            toast("History cleared.")
        }, "CLOSE", null)
    }

    private companion object {
        const val EMPTY_TAG = "empty_downloads_view"
    }
}
