package com.medram.aurelserver.settings

import androidx.appcompat.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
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
import com.medram.aurelserver.ui.F
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings > Trakt, in three pages: the user's own Trakt application and sign-in, the watched history, and the lists
 * whose titles are added to Radarr / Sonarr.
 */
class TraktSettings(private val kit: SettingsKit) {
    private val act = kit.act
    /** One per page that was opened: draws its changing parts again. */
    private val redraws = LinkedHashMap<String, Runnable>()
    private val redraw = Runnable { redraws.values.forEach { it.run() } }

    /** Redraws the pages with fresh values (no-op until they are built). */
    fun refresh() = redraw.run()

    private fun dp(v: Int) = kit.dp(v)
    private fun stamp(ms: Long) = F.dateTime(ms)
    private fun full(top: Int = 8) = LinearLayout.LayoutParams(-1, dp(UiKit.CONTROL)).apply { topMargin = dp(top) }

    fun build(): View = kit.pages(SettingsPages.TRAKT,
        "Account" to ::accountPage, "History" to ::historyPage, "Lists" to ::listsPage)

    private fun open(url: String) = try {
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (t: Throwable) {
        kit.toast(I18n.tr("Could not open the browser."))
    }

    // ---- account --------------------------------------------------------------------------------

    private fun accountPage(): View {
        val page = UiKit.column(act)
        val acc = kit.sectionCard()
        page.addView(kit.caption(I18n.tr("Trakt keeps a record of every film and episode you watch. Connect it once and the server keeps it up to date."), 4, 12))
        page.addView(acc)
        val accStatus = UiKit.text(act, "", 15f, AppTheme.text(), UiKit.MEDIUM)
        acc.addView(accStatus)
        val connect = UiKit.primary(act, buttonLabel("CONNECT TO TRAKT")) { signIn(false) }
        acc.addView(connect, full())
        val manual = UiKit.outline(act, buttonLabel("SIGN IN WITH A CODE INSTEAD")) { signIn(true) }
        acc.addView(manual, full())
        val disconnect = UiKit.danger(act, buttonLabel("DISCONNECT ACCOUNT")) {
            TraktApi.disconnect(act)
            refresh()
        }
        acc.addView(disconnect, full())

        val setup = UiKit.column(act)
        setup.addView(kit.sectionHeader("Before the first sign-in"))
        val app = kit.sectionCard()
        setup.addView(app)
        app.addView(kit.caption(I18n.tr("Trakt asks everyone to make a free app entry of their own. It takes two minutes."), 0, 8))
        app.addView(UiKit.body(act, I18n.tr("1. Open the Trakt page and make an app. Any name will do.")))
        app.addView(UiKit.tonal(act, buttonLabel("OPEN THE TRAKT PAGE")) { open(TraktApi.NEW_APP_PAGE) }, full())
        app.addView(UiKit.body(act, I18n.tr("2. Copy these two lines into Redirect URIs, one per line.")).apply { setPadding(0, dp(16), 0, 0) })
        app.addView(kit.copyRow("1", TraktApi.REDIRECT_APP, true, "Redirect URI", TraktApi.REDIRECT_APP))
        app.addView(kit.copyRow("2", TraktApi.REDIRECT_OOB, true, "Redirect URI", TraktApi.REDIRECT_OOB))
        app.addView(UiKit.body(act, I18n.tr("3. Save the app, copy its Client ID and paste it here.")).apply { setPadding(0, dp(12), 0, 0) })
        kit.textSetting(
            app, "Client ID", "It is on the page of your app on Trakt. The secret is not needed.",
            getter = { TraktApi.getClientId(act) },
            saver = { v ->
                (v.trim().length >= 20).also { ok ->
                    if (ok) {
                        TraktApi.setClientId(act, v)
                        app.post { refresh() }
                    }
                }
            },
        )
        page.addView(setup)

        redraws["account"] = Runnable {
            val hasId = TraktApi.getClientId(act).isNotEmpty()
            val on = TraktApi.isConnected(act)
            val user = TraktApi.getUser(act)
            accStatus.text = when {
                on -> if (user.isEmpty()) I18n.tr("Connected") else F.tf("Connected as {0}", user)
                hasId -> I18n.tr("Not connected yet")
                else -> I18n.tr("Do the three steps below first.")
            }
            accStatus.setTextColor(if (on) AppTheme.success() else AppTheme.text())
            connect.visibility = if (hasId && !on) View.VISIBLE else View.GONE
            manual.visibility = connect.visibility
            disconnect.visibility = if (on) View.VISIBLE else View.GONE
            setup.visibility = if (on) View.GONE else View.VISIBLE
        }.also { it.run() }
        return page
    }

    // ---- watched history ------------------------------------------------------------------------

    private fun historyPage(): View {
        val page = UiKit.column(act)
        val sync = kit.sectionCard()
        page.addView(sync)
        val syncStatus = kit.caption("", 0, 8)
        sync.addView(syncStatus)
        val syncNow = UiKit.tonal(act, buttonLabel("SYNC NOW"), null)
        sync.addView(syncNow, full(0))
        syncNow.setOnClickListener {
            syncNow.isEnabled = false
            syncNow.text = buttonLabel("WORKING...")
            kit.runBg {
                val r = TraktSync.syncNow(act)
                kit.ui {
                    syncNow.isEnabled = true
                    syncNow.text = buttonLabel("SYNC NOW")
                    kit.toast(I18n.tr(r))
                    if (kit.isUiAlive) refresh()
                }
            }
        }

        page.addView(kit.sectionHeader("What is shared"))
        val share = kit.sectionCard()
        page.addView(share)
        share.addView(kit.switchRow("Send to Trakt", "What you finish in the library, Stremio or Nuvio is added to your history.",
            TraktSync.isPushEnabled(act)) { _, on -> TraktSync.setPushEnabled(act, on) })
        share.addView(kit.switchRow("Bring back from Trakt", "What you watched elsewhere is marked as watched in the library.",
            TraktSync.isPullEnabled(act)) { _, on -> TraktSync.setPullEnabled(act, on) })
        share.addView(kit.switchRow("Show what I am watching now", "Trakt shows the title while it plays and keeps your place.",
            TraktScrobble.isEnabled(act)) { _, on -> TraktScrobble.setEnabled(act, on) })
        val scrobbleStatus = kit.caption("", top = 2)
        share.addView(scrobbleStatus)
        share.addView(kit.switchRow("Other players on this phone too", "Any video player or addon, also for titles that are not in your library.",
            ExternalPlayback.isEnabled(act)) { _, on ->
            ExternalPlayback.setEnabled(act, on)
            refresh()
        })
        val externalNote = kit.caption(I18n.tr(
            "For this, Android must let Aurel Server see which title is playing. In the list that opens, turn on Aurel Server. Your notifications are never read."), 4, 0)
        share.addView(externalNote)
        val externalAccess = UiKit.tonal(act, buttonLabel("ALLOW ACCESS")) {
            try {
                act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (t: Throwable) {
                kit.toast(I18n.tr("Could not open the settings."))
            }
        }
        share.addView(externalAccess, full())

        page.addView(kit.sectionHeader("When a title counts as watched"))
        val watched = kit.sectionCard()
        page.addView(watched)
        fillWatched(watched)

        redraws["history"] = Runnable {
            val on = TraktApi.isConnected(act)
            syncNow.isEnabled = on
            val at = TraktSync.lastSyncAt(act)
            val res = TraktSync.lastResult(act)
            syncStatus.text = when {
                !on -> I18n.tr("Connect your Trakt account first.")
                at == 0L -> I18n.tr("Not synced yet.")
                else -> F.tf("Last sync: {0}", F.relTime(at)) + "\n" + I18n.tr(res)
            }
            syncStatus.setTextColor(if (on && res.startsWith("Failed")) AppTheme.danger() else AppTheme.textSecondary())
            val needAccess = ExternalPlayback.isEnabled(act) && !ExternalPlayback.hasAccess(act)
            externalAccess.visibility = if (needAccess) View.VISIBLE else View.GONE
            externalNote.visibility = externalAccess.visibility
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
        }.also { it.run() }
        return page
    }

    // ---- lists ----------------------------------------------------------------------------------

    private fun listsPage(): View {
        val page = UiKit.column(act)
        page.addView(kit.caption(I18n.tr("Titles in these Trakt lists are added to your server by themselves. Each list has its own filters."), 4, 12))
        val lists = kit.sectionCard()
        page.addView(lists)
        val listRows = UiKit.column(act)
        lists.addView(listRows)
        lists.addView(UiKit.primary(act, buttonLabel("ADD A LIST")) { editList(TraktLists.newList(), true) }, full())

        page.addView(kit.sectionHeader("The easy way"))
        val quick = kit.sectionCard()
        page.addView(quick)
        quick.addView(UiKit.body(act, I18n.tr("Make a private list called Download on Trakt. Whatever you add to it, on the website or in any Trakt app, is downloaded to your server.")))
        quick.addView(UiKit.tonal(act, buttonLabel("MAKE THE DOWNLOAD LIST")) {
            kit.toast(I18n.tr("Creating the list..."), false)
            kit.runBg {
                val msg = try {
                    if (TraktLists.createDownloadList(act) == "ALREADY") "The Download list already exists." else "The Download list was created on Trakt and added here."
                } catch (t: Throwable) { t.message ?: "Could not create the list." }
                kit.ui { if (kit.isUiAlive) { kit.toast(I18n.tr(msg)); refresh() } }
            }
        }, full())
        redraws["lists"] = Runnable { drawLists(listRows) }.also { it.run() }
        return page
    }

    private fun drawLists(listRows: LinearLayout) {
        listRows.removeAllViews()
        val all = TraktLists.all(act)
        if (all.length() == 0) listRows.addView(UiKit.caption(act, I18n.tr("No lists yet.")))
        for (i in 0 until all.length()) {
            val l = all.optJSONObject(i) ?: continue
            val row = UiKit.inset(act)
            row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            row.addView(UiKit.text(act, l.optString("name"), 15f, AppTheme.text(), UiKit.BOLD))
            val sub = listOf(
                I18n.tr(TraktLists.label(TraktLists.SOURCES, l.optString("source"))),
                I18n.tr(TraktLists.label(TraktLists.KINDS, l.optString("kind"))),
                I18n.tr(TraktLists.label(TraktLists.INTERVALS, l.optInt("interval", 60).toString())),
            ).joinToString(" · ") + if (l.optBoolean("enabled", true)) "" else " · " + I18n.tr("Off")
            row.addView(UiKit.caption(act, sub))
            val st = l.optJSONObject("state")
            if (st != null && st.optString("last_result").isNotEmpty()) {
                row.addView(UiKit.caption(act, stamp(st.optLong("last_run")) + " · " + I18n.tr(st.optString("last_result"))).apply {
                    setTextColor(if (st.optString("last_result").startsWith("Failed")) AppTheme.danger() else AppTheme.textMuted())
                })
            }
            val btns = UiKit.row(act)
            btns.setPadding(0, dp(6), 0, 0)
            val edit = UiKit.outline(act, buttonLabel("EDIT")) { runCatching { editList(JSONObject(l.toString()), false) } }
            val runNow = UiKit.tonal(act, buttonLabel("RUN NOW")) { runList(l.optString("id"), false) }
            val log = UiKit.outline(act, buttonLabel("LOG")) { showLog(l.optString("id")) }
            btns.addView(edit, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f))
            btns.addView(runNow, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginStart = dp(6) })
            btns.addView(log, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginStart = dp(6) })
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
                        if (kit.isUiAlive) redraw.run()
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
        row.addView(UiKit.text(act, I18n.tr(title), 15f, AppTheme.text(), UiKit.MEDIUM))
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
        box.addView(UiKit.text(act, I18n.tr(title), 15f, AppTheme.text(), UiKit.MEDIUM).apply { setPadding(0, dp(10), 0, dp(2)) })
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
            redraw.run()
        }
        btns.addView(cancel, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f))
        btns.addView(preview, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginStart = dp(6) })
        btns.addView(save, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginStart = dp(6) })
        root.addView(btns)
        if (!isNew) {
            root.addView(UiKit.danger(act, buttonLabel("DELETE THIS LIST")) {
                TraktLists.delete(act, w.optString("id"))
                d.dismiss()
                redraw.run()
            }, full())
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
        box.addView(pick, full(0))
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
                kit.showTextDialog(I18n.tr(if (preview) "Preview" else "Result"), rep.joinToString("\n") { I18n.tr(it) })
                redraw.run()
            }
        }
    }

    private fun showLog(id: String) {
        val log = TraktLists.find(act, id)?.optJSONObject("state")?.optJSONArray("log")
        val text = (0 until (log?.length() ?: 0)).joinToString("\n") { I18n.tr(log!!.optString(it)) }
        kit.showTextDialog(I18n.tr("Log"), text.ifEmpty { I18n.tr("Nothing yet.") })
    }

    /** How a title counts as watched: the Stremio addon's switch and shares, and the library's own share. */
    private fun fillWatched(box: LinearLayout) {
        val jf = UiKit.column(act)
        box.addView(jf)
        val addon = AddonManager.get(act).addon(AddonManager.STREMIO)
        when {
            addon == null -> box.addView(kit.caption(I18n.tr(
                "For Stremio and Nuvio, install the addon first: Settings, then Watch in other apps."), 4, 0))
            addon.getSetting("watched_pct").isNullOrEmpty() -> box.addView(kit.caption(I18n.tr(
                "For Stremio and Nuvio, update the addon first: Settings, then Watch in other apps."), 4, 0))
            else -> {
                box.addView(kit.switchRow("Titles played in Stremio or Nuvio count too", null,
                    addon.getSetting("mark_watched") == "true") { _, checked -> addon.setSetting("mark_watched", checked.toString()) })
                kit.textSetting(box, "In Stremio and Nuvio, after (%)", "50 to 100. It is 90 at first.",
                    getter = { addon.getSetting("watched_pct") },
                    saver = { addon.setSetting("watched_pct", it.trim()) == null })
                kit.textSetting(box, "Ignore short reads (MB)", "Players also read a bit of a file without playing it. It is 4 at first.",
                    getter = { addon.getSetting("watched_min_mb") },
                    saver = { addon.setSetting("watched_min_mb", it.trim()) == null })
            }
        }
        kit.runBg {
            val cur = TraktSync.getJellyfinWatchedPct(act)
            if (cur < 0) return@runBg
            kit.ui {
                if (!kit.isUiAlive) return@ui
                kit.textSetting(jf, "In the library, after (%)", "50 to 100. It is 90 at first.",
                    getter = { cur.toString() },
                    saver = { v ->
                        val n = v.trim().toIntOrNull()
                        if (n == null || n !in 50..100) {
                            false
                        } else {
                            kit.runBg { TraktSync.setJellyfinWatchedPct(act, n)?.let { err -> kit.ui { kit.toast(err) } } }
                            true
                        }
                    })
            }
        }
    }

    companion object {
        fun summary(c: android.content.Context): String {
            if (!TraktApi.isConnected(c)) return F.tr("Not connected yet")
            val user = TraktApi.getUser(c)
            return if (user.isEmpty()) F.tr("Connected") else F.tf("Connected as {0}", user)
        }
    }
}
