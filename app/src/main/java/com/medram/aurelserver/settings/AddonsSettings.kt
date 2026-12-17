package com.medram.aurelserver.settings

import androidx.appcompat.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.jellyarr.addons.api.Addon
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.AddonManager
import com.medram.aurelserver.services.AddonUpdater
import com.medram.aurelserver.services.JellyfinSubtitlesPlugin
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Settings > Addons & Subtitles: Jellyfin's languages, automatic subtitles and intro skipping ([SubtitlesSettings]),
 * then every addon. A code addon (Stremio & Nuvio) is installed, updated and removed
 * here and draws its own settings from what it describes (`Addon.describe()`); the Jellyfin plugin keeps its card.
 */
class AddonsSettings(private val kit: SettingsKit, private val restartJellyfin: Runnable) {
    private val act = kit.act
    private var redraw: Runnable? = null

    private val subtitles = SubtitlesSettings(kit)

    /** Redraws the section with fresh values (no-op until it is built). */
    fun refresh() {
        subtitles.refresh()
        redraw?.run()
    }
    private var pluginRefresh: Runnable? = null

    /** Text of the addon's activity box while it is open (kept across refreshes). */
    private var activityText: String? = null

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(subtitles.build())
        section.addView(kit.sectionHeader("STREMIO & NUVIO"))
        val card = kit.sectionCard()
        section.addView(card)
        section.addView(kit.sectionHeader("JELLYFIN SUBTITLES"))
        section.addView(buildSubtitlesPluginCard())
        section.addView(kit.caption(I18n.tr(
            "Addons come from the aurel-addons repository: they are checked for updates every 12 hours, verified and installed by the app itself.",
        ), top = 8).apply { setPadding(dp(4), dp(8), dp(4), 0) })
        redraw = Runnable { renderStremioCard(card) }
        redraw?.run()
        return section
    }

    private fun renderStremioCard(card: LinearLayout) {
        val am = AddonManager.get(act)
        val id = AddonManager.STREMIO
        card.removeAllViews()
        val have = am.installedVersion(id)
        val avail = AddonUpdater.availableVersion(act, id)
        val update = have != null && avail != null && JellyfinSubtitlesPlugin.compare(avail, have) > 0
        val addon = am.addon(id)

        card.addView(UiKit.text(act, "Stremio & Nuvio", 15f, AppTheme.text(), UiKit.BOLD))
        card.addView(kit.caption(
            if (have == null) I18n.tr("Not installed")
            else I18n.tr("Installed") + " " + have + if (update) " · " + I18n.tr("update available") + " " + avail else "",
            top = 2, bottom = 6,
        ).apply { setTextColor(if (update) AppTheme.warning() else AppTheme.textSecondary()) })

        // install / update / remove
        val btns = UiKit.row(act)
        val main = UiKit.primary(act, buttonLabel(if (have == null) "INSTALL" else if (update) "UPDATE" else "CHECK FOR UPDATE"), null)
        main.setOnClickListener {
            main.isEnabled = false
            main.text = buttonLabel("WORKING...")
            kit.runBg {
                val err = try {
                    am.clearRemoved(id)
                    AddonUpdater.checkNow(act)
                    am.reload(id)
                } catch (t: Throwable) {
                    t.message.toString()
                }
                kit.ui {
                    if (err != null) kit.toast(err)
                    if (kit.isUiAlive) redraw?.run()
                }
            }
        }
        btns.addView(main, LinearLayout.LayoutParams(0, dp(42), 1f))
        if (have != null) {
            val remove = UiKit.outline(act, buttonLabel("REMOVE")) {
                am.remove(id)
                kit.toast(I18n.tr("Removed. Install it again from here any time."), false)
                redraw?.run()
            }
            btns.addView(remove, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(8) })
        }
        card.addView(btns)
        card.addView(kit.switchRow(
            "Update automatically",
            "Newer versions are downloaded and verified in the background and used the next time the app starts.",
            am.isAutoUpdate(id),
        ) { _, checked -> am.setAutoUpdate(id, checked) })

        if (have != null && addon == null) {
            val le = am.lastError(id)
            card.addView(kit.caption(
                if (le != null) I18n.tr("Could not load the addon:") + " " + le else I18n.tr("The addon is not running yet."),
            ).apply { setTextColor(AppTheme.danger()) })
            return
        }
        if (addon == null) return

        try {
            drawDescription(card, addon, JSONObject(addon.describe()))
        } catch (t: Throwable) {
            card.addView(kit.caption(t.message.toString()).apply { setTextColor(AppTheme.danger()) })
        }
        pluginRefresh?.run()
    }

    /** What the addon describes about itself: status, links, actions, setting groups, activity box. */
    private fun drawDescription(card: LinearLayout, addon: Addon, d: JSONObject) {
        card.addView(kit.divider())
        card.addView(kit.caption(d.optString("description"), bottom = 4))
        card.addView(kit.caption(d.optString("status")).apply {
            setTextColor(if (d.optBoolean("running")) AppTheme.accent() else AppTheme.textSecondary())
        })

        val links = d.optJSONArray("links")
        if (links != null && links.length() > 0) {
            card.addView(UiKit.overline(act, I18n.tr("Addon URL")))
            for (i in 0 until links.length()) {
                val l = links.getJSONObject(i)
                card.addView(kit.copyRow(l.optString("label"), l.optString("url"), true, "Aurel addon URL", l.optString("url")))
            }
        }
        val warn = d.optString("warning")
        if (warn.isNotEmpty()) card.addView(kit.caption(warn, 4, 4).apply { setTextColor(AppTheme.danger()) })

        val actions = d.optJSONArray("actions") ?: JSONArray()
        for (i in 0 until actions.length()) {
            val a = actions.getJSONObject(i)
            if (a.optString("id") == "activity") continue // shown below as its own box
            val label = a.optString("label")
            val b: Button = when {
                a.optBoolean("danger") -> UiKit.outline(act, label, null)
                a.optBoolean("primary") -> UiKit.primary(act, label, null)
                else -> UiKit.tonal(act, label, null)
            }
            b.setOnClickListener { runAction(addon, a) }
            card.addView(b, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        }

        val groups = d.optJSONArray("groups") ?: JSONArray()
        for (g in 0 until groups.length()) {
            val grp = groups.getJSONObject(g)
            card.addView(kit.divider())
            card.addView(UiKit.text(act, grp.optString("title"), 13.5f, AppTheme.text(), UiKit.BOLD))
            val fields = grp.optJSONArray("fields") ?: continue
            for (f in 0 until fields.length()) addField(card, addon, fields.getJSONObject(f))
        }

        if ((0 until actions.length()).any { actions.getJSONObject(it).optString("id") == "activity" }) {
            addActivityBox(card, addon)
        }
    }

    private fun addActivityBox(card: LinearLayout, addon: Addon) {
        card.addView(kit.divider())
        card.addView(kit.subtitle("Recent activity"))
        card.addView(kit.caption(I18n.tr(
            "How long each step took (Jellyfin, subtitles) and the speed of the video. If something is slow, this shows where.",
        ), 2, 6))
        val box = UiKit.mono(act, activityText ?: "").apply {
            textSize = 10.5f
            textDirection = View.TEXT_DIRECTION_LTR
        }
        card.addView(box)
        val row = UiKit.row(act)
        val show = UiKit.outline(act, buttonLabel("REFRESH")) {
            runCatching {
                activityText = JSONObject(addon.call("activity", "")).optString("text")
                box.text = activityText
            }
        }
        val copy = UiKit.tonal(act, buttonLabel("COPY")) { kit.copyToClipboard("Aurel Server activity", box.text.toString()) }
        row.addView(show, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        row.addView(copy, LinearLayout.LayoutParams(0, dp(38), 1f))
        card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    /** One setting of a code addon, drawn from its description. */
    private fun addField(card: LinearLayout, addon: Addon, f: JSONObject) {
        val key = f.optString("key")
        val type = f.optString("type")
        val label = f.optString("label")
        val hint = f.optString("hint")
        when (type) {
            "bool" -> card.addView(kit.switchRow(label, hint, addon.getSetting(key) == "true") { _, checked ->
                addon.setSetting(key, checked.toString())?.let { kit.toast(it) }
                if (key == "enabled") redraw?.run()
            })
            "choice" -> {
                val opts = f.optJSONArray("options") ?: JSONArray()
                card.addView(UiKit.text(act, label, 12.5f, AppTheme.text(), UiKit.MEDIUM).apply { setPadding(0, dp(12), 0, dp(2)) })
                if (hint.isNotEmpty()) card.addView(kit.caption(hint, bottom = 4))
                val cycle = UiKit.outline(act, "", null)
                val show = {
                    val cur = addon.getSetting(key)
                    for (i in 0 until opts.length()) {
                        val o = opts.optJSONArray(i)
                        if (o != null && o.optString(0) == cur) cycle.text = o.optString(1)
                    }
                }
                cycle.setOnClickListener {
                    if (opts.length() == 0) return@setOnClickListener
                    val cur = addon.getSetting(key)
                    val at = (0 until opts.length()).lastOrNull { opts.optJSONArray(it)?.optString(0) == cur } ?: 0
                    addon.setSetting(key, opts.optJSONArray((at + 1) % opts.length()).optString(0))?.let { kit.toast(it) }
                    show()
                }
                show()
                card.addView(cycle, LinearLayout.LayoutParams(-1, dp(40)))
            }
            else -> {
                val testId = f.optString("test")
                kit.textSetting(
                    card, label, hint,
                    getter = { addon.getSetting(key) },
                    saver = { addon.setSetting(key, it) == null },
                    multiline = type == "area", secret = type == "secret",
                    tester = if (testId.isEmpty()) null else { typed ->
                        try {
                            JSONObject(addon.call("test:$testId", typed)).optString("text")
                        } catch (t: Throwable) {
                            t.message.toString()
                        }
                    },
                )
            }
        }
    }

    private fun runAction(addon: Addon, a: JSONObject) {
        val go = {
            try {
                val text = JSONObject(addon.call(a.optString("id"), "")).optString("text")
                when (a.optString("id")) {
                    "nuvio_url" -> openInNuvio(text)
                    "configure_url" -> try {
                        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
                    } catch (t: Throwable) {
                        kit.toast(I18n.tr("No browser found."), false)
                    }
                    else -> {
                        kit.toast(text)
                        redraw?.run()
                    }
                }
            } catch (t: Throwable) {
                kit.toast(t.message.toString())
            }
        }
        val confirm = a.optString("confirm")
        if (confirm.isEmpty()) {
            go()
            return
        }
        com.medram.aurelserver.ui.ThemedAlert(act).setMessage(confirm)
            .setPositiveButton(a.optString("label")) { _, _ -> go() }
            .setNegativeButton(I18n.tr("Cancel"), null).show()
    }

    /**
     * Hands the addon address to Nuvio: the URL is copied first (so it can always be pasted), then Nuvio is opened
     * on the address (if it handles stremio:// links) or simply opened. Without Nuvio, any app that handles
     * stremio:// links is offered, and otherwise the address stays in the clipboard.
     */
    private fun openInNuvio(url: String) {
        kit.copyToClipboard("Aurel addon URL", url)
        val pm = act.packageManager
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(url.replaceFirst(Regex("^https?://"), "stremio://")))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        fun isNuvio(pkg: String, label: CharSequence?) =
            pkg.lowercase(Locale.ROOT).contains("nuvio") || label?.toString()?.lowercase(Locale.ROOT)?.contains("nuvio") == true
        try {
            // 1. an app named Nuvio that takes stremio:// links: opens straight on the addon
            pm.queryIntentActivities(link, 0).firstOrNull { isNuvio(it.activityInfo.packageName, it.loadLabel(pm)) }?.let {
                act.startActivity(Intent(link).setPackage(it.activityInfo.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                kit.toast(I18n.tr("URL copied. If Nuvio does not add it by itself: Settings > Addons > Add addon > paste."))
                return
            }
            // 2. Nuvio is installed but does not take the link: open it, the URL is in the clipboard
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            for (ri in pm.queryIntentActivities(launcher, 0)) {
                if (!isNuvio(ri.activityInfo.packageName, ri.loadLabel(pm))) continue
                val i = pm.getLaunchIntentForPackage(ri.activityInfo.packageName) ?: continue
                act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                kit.toast(I18n.tr("URL copied. In Nuvio: Settings > Addons > Add addon > paste."))
                return
            }
            // 3. any app that handles stremio:// links
            if (pm.queryIntentActivities(link, 0).isNotEmpty()) {
                act.startActivity(Intent.createChooser(link, "Aurel Server").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                kit.toast(I18n.tr("URL copied. In the app: Addons > Add addon > paste."))
                return
            }
        } catch (_: Throwable) {
            // fall through to the clipboard
        }
        kit.toast(I18n.tr("Nuvio is not installed here. URL copied: paste it in Nuvio or Stremio > Addons."))
    }

    /** Install, update and remove the Jellyarr Subtitles plugin of Jellyfin, and what Jellyfin says about it. */
    private fun buildSubtitlesPluginCard(): View {
        val card = kit.sectionCard()
        card.addView(kit.subtitle("Search for subtitles inside Jellyfin"))
        card.addView(kit.caption(I18n.tr(
            "Adds an Aurel Server source to Jellyfin's own Search for subtitles. It asks this app, so it uses the same sources and ranking as the Stremio & Nuvio addon, which must be turned on.",
        ), 2, 6))
        val status = kit.caption("", 2, 6)
        card.addView(status)

        val install = UiKit.primary(act, buttonLabel("INSTALL"), null)
        card.addView(install, LinearLayout.LayoutParams(-1, dp(42)))
        val restart = UiKit.tonal(act, buttonLabel("RESTART JELLYFIN"), null)
        card.addView(restart, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
        val remove = UiKit.outline(act, buttonLabel("REMOVE"), null)
        card.addView(remove, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
        card.addView(kit.switchRow(
            "Install automatically", "Installed and kept up to date every time Jellyfin starts.",
            JellyfinSubtitlesPlugin.isAutoInstall(act),
        ) { _, checked -> JellyfinSubtitlesPlugin.setAutoInstall(act, checked) })

        fun show(text: String, color: Int) {
            status.text = text
            status.setTextColor(color)
        }
        pluginRefresh = Runnable {
            val bundled = JellyfinSubtitlesPlugin.bundledVersion(act)
            val have = JellyfinSubtitlesPlugin.installedVersion()
            remove.visibility = if (have == null) View.GONE else View.VISIBLE
            if (bundled == null) {
                show(I18n.tr("This build does not include the Jellyfin plugin."), AppTheme.danger())
                install.visibility = View.GONE
                restart.visibility = View.GONE
                return@Runnable
            }
            install.visibility = View.VISIBLE
            when {
                have == null -> {
                    show(I18n.tr("Not installed"), AppTheme.textSecondary())
                    install.text = buttonLabel("INSTALL")
                }
                JellyfinSubtitlesPlugin.compare(have, bundled) != 0 -> {
                    show(I18n.tr("Installed") + " " + have + " · " + I18n.tr("update available") + " " + bundled, AppTheme.textSecondary())
                    install.text = buttonLabel("UPDATE")
                }
                else -> {
                    show(I18n.tr("Installed") + " " + have, AppTheme.accent())
                    install.text = buttonLabel("REINSTALL")
                }
            }
            val pending = JellyfinSubtitlesPlugin.isRestartPending(act)
            restart.visibility = if (have != null && pending) View.VISIBLE else View.GONE
            if (have != null && pending) status.text = status.text.toString() + "\n" + I18n.tr("Restart Jellyfin to load it.")
            if (have != null && !pending) {
                // what Jellyfin itself says (off the UI thread)
                kit.runBg {
                    val st = JellyfinSubtitlesPlugin.loadedStatus(act) ?: return@runBg
                    kit.ui {
                        if (!kit.isUiAlive) return@ui
                        val head = I18n.tr("Installed") + " " + have + "\n"
                        when (st) {
                            "Active" -> show(head + I18n.tr("Active in Jellyfin."), AppTheme.success())
                            "NotLoaded" -> {
                                show(head + I18n.tr("Jellyfin has not loaded it. Restart Jellyfin."), AppTheme.danger())
                                restart.visibility = View.VISIBLE
                            }
                            else -> show(head + I18n.tr("Jellyfin reports:") + " " + st, AppTheme.danger())
                        }
                    }
                }
            }
        }

        install.setOnClickListener {
            val err = JellyfinSubtitlesPlugin.install(act)
            if (err != null) {
                kit.toast(I18n.tr(err))
            } else {
                JellyfinSubtitlesPlugin.setAutoInstall(act, true)
                kit.toast(I18n.tr("Installed. Restart Jellyfin to load it."))
            }
            pluginRefresh?.run()
        }
        remove.setOnClickListener {
            val err = JellyfinSubtitlesPlugin.remove(act)
            kit.toast(if (err != null) I18n.tr(err) else I18n.tr("Removed. Restart Jellyfin to finish."))
            pluginRefresh?.run()
        }
        restart.setOnClickListener {
            try {
                restartJellyfin.run()
                kit.toast(I18n.tr("Restarting Jellyfin..."), false)
            } catch (t: Throwable) {
                kit.toast(I18n.tr("Could not restart Jellyfin."), false)
            }
            card.postDelayed({ if (kit.isUiAlive) pluginRefresh?.run() }, 15000)
        }
        pluginRefresh?.run()
        // Look for a newer plugin in the addons repository when this card is shown (at most every 12 hours).
        AddonUpdater.checkInBackground(act, false) { kit.ui { if (kit.isUiAlive) pluginRefresh?.run() } }
        return card
    }
}

