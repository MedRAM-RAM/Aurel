package com.medram.aurelserver.settings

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
import com.medram.aurelserver.services.JellyfinSubtitlesPlugin.compare
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel
import com.medram.aurelserver.ui.F
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Settings > Watch in other apps > Stremio & Nuvio: the addon that opens the library and its subtitles in those apps.
 * It is a code addon: installed, updated and removed here, and its settings are drawn from what it describes
 * (`Addon.describe()`).
 */
class StremioSettings(private val kit: SettingsKit) {
    private val act = kit.act
    private var redraw: Runnable? = null

    /** Text of the addon's activity box while it is open (kept across refreshes). */
    private var activityText: String? = null

    private fun dp(v: Int) = kit.dp(v)
    private fun wide(top: Int = 8) = LinearLayout.LayoutParams(-1, dp(UiKit.CONTROL)).apply { topMargin = dp(top) }

    /** Redraws the page with fresh values (no-op until it is built). */
    fun refresh() {
        redraw?.run()
    }

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.caption(I18n.tr("Opens your library in Stremio and Nuvio, and adds subtitles to everything you watch there."), 4, 12))
        val card = kit.sectionCard()
        section.addView(card)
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
        val update = have != null && avail != null && compare(avail, have) > 0
        val addon = am.addon(id)

        card.addView(kit.subtitle("Stremio & Nuvio"))
        card.addView(kit.caption(
            if (have == null) I18n.tr("Not installed")
            else F.tf("Version {0}", have) + if (update) " · " + F.tf("Version {0} is ready", avail) else "",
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
                    problem(t.message)
                }
                kit.ui {
                    if (err != null) kit.toast(I18n.tr(err))
                    if (kit.isUiAlive) redraw?.run()
                }
            }
        }
        btns.addView(main, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f))
        if (have != null) {
            val remove = UiKit.outline(act, buttonLabel("REMOVE")) {
                am.remove(id)
                kit.toast(I18n.tr("Removed. Install it again from here any time."), false)
                redraw?.run()
            }
            btns.addView(remove, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginStart = dp(8) })
        }
        card.addView(btns)
        card.addView(kit.switchRow(
            "Update it by itself",
            "A new version is downloaded in the background and used the next time the app starts.",
            am.isAutoUpdate(id),
        ) { _, checked -> am.setAutoUpdate(id, checked) })

        if (have != null && addon == null) {
            val le = am.lastError(id)
            card.addView(kit.caption(
                I18n.tr(if (le != null) problem(le) else "The addon is not running yet."),
            ).apply { setTextColor(AppTheme.danger()) })
            return
        }
        if (addon == null) return

        try {
            drawDescription(card, addon, JSONObject(addon.describe()))
        } catch (t: Throwable) {
            card.addView(kit.caption(I18n.tr(problem(t.message))).apply { setTextColor(AppTheme.danger()) })
        }
    }

    /** Why the addon was not installed or does not start, in plain words. */
    private fun problem(error: String?): String =
        if ("newer" in error.orEmpty()) "The addon needs a newer Aurel Server. Update the app first."
        else "The addon could not be loaded. Check the internet, then try again."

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
            card.addView(b, wide())
        }

        val groups = d.optJSONArray("groups") ?: JSONArray()
        for (g in 0 until groups.length()) {
            val grp = groups.getJSONObject(g)
            card.addView(kit.divider())
            card.addView(kit.subtitle(grp.optString("title")))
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
            "How long each step took. If something is slow, this shows where.",
        ), 2, 6))
        val box = UiKit.mono(act, activityText ?: "").apply {
            textSize = 12f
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
        row.addView(show, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f).apply { marginEnd = dp(6) })
        row.addView(copy, LinearLayout.LayoutParams(0, dp(UiKit.CONTROL), 1f))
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
                card.addView(UiKit.text(act, I18n.tr(label), 15f, AppTheme.text(), UiKit.MEDIUM).apply { setPadding(0, dp(12), 0, dp(2)) })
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
                card.addView(cycle, wide(0))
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
}
