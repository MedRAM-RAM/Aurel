package com.medram.aurelserver.settings

import androidx.appcompat.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UiStyle
import com.medram.aurelserver.services.AddonManager
import com.medram.aurelserver.services.TraktApi
import com.medram.aurelserver.services.TraktLists
import com.medram.aurelserver.services.ExternalPlayback
import com.medram.aurelserver.services.TraktScrobble
import com.medram.aurelserver.services.TraktSync
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel
import org.json.JSONArray
import org.json.JSONObject

/** Settings > Trakt: the user's own Trakt API app, sign-in, watched history sync and lists for Radarr / Sonarr. */
class TraktSettings(private val kit: SettingsKit) {
    private val act = kit.act
    private var redraw: Runnable? = null

    /** Redraws the section with fresh values (no-op until it is built). */
    fun refresh() {
        redraw?.run()
    }

    private fun dp(v: Int) = kit.dp(v)
    private fun stamp(ms: Long) = DateFormat.format("yyyy-MM-dd HH:mm", ms).toString()
    private fun full(height: Int = 42, top: Int = 0) = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(top) }

    fun build(): View {
        val section = UiKit.column(act)

        // ---- 0. what this page does ----
        section.addView(kit.sectionHeader("HOW TRAKT SYNC WORKS"))
        val about = kit.sectionCard()
        section.addView(about)
        about.addView(kit.caption(I18n.tr(
            "Trakt keeps a record of every film and episode you watch. Connect your account once and Aurel Server keeps it up to date for you:\n" +
                "• Watched in Jellyfin, or in Stremio / Nuvio through the Aurel addon: sent to Trakt live, and added to your history when you finish it.\n" +
                "• Watched in any other player or addon on this phone, even if the title is not in your Jellyfin library: sent to Trakt the same way. This needs notification access (switch below) and can be turned off on its own.\n" +
                "• Watched elsewhere and already on Trakt: marked as watched in Jellyfin.\n" +
                "How to use it: 1. Create your Trakt app and connect below. 2. Leave the switches on. 3. Just watch. Open Trakt to see it appear as watching now.",
        ), 0, 0))

        // ---- 1. account ----
        section.addView(kit.sectionHeader("TRAKT ACCOUNT"))
        val acc = kit.sectionCard()
        section.addView(acc)
        acc.addView(kit.subtitle("Your Trakt API application"))
        acc.addView(kit.caption(I18n.tr(
            "1. Open the Trakt developer page and create an app (any name, for example Aurel Server).\n" +
                "2. In Redirect URIs put the two lines below, one per line.\n" +
                "3. Create the app, copy its Client ID and save it here.\n" +
                "4. Press CONNECT TO TRAKT and allow the app.",
        ), 2, 6))
        acc.addView(UiKit.tonal(act, buttonLabel("OPEN TRAKT DEVELOPER PAGE")) {
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TraktApi.NEW_APP_PAGE)))
            } catch (t: Throwable) {
                kit.toast(I18n.tr("Could not open the browser."))
            }
        }, full())
        acc.addView(kit.copyRow("REDIRECT 1", TraktApi.REDIRECT_APP, true, "Redirect URI", TraktApi.REDIRECT_APP))
        acc.addView(kit.copyRow("REDIRECT 2", TraktApi.REDIRECT_OOB, true, "Redirect URI", TraktApi.REDIRECT_OOB))
        kit.textSetting(
            acc, "Client ID", "From your app's page on developer.trakt.tv (Credentials). No secret is needed.",
            getter = { TraktApi.getClientId(act) },
            saver = { v ->
                if (v.trim().length < 20) {
                    false
                } else {
                    TraktApi.setClientId(act, v)
                    acc.post { redraw?.run() }
                    true
                }
            },
        )
        val accStatus = kit.caption("", 8, 6)
        acc.addView(accStatus)
        val connect = UiKit.primary(act, buttonLabel("CONNECT TO TRAKT")) { signIn(false) }
        acc.addView(connect, full())
        val manual = UiKit.outline(act, buttonLabel("SIGN IN WITH A CODE INSTEAD")) { signIn(true) }
        acc.addView(manual, full(top = 6))
        val disconnect = UiKit.danger(act, buttonLabel("DISCONNECT ACCOUNT")) {
            TraktApi.disconnect(act)
            redraw?.run()
        }
        acc.addView(disconnect, full(top = 6))

        // ---- 2. watched history ----
        section.addView(kit.sectionHeader("WATCHED HISTORY"))
        val sync = kit.sectionCard()
        section.addView(sync)
        sync.addView(kit.caption(I18n.tr(
            "What you finish in Jellyfin, or in Stremio / Nuvio through the Aurel Server addon, is sent to Trakt within a minute. What you watched elsewhere comes back to Jellyfin (checked every 10 minutes). Jellyfin user: the first administrator, the same one the addon uses.",
        ), bottom = 6))
        sync.addView(kit.switchRow("Send to Trakt", "Jellyfin and Stremio / Nuvio plays are added to your Trakt history.",
            TraktSync.isPushEnabled(act)) { _, on -> TraktSync.setPushEnabled(act, on) })
        sync.addView(kit.switchRow("Bring back from Trakt", "Titles watched elsewhere are marked as watched in Jellyfin.",
            TraktSync.isPullEnabled(act)) { _, on -> TraktSync.setPullEnabled(act, on) })
        sync.addView(kit.switchRow("Live scrobble",
            "While you watch, in Jellyfin or in Stremio / Nuvio through the addon, Trakt shows it as watching now and keeps your progress (checked every 15 seconds). 80 % or more counts as watched.",
            TraktScrobble.isEnabled(act)) { _, on -> TraktScrobble.setEnabled(act, on) })
        sync.addView(kit.switchRow("Watched in other players",
            "Films and series you watch in other players or addons on this phone (for example Stremio / Nuvio with other addons) are sent to Trakt too, even when they are not in Jellyfin. Works only on phones (not on TVs or TV boxes) and needs notification access.",
            ExternalPlayback.isEnabled(act)) { _, on ->
            ExternalPlayback.setEnabled(act, on)
            redraw?.run()
        })
        val externalAccess = UiKit.tonal(act, buttonLabel("ALLOW NOTIFICATION ACCESS")) {
            try {
                act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (t: Throwable) {
                kit.toast(I18n.tr("Could not open the settings."))
            }
        }
        sync.addView(externalAccess, full())
        val externalNote = kit.caption(I18n.tr(
            "In the list that opens, turn on Aurel Server. Aurel Server only reads which title is playing, it never reads your notifications.",
        ), 2, 4)
        sync.addView(externalNote)
        val scrobbleStatus = kit.caption("", top = 2)
        sync.addView(scrobbleStatus)
        val syncStatus = kit.caption("", 6, 6)
        sync.addView(syncStatus)
        val syncNow = UiKit.tonal(act, buttonLabel("SYNC NOW"), null)
        sync.addView(syncNow, full())
        syncNow.setOnClickListener {
            syncNow.isEnabled = false
            syncNow.text = buttonLabel("WORKING...")
            kit.runBg {
                val r = TraktSync.syncNow(act)
                kit.ui {
                    syncNow.isEnabled = true
                    syncNow.text = buttonLabel("SYNC NOW")
                    kit.toast(I18n.tr(r))
                    if (kit.isUiAlive) redraw?.run()
                }
            }
        }
        sync.addView(buildWatchedBox())

        // ---- 3. lists ----
        section.addView(kit.sectionHeader("TRAKT LISTS → RADARR / SONARR"))
        val lists = kit.sectionCard()
        section.addView(lists)
        lists.addView(kit.caption(I18n.tr(
            "Titles in these lists are added to Radarr (movies) and Sonarr (series) by themselves: your watchlist, your public or private lists, lists you liked, any list by its address, or Trakt's trending, popular and other global lists. Each list has its own filters and options.",
        ), bottom = 6))
        val listRows = UiKit.column(act)
        lists.addView(listRows)
        lists.addView(UiKit.primary(act, buttonLabel("ADD A LIST")) { editList(TraktLists.newList(), true) }, full(top = 8))
        lists.addView(kit.caption(I18n.tr(
            "Quick start: create a private Trakt list called Download. Add any movie or series to it on Trakt (website or app) and it is added to your server automatically.",
        ), 8, 4))
        lists.addView(UiKit.tonal(act, buttonLabel("CREATE THE DOWNLOAD LIST")) {
            kit.toast(I18n.tr("Creating the list..."), false)
            kit.runBg {
                val msg = try {
                    if (TraktLists.createDownloadList(act) == "ALREADY") "The Download list already exists." else "The Download list was created on Trakt and added here."
                } catch (t: Throwable) { t.message ?: "Could not create the list." }
                kit.ui { if (kit.isUiAlive) { kit.toast(I18n.tr(msg)); redraw?.run() } }
            }
        }, full(top = 4))

        redraw = Runnable {
            val hasId = TraktApi.getClientId(act).isNotEmpty()
            val on = TraktApi.isConnected(act)
            val user = TraktApi.getUser(act)
            when {
                !hasId -> {
                    accStatus.text = I18n.tr("Enter the Client ID of your Trakt application first.")
                    accStatus.setTextColor(AppTheme.textSecondary())
                }
                on -> {
                    accStatus.text = I18n.tr("Connected") + if (user.isEmpty()) "" else " · @$user"
                    accStatus.setTextColor(AppTheme.success())
                }
                else -> {
                    accStatus.text = I18n.tr("Not connected.")
                    accStatus.setTextColor(AppTheme.textSecondary())
                }
            }
            connect.visibility = if (hasId && !on) View.VISIBLE else View.GONE
            manual.visibility = if (hasId && !on) View.VISIBLE else View.GONE
            disconnect.visibility = if (on) View.VISIBLE else View.GONE
            syncNow.isEnabled = on
            val at = TraktSync.lastSyncAt(act)
            val res = TraktSync.lastResult(act)
            syncStatus.text = when {
                !on -> I18n.tr("Connect your Trakt account to sync.")
                at == 0L -> I18n.tr("Not synced yet.")
                else -> I18n.tr("Last sync") + ": " + stamp(at) + "\n" + I18n.tr(res)
            }
            syncStatus.setTextColor(if (res.startsWith("Failed")) AppTheme.danger() else AppTheme.textSecondary())
            val needAccess = ExternalPlayback.isEnabled(act) && !ExternalPlayback.hasAccess(act)
            externalAccess.visibility = if (needAccess) View.VISIBLE else View.GONE
            externalNote.visibility = if (needAccess) View.VISIBLE else View.GONE
            val sc = TraktScrobble.status(act)
            scrobbleStatus.visibility = if (on && sc.isNotEmpty()) View.VISIBLE else View.GONE
            scrobbleStatus.text = I18n.tr(sc)
            scrobbleStatus.setTextColor(
                when {
                    sc.startsWith("Failed") -> AppTheme.danger()
                    sc.startsWith("Watching") -> AppTheme.success()
                    else -> AppTheme.textSecondary()
                },
            )
            drawLists(listRows)
        }
        UiStyle.styleAllSwitches(act, section)
        redraw?.run()
        return section
    }

    private fun drawLists(listRows: LinearLayout) {
        listRows.removeAllViews()
        val all = TraktLists.all(act)
        if (all.length() == 0) listRows.addView(UiKit.caption(act, I18n.tr("No lists yet.")))
        for (i in 0 until all.length()) {
            val l = all.optJSONObject(i) ?: continue
            val row = UiKit.inset(act)
            row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            row.addView(UiKit.text(act, l.optString("name"), 13f, AppTheme.text(), UiKit.BOLD))
            val sub = listOf(
                I18n.tr(TraktLists.label(TraktLists.SOURCES, l.optString("source"))),
                I18n.tr(TraktLists.label(TraktLists.KINDS, l.optString("kind"))),
                I18n.tr(TraktLists.label(TraktLists.INTERVALS, l.optInt("interval", 60).toString())),
            ).joinToString(" · ") + if (l.optBoolean("enabled", true)) "" else " · " + I18n.tr("Off")
            row.addView(UiKit.caption(act, sub))
            val st = l.optJSONObject("state")
            if (st != null && st.optString("last_result").isNotEmpty()) {
                row.addView(UiKit.caption(act, stamp(st.optLong("last_run")) + " · " + st.optString("last_result")).apply {
                    setTextColor(if (st.optString("last_result").startsWith("Failed")) AppTheme.danger() else AppTheme.textMuted())
                })
            }
            val btns = UiKit.row(act)
            btns.setPadding(0, dp(6), 0, 0)
            val edit = UiKit.outline(act, buttonLabel("EDIT")) { runCatching { editList(JSONObject(l.toString()), false) } }
            val runNow = UiKit.tonal(act, buttonLabel("RUN NOW")) { runList(l.optString("id"), false) }
            val log = UiKit.outline(act, buttonLabel("LOG")) { showLog(l.optString("id")) }
            btns.addView(edit, LinearLayout.LayoutParams(0, dp(38), 1f))
            btns.addView(runNow, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(6) })
            btns.addView(log, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(6) })
            row.addView(btns)
            listRows.addView(row)
        }
    }

    /** Opens Trakt's consent page. [withCode]: Trakt shows a code that is pasted here (no return to the app). */
    private fun signIn(withCode: Boolean) {
        try {
            val url = TraktApi.authorizeUrl(act, if (withCode) TraktApi.REDIRECT_OOB else TraktApi.REDIRECT_APP)
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (t: Throwable) {
            kit.toast(I18n.tr(t.message.toString()))
            return
        }
        if (!withCode) return
        val code = UiKit.input(act, I18n.tr("Code from Trakt"))
        val body = UiKit.column(act)
        body.setPadding(dp(20), dp(12), dp(20), 0)
        body.addView(UiKit.body(act, I18n.tr("Allow the app on Trakt, copy the code it shows and paste it here.")))
        body.addView(code)
        val dlg = com.medram.aurelserver.ui.ThemedAlert(act)
            .setTitle(I18n.tr("Connect to Trakt"))
            .setView(body)
            .setPositiveButton(I18n.tr("CONNECT"), null)
            .setNegativeButton(I18n.tr("CANCEL"), null)
            .create()
        dlg.setOnShowListener {
            com.medram.aurelserver.ui.ThemedAlert.paint(dlg)
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typed = code.text.toString()
                kit.runBg {
                    val err = TraktApi.finishFromPaste(act, typed)
                    kit.ui {
                        kit.toast(if (err == null) I18n.tr("Trakt connected.") else I18n.tr(err))
                        if (err == null) runCatching { dlg.dismiss() }
                        if (kit.isUiAlive) redraw?.run()
                    }
                }
            }
        }
        kit.safeShow(dlg)
    }

    /** A row showing a setting's current choice; tapping it opens the list of choices ({value, label}). */
    private fun choiceRow(title: String, choices: Array<Array<String>>, current: String, save: (String) -> Unit): View {
        val row = UiKit.column(act)
        row.setPadding(0, dp(10), 0, dp(4))
        row.addView(UiKit.text(act, I18n.tr(title), 12.5f, AppTheme.text(), UiKit.MEDIUM))
        val value = UiKit.caption(act, I18n.tr(TraktLists.label(choices, current)))
        value.setTextColor(AppTheme.accent())
        row.addView(value)
        row.isClickable = true
        row.isFocusable = true
        var cur = current
        row.setOnClickListener {
            val labels = choices.map { I18n.tr(it[1]) }.toTypedArray()
            com.medram.aurelserver.ui.ThemedAlert(act).setTitle(I18n.tr(title))
                .setSingleChoiceItems(labels, choices.indexOfFirst { it[0] == cur }) { d, which ->
                    cur = choices[which][0]
                    value.text = labels[which]
                    save(cur)
                    d.dismiss()
                }
                .setNegativeButton(I18n.tr("CANCEL"), null)
                .show()
        }
        return row
    }

    private fun JSONObject.set(key: String, v: Any?) {
        runCatching { put(key, v) }
    }

    /** A titled text field bound to [key] of [o] (numbers when [number]). */
    private fun field(box: LinearLayout, title: String, hint: String, o: JSONObject, key: String, number: Boolean) {
        box.addView(UiKit.text(act, I18n.tr(title), 12.5f, AppTheme.text(), UiKit.MEDIUM).apply { setPadding(0, dp(10), 0, dp(2)) })
        val e = UiKit.input(act, I18n.tr(hint))
        var s = o.opt(key)?.toString() ?: ""
        if (number && s == "0") s = ""
        e.setText(s)
        if (number) e.inputType = InputType.TYPE_CLASS_NUMBER
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(ed: Editable) {
                val t = ed.toString().trim()
                o.set(key, if (number) t.toIntOrNull() ?: 0 else t)
            }
        })
        box.addView(e, LinearLayout.LayoutParams(-1, -2))
    }

    private fun switch(box: LinearLayout, title: String, hint: String?, o: JSONObject, key: String, def: Boolean) {
        box.addView(kit.switchRow(title, hint, o.optBoolean(key, def)) { _, checked -> o.set(key, checked) })
    }

    /** Editor of one Trakt list: source, filters, Radarr and Sonarr options, schedule and removal. */
    private fun editList(w: JSONObject, isNew: Boolean) {
        if (!TraktApi.isConnected(act)) {
            kit.toast(I18n.tr("Connect your Trakt account first."))
            return
        }
        val d = androidx.activity.ComponentDialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = UiKit.column(act)
        root.setPadding(dp(18), dp(16), dp(18), dp(12))
        root.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
        root.addView(UiKit.title(act, I18n.tr(if (isNew) "New Trakt list" else "Edit Trakt list")))
        val f = UiKit.column(act)
        f.setPadding(0, dp(6), 0, dp(6))
        root.addView(ScrollView(act).apply { addView(f) }, LinearLayout.LayoutParams(-1, 0, 1f))

        field(f, "Name", "Shown in this page", w, "name", false)
        switch(f, "On", "Off keeps the list but never runs it.", w, "enabled", true)

        // source
        f.addView(kit.divider())
        f.addView(kit.subtitle("Source"))
        val srcExtra = UiKit.column(act)
        lateinit var drawExtra: () -> Unit
        f.addView(choiceRow("Where the titles come from", TraktLists.SOURCES, w.optString("source", "watchlist")) {
            w.set("source", it)
            drawExtra()
        })
        f.addView(srcExtra)
        drawExtra = {
            srcExtra.removeAllViews()
            when (val src = w.optString("source", "watchlist")) {
                "personal", "liked" -> addListPicker(srcExtra, w, src == "liked")
                "url" -> field(srcExtra, "List address", "https://trakt.tv/users/NAME/lists/LIST", w, "list_url", false)
                "watched" -> srcExtra.addView(choiceRow("Period", TraktLists.PERIODS, w.optString("period", "weekly")) { w.set("period", it) })
            }
            if (w.optString("source", "watchlist") !in setOf("watchlist", "personal", "liked", "url")) {
                field(srcExtra, "How many titles", "1 to 100 (top of the list)", w, "limit", true)
            }
        }
        drawExtra()
        f.addView(choiceRow("Movies, series or both", TraktLists.KINDS, w.optString("kind", "both")) { w.set("kind", it) })

        // filters
        f.addView(kit.divider())
        f.addView(kit.subtitle("Filters"))
        field(f, "From year", "Empty = any", w, "year_from", true)
        field(f, "To year", "Empty = any", w, "year_to", true)
        field(f, "Lowest Trakt rating (%)", "0 to 100. Empty = any", w, "min_rating", true)
        field(f, "Only these genres", "Comma separated Trakt genres: action, comedy, drama, science-fiction, animation... Empty = all", w, "genres_in", false)
        field(f, "Never these genres", "Comma separated, for example horror, reality", w, "genres_out", false)
        field(f, "Original languages", "Two-letter codes, comma separated: en, ar, fr... Empty = all", w, "languages", false)
        switch(f, "Skip movies I already watched", "Uses your Trakt history.", w, "skip_watched", true)

        // radarr / sonarr
        val r = w.optJSONObject("radarr") ?: JSONObject().also { w.set("radarr", it) }
        val s = w.optJSONObject("sonarr") ?: JSONObject().also { w.set("sonarr", it) }
        f.addView(kit.divider())
        f.addView(kit.subtitle("Radarr (movies)"))
        val rBox = UiKit.column(act)
        f.addView(rBox)
        f.addView(kit.divider())
        f.addView(kit.subtitle("Sonarr (series)"))
        val sBox = UiKit.column(act)
        f.addView(sBox)
        rBox.addView(choiceRow("Minimum availability", TraktLists.MIN_AVAIL, r.optString("min_avail", "released")) { r.set("min_avail", it) })
        switch(rBox, "Monitor the movie", null, r, "monitored", true)
        switch(rBox, "Search right away", "Radarr looks for a release as soon as it is added.", r, "search", true)
        sBox.addView(choiceRow("Episodes to monitor", TraktLists.MONITOR, s.optString("monitor", "all")) { s.set("monitor", it) })
        sBox.addView(choiceRow("Series type", TraktLists.SERIES_TYPE, s.optString("type", "standard")) { s.set("type", it) })
        switch(sBox, "Season folders", null, s, "season_folder", true)
        switch(sBox, "Search right away", "Sonarr looks for the monitored episodes as soon as it is added.", s, "search", true)
        addArrChoices(rBox, r, true)
        addArrChoices(sBox, s, false)

        // behaviour
        f.addView(kit.divider())
        f.addView(kit.subtitle("Behaviour"))
        f.addView(choiceRow("How often", TraktLists.INTERVALS, w.optInt("interval", 60).toString()) { v -> v.toIntOrNull()?.let { w.set("interval", it) } })
        f.addView(choiceRow("When a title leaves the Trakt list", TraktLists.ON_REMOVE, w.optString("on_remove", "none")) { w.set("on_remove", it) })
        if (isNew || w.optJSONObject("state") == null) {
            f.addView(choiceRow("First run", TraktLists.FIRST_RUN, w.optString("first_run", "all")) { w.set("first_run", it) })
        }
        UiStyle.styleAllSwitches(act, f)

        // buttons
        val btns = UiKit.row(act)
        btns.setPadding(0, dp(10), 0, 0)
        val cancel = UiKit.outline(act, buttonLabel("CANCEL")) { d.dismiss() }
        val preview = UiKit.tonal(act, buttonLabel("PREVIEW")) {
            TraktLists.save(act, w)
            runList(w.optString("id"), true)
        }
        val save = UiKit.primary(act, buttonLabel("SAVE")) {
            TraktLists.save(act, w)
            d.dismiss()
            redraw?.run()
        }
        btns.addView(cancel, LinearLayout.LayoutParams(0, dp(40), 1f))
        btns.addView(preview, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(6) })
        btns.addView(save, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(6) })
        root.addView(btns)
        if (!isNew) {
            root.addView(UiKit.danger(act, buttonLabel("DELETE THIS LIST")) {
                TraktLists.delete(act, w.optString("id"))
                d.dismiss()
                redraw?.run()
            }, full(38, 6))
        }
        d.setContentView(I18n.attach(root))
        kit.applyDialogWindow(d, 0.94f)
        val dm = act.resources.displayMetrics
        d.window?.setLayout((dm.widthPixels * 0.94).toInt(), (dm.heightPixels * 0.88).toInt())
        kit.safeShow(d)
    }

    /** "Choose the list" for the user's own lists or the lists they liked. */
    private fun addListPicker(box: LinearLayout, w: JSONObject, liked: Boolean) {
        val chosen = kit.caption(w.optString("list_name", "").ifEmpty { I18n.tr("No list chosen") }, 6, 4)
        chosen.setTextColor(AppTheme.accent())
        box.addView(chosen)
        val pick = UiKit.outline(act, buttonLabel("CHOOSE THE LIST")) {
            kit.runBg {
                try {
                    val ls = if (liked) TraktLists.likedLists(act) else TraktLists.myLists(act)
                    kit.ui {
                        if (ls.isEmpty()) {
                            kit.toast(I18n.tr("No lists found on Trakt."))
                            return@ui
                        }
                        val labels = ls.map { x ->
                            if (liked) x[0] + " · @" + x[1] else x[0] + if (x[2].isEmpty()) "" else " · " + I18n.tr(x[2])
                        }.toTypedArray()
                        com.medram.aurelserver.ui.ThemedAlert(act).setTitle(I18n.tr("CHOOSE THE LIST"))
                            .setItems(labels) { _, which ->
                                val x = ls[which]
                                w.set("list_name", x[0])
                                if (liked) {
                                    w.set("list_user", x[1])
                                    w.set("list_slug", x[2])
                                } else {
                                    w.set("list_user", "me")
                                    w.set("list_slug", x[1])
                                }
                                chosen.text = x[0]
                            }.show()
                    }
                } catch (t: Throwable) {
                    kit.ui { kit.toast(t.message.toString()) }
                }
            }
        }
        box.addView(pick, full(40))
    }

    /** Quality profile, root folder and tags of Radarr / Sonarr, read from the running service. */
    private fun addArrChoices(box: LinearLayout, o: JSONObject, radarr: Boolean) {
        val wait = UiKit.caption(act, I18n.tr("Reading profiles and folders..."))
        box.addView(wait)
        kit.runBg {
            var err: String? = null
            val ch = try {
                TraktLists.arrChoices(act, radarr)
            } catch (t: Throwable) {
                err = t.message
                null
            }
            kit.ui {
                if (!kit.isUiAlive) return@ui
                if (ch == null) {
                    wait.text = I18n.tr(
                        if (radarr) "Radarr is not running: its first quality profile and folder will be used."
                        else "Sonarr is not running: its first quality profile and folder will be used.",
                    ) + if (err != null) "\n$err" else ""
                    return@ui
                }
                box.removeView(wait)
                box.addView(choiceRow("Quality profile", toChoices(ch["quality"], "First profile"), o.optInt("quality", 0).toString()) { v ->
                    v.toIntOrNull()?.let { o.set("quality", it) }
                }, 0)
                box.addView(choiceRow("Root folder", toChoices(ch["root"], "First folder"), o.optString("root", "").ifEmpty { "0" }) { v ->
                    o.set("root", if (v == "0") "" else v)
                }, 1)
                val tags = ch["tags"]
                if (!tags.isNullOrEmpty()) box.addView(tagsRow(o, tags), 2)
            }
        }
    }

    private fun tagsRow(o: JSONObject, tags: List<Array<String>>): View {
        val tv = UiKit.caption(act, "")
        fun selected(id: String): Boolean {
            val sel = o.optJSONArray("tags") ?: return false
            return (0 until sel.length()).any { sel.optInt(it).toString() == id }
        }
        val show = {
            val names = tags.filter { selected(it[0]) }.joinToString(", ") { it[1] }
            tv.text = I18n.tr("Tags") + ": " + names.ifEmpty { I18n.tr("none") }
        }
        show()
        tv.setTextColor(AppTheme.accent())
        tv.setPadding(0, dp(10), 0, dp(4))
        tv.setOnClickListener {
            val labels = tags.map { it[1] }.toTypedArray()
            val checked = BooleanArray(tags.size) { selected(tags[it][0]) }
            com.medram.aurelserver.ui.ThemedAlert(act).setTitle(I18n.tr("Tags"))
                .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(I18n.tr("OK")) { _, _ ->
                    val a = JSONArray()
                    tags.forEachIndexed { i, t -> if (checked[i]) a.put(t[0].toInt()) }
                    o.set("tags", a)
                    show()
                }
                .setNegativeButton(I18n.tr("CANCEL"), null).show()
        }
        return tv
    }

    private fun toChoices(l: List<Array<String>>?, firstLabel: String): Array<Array<String>> =
        (listOf(arrayOf("0", firstLabel)) + (l ?: emptyList())).toTypedArray()

    /** Runs a list (or previews it) and shows the report. */
    private fun runList(id: String, preview: Boolean) {
        kit.toast(I18n.tr(if (preview) "Reading the list..." else "Running the list..."), false)
        kit.runBg {
            val rep = TraktLists.run(act, id, preview)
            kit.ui {
                if (!kit.isUiAlive) return@ui
                kit.showTextDialog(I18n.tr(if (preview) "Preview" else "Result"), rep.joinToString("\n"))
                redraw?.run()
            }
        }
    }

    private fun showLog(id: String) {
        val log = TraktLists.find(act, id)?.optJSONObject("state")?.optJSONArray("log")
        val text = (0 until (log?.length() ?: 0)).joinToString("") { log!!.optString(it) + "\n" }
        kit.showTextDialog(I18n.tr("Log"), text.ifEmpty { I18n.tr("Nothing yet.") })
    }

    /** How a title counts as watched: the Stremio addon's switch, share and minimum stretch, and Jellyfin's own share. */
    private fun buildWatchedBox(): View {
        val box = UiKit.column(act)
        box.addView(kit.divider())
        box.addView(kit.subtitle("When does a title count as watched?"))
        val addon = AddonManager.get(act).addon(AddonManager.STREMIO)
        if (addon == null) {
            box.addView(kit.caption(I18n.tr(
                "The Stremio & Nuvio addon is not installed. Install it in Settings > Addons & Subtitles so what you watch there reaches Jellyfin and Trakt.",
            ), 4, 4))
        } else {
            box.addView(kit.caption(I18n.tr(
                "Linked with the Stremio & Nuvio addon: a title played there is marked as watched in Jellyfin, which sends it to Trakt at once.",
            ), 4, 4))
            if (addon.getSetting("watched_pct").isNullOrEmpty()) {
                box.addView(UiKit.caption(act, I18n.tr("Update the Stremio & Nuvio addon (Settings > Addons & Subtitles) to change these.")))
            } else {
                box.addView(kit.switchRow("Mark Stremio / Nuvio plays as watched",
                    "Turn off to keep Stremio from changing your watched list.",
                    addon.getSetting("mark_watched") == "true") { _, checked -> addon.setSetting("mark_watched", checked.toString()) })
                kit.textSetting(box, "Watched after (% of the file played in Stremio / Nuvio)", "50 to 100. Default 90.",
                    getter = { addon.getSetting("watched_pct") },
                    saver = { addon.setSetting("watched_pct", it.trim()) == null })
                kit.textSetting(box, "Smallest stretch that counts (MB)",
                    "Players also read the end of a file for its index; a read shorter than this never marks a title as watched. Default 4.",
                    getter = { addon.getSetting("watched_min_mb") },
                    saver = { addon.setSetting("watched_min_mb", it.trim()) == null })
            }
        }
        val jf = UiKit.column(act)
        box.addView(jf)
        kit.runBg {
            val cur = TraktSync.getJellyfinWatchedPct(act)
            if (cur < 0) return@runBg
            kit.ui {
                if (!kit.isUiAlive) return@ui
                kit.textSetting(jf, "Watched after (% of the file played in Jellyfin)",
                    "50 to 100. Jellyfin's own setting for its players. Default 90.",
                    getter = { cur.toString() },
                    saver = { v ->
                        val n = v.trim().toIntOrNull()
                        if (n == null || n < 50 || n > 100) {
                            false
                        } else {
                            kit.runBg {
                                TraktSync.setJellyfinWatchedPct(act, n)?.let { err -> kit.ui { kit.toast(err) } }
                            }
                            true
                        }
                    })
            }
        }
        return box
    }
}
