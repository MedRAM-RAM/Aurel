package com.jellyarr.app

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.services.AutoImport
import com.jellyarr.app.services.MediaNameParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Media tab card (under the sync buttons), always shown: CHECK looks for finished downloads that are not in the
 * library and imports them; files that could not be imported by themselves are listed, and each one can be moved
 * into what it was identified as, matched by hand (search TMDb / TVDB), or ignored.
 */
class ImportNoticeView(private val act: Activity) {

    private val card: LinearLayout = UiKit.card(act)
    private val list: LinearLayout
    private val title: TextView
    private val state: TextView
    private val check: Button
    private val bg = Executors.newSingleThreadExecutor()
    @Volatile private var busy = false

    init {
        val head = UiKit.row(act)
        title = UiKit.text(act, I18n.tr("Downloads to the library"), 14f, AppTheme.text(), UiKit.BOLD)
        head.addView(title, LinearLayout.LayoutParams(0, -2, 1.0f))
        check = UiKit.primary(act, I18n.tr("Check")) { checkNow() }
        check.textSize = 12f
        head.addView(check, LinearLayout.LayoutParams(-2, UiKit.dp(act, 36f)))
        card.addView(head)
        state = UiKit.caption(act, "")
        state.setPadding(0, UiKit.dp(act, 4f), 0, UiKit.dp(act, 4f))
        card.addView(state)
        val organize = UiKit.tonal(act, I18n.tr("Organize files…")) { OrganizeScreen(act).show() }
        organize.textSize = 12f
        card.addView(organize, LinearLayout.LayoutParams(-1, UiKit.dp(act, 40f)).also { it.bottomMargin = UiKit.dp(act, 4f) })
        list = UiKit.column(act)
        card.addView(list, LinearLayout.LayoutParams(-1, -2))
        AutoImport.setListener { act.runOnUiThread { refresh() } }
    }

    val view: View get() = card

    fun refresh() {
        if (act.isFinishing || act.isDestroyed) return
        val items = AutoImport.pending(act)
        list.removeAllViews()
        val running = AutoImport.status()
        check.isEnabled = running.isEmpty() && !busy
        check.text = I18n.tr(if (running.isEmpty() && !busy) "Check" else "Checking…")
        if (running.isNotEmpty()) {
            state.text = I18n.tr(running)
            state.setTextColor(AppTheme.accent())
        } else if (items.isNotEmpty()) {
            state.text = I18n.tr("Not moved to the library") + " (" + items.size + "). " + I18n.tr("Confirm what each one is to move it.")
            state.setTextColor(AppTheme.warning())
        } else {
            val last = AutoImport.lastRun(act)
            state.text = if (last <= 0) I18n.tr("Finished downloads that Radarr / Sonarr leave in Downloads are found here. Tap CHECK.")
            else I18n.tr("Every finished download is in the library.") + " " + I18n.tr("Last check:") + " " +
                DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), 60_000L)
            state.setTextColor(AppTheme.textSecondary())
        }
        if (items.isEmpty()) return
        items.take(MAX_SHOWN).forEachIndexed { i, p ->
            if (i > 0) list.addView(UiKit.divider(act))
            list.addView(itemRow(p))
        }
        if (items.size > MAX_SHOWN) {
            list.addView(UiKit.caption(act, I18n.tr("More files are waiting:") + " " + (items.size - MAX_SHOWN)))
        }
    }

    private fun itemRow(p: AutoImport.Pending): View {
        val col = UiKit.column(act)
        col.setPadding(0, UiKit.dp(act, 8f), 0, UiKit.dp(act, 6f))
        val name = UiKit.text(act, p.name, 13f, AppTheme.text(), UiKit.MEDIUM)
        name.textDirection = View.TEXT_DIRECTION_LTR
        col.addView(name)
        val svc = if ("sonarr" == p.service) "Sonarr" else "Radarr"
        val what = if (p.guessLabel.isEmpty()) I18n.tr("Not identified") else I18n.tr("Looks like:") + " " + p.guessLabel
        col.addView(UiKit.caption(act, "$svc · $what"))
        if (p.reason.isNotEmpty()) {
            val r = UiKit.caption(act, I18n.tr(p.reason))
            r.setTextColor(AppTheme.textMuted())
            col.addView(r)
        }
        val move = UiKit.primary(act, I18n.tr("Move")) { confirmMove(p) }
        val choose = UiKit.outline(act, I18n.tr("Choose…")) { chooseDialog(p) }
        val ignore = UiKit.outline(act, I18n.tr("Ignore")) {
            AutoImport.ignore(act, p.path)
            refresh()
        }
        move.textSize = 12f
        choose.textSize = 12f
        ignore.textSize = 12f
        if (!p.hasGuess()) move.visibility = View.GONE
        col.addView(UiKit.buttonRow(act, move, choose, ignore))
        return col
    }

    private fun confirmMove(p: AutoImport.Pending) {
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Move to the library"))
            .setMessage(p.name + "\n\n→ " + p.guessLabel)
            .setPositiveButton(I18n.tr("Move")) { _, _ -> runAction { AutoImport.confirm(act, p.path) } }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    /** Search by title (prefilled from the file name) and pick the right movie / series. */
    private fun chooseDialog(p: AutoImport.Pending) {
        val sonarr = "sonarr" == p.service
        val parsed = MediaNameParser.parse(p.name, parentName(p.path))
        val box = UiKit.column(act)
        val pad = UiKit.dp(act, 20f)
        box.setPadding(pad, UiKit.dp(act, 8f), pad, 0)
        val term = UiKit.input(act, I18n.tr(if (sonarr) "Series title" else "Movie title"))
        term.setText(parsed.title + if (!sonarr && parsed.year > 0) " ${parsed.year}" else "")
        box.addView(term, LinearLayout.LayoutParams(-1, -2))
        val season = UiKit.input(act, I18n.tr("Season"))
        val episode = UiKit.input(act, I18n.tr("Episode"))
        if (sonarr) {
            season.inputType = InputType.TYPE_CLASS_NUMBER
            episode.inputType = InputType.TYPE_CLASS_NUMBER
            if (parsed.season >= 0) season.setText(parsed.season.toString())
            if (parsed.episodeNum > 0) episode.setText(parsed.episodeNum.toString())
            val nums = UiKit.row(act)
            nums.addView(season, LinearLayout.LayoutParams(0, -2, 1.0f).also { it.marginEnd = UiKit.dp(act, 8f) })
            nums.addView(episode, LinearLayout.LayoutParams(0, -2, 1.0f))
            box.addView(nums, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = UiKit.dp(act, 8f) })
        }
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("What is this file?"))
            .setView(box)
            .setPositiveButton(I18n.tr("Search")) { _, _ ->
                val t = term.text.toString().trim()
                val s = parseInt(season.text.toString(), -1)
                val e = parseInt(episode.text.toString(), -1)
                if (t.isEmpty()) return@setPositiveButton
                if (sonarr && (s < 0 || e <= 0)) {
                    toast(I18n.tr("Enter the season and episode numbers."))
                    return@setPositiveButton
                }
                search(p, t, s, e)
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun search(p: AutoImport.Pending, term: String, season: Int, episode: Int) {
        toast(I18n.tr("Searching…"))
        try {
            bg.execute {
                var res: JSONArray? = null
                var err: String? = null
                try {
                    res = AutoImport.search(act, p.service, term)
                } catch (t: Throwable) {
                    err = t.message ?: t.javaClass.simpleName
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    if (err != null) {
                        toast(err)
                        return@runOnUiThread
                    }
                    if (res == null || res.length() == 0) {
                        toast(I18n.tr("Nothing found"))
                        return@runOnUiThread
                    }
                    pickResult(p, res, season, episode)
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun pickResult(p: AutoImport.Pending, results: JSONArray, season: Int, episode: Int) {
        val n = minOf(results.length(), 15)
        val items = arrayOfNulls<JSONObject>(n)
        val labels = Array(n) { i ->
            val r = results.optJSONObject(i)
            items[i] = r
            if (r == null) "?"
            else {
                val y = r.optInt("year", 0)
                r.optString("title") + (if (y > 0) " ($y)" else "") + if (r.optInt("id", 0) > 0) "  · " + I18n.tr("in library") else ""
            }
        }
        AlertDialog.Builder(act)
            .setTitle(I18n.tr("Pick the right one"))
            .setItems(labels) { _, which ->
                val chosen = items[which] ?: return@setItems
                runAction { AutoImport.assign(act, p.path, chosen, season, episode) }
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
            .show()
    }

    private fun checkNow() {
        busy = true
        refresh()
        try {
            bg.execute {
                try {
                    AutoImport.run(act)
                } finally {
                    busy = false
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    refresh()
                    val n = AutoImport.pendingCount(act)
                    toast(if (n == 0) I18n.tr("Checked. Nothing is waiting.") else I18n.tr("Checked. Waiting for you:") + " " + n)
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    /** Runs an import off the UI thread (it can take minutes: the file is copied); null means it is in the library. */
    private fun runAction(a: () -> String?) {
        busy = true
        toast(I18n.tr("Moving to the library…"))
        refresh()
        try {
            bg.execute {
                val err: String? = try {
                    a()
                } finally {
                    busy = false
                }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    toast(if (err == null) I18n.tr("Moved to the library.") else I18n.tr(err))
                    refresh()
                }
            }
        } catch (_: RejectedExecutionException) {
            // shutting down
        }
    }

    private fun parentName(path: String): String? {
        val parent = File(path).parentFile ?: return null
        val n = parent.name
        // the download folder itself says nothing
        return if (n.equals("radarr", true) || n.equals("sonarr", true)) null else n
    }

    private fun parseInt(s: String, def: Int): Int = s.trim().toIntOrNull() ?: def

    private fun toast(s: String?) {
        if (s.isNullOrEmpty() || act.isFinishing || act.isDestroyed) return
        Toast.makeText(act, s, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val MAX_SHOWN = 5
    }
}
