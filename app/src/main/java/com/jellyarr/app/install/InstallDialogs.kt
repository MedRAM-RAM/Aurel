package com.jellyarr.app.install

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.StackPresetsView
import com.jellyarr.app.UiKit
import com.jellyarr.app.UiStyle
import com.jellyarr.app.model.ManagedService
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.services.StackPresets
import com.jellyarr.app.settings.SettingsKit
import com.jellyarr.app.ui.ServiceLooks
import com.jellyarr.app.ui.Widgets
import com.jellyarr.app.ui.services.ServiceDiagnostics
import java.io.File
import java.util.Locale

/**
 * Dialogs around the companion services: install one (with its compatibility check), uninstall one (keep or purge
 * data), install / uninstall several at once, the setup presets and the full sync. [onChanged] refreshes the Media
 * tab and the home badge after a service was added or removed.
 */
class InstallDialogs(private val act: Activity, private val onChanged: Runnable) {

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private fun alive() = !act.isFinishing && !act.isDestroyed
    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(act, I18n.tr(msg), if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    private fun mono(text: String, size: Float, color: Int) = TextView(act).apply {
        this.text = text
        textSize = size
        typeface = Typeface.MONOSPACE
        setTextColor(color)
    }

    // ---- one service ----

    fun showInstall(svc: ManagedService) {
        val rep = ServiceDiagnostics.checkCompatibility(act, svc)
        val m = svc.manifest
        val content = UiKit.column(act)
        val list = UiKit.column(act).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = Widgets.roundedBordered(act, AppTheme.card(), AppTheme.outline(), dp(1), dp(6))
        }
        for (item in rep.details) {
            val color = when {
                item.startsWith("[OK]") -> AppTheme.success()
                item.startsWith("[WARN]") -> AppTheme.warning()
                else -> AppTheme.danger()
            }
            list.addView(mono(item, 10f, color).apply { setPadding(0, dp(2), 0, dp(2)) })
        }
        content.addView(list)
        val note = if (rep.isCompatible) "Environment compatible. Estimated download: ~${m.storageRequiredMb} MB."
        else "Environment warning: ${rep.failureReason}"
        content.addView(mono(note, 10f, AppTheme.textSecondary()).apply { setPadding(0, dp(8), 0, 0) })

        Widgets.dialog(
            act,
            "INSTALL " + svc.displayName.uppercase(Locale.ROOT),
            "v${m.version} • ${m.category.uppercase(Locale.ROOT)} : ${m.defaultPort}",
            content,
            if (rep.isCompatible) "PROCEED & INSTALL" else null,
            AppTheme.accent(),
            { ServiceInstaller.installWithDialog(act, svc, onChanged) },
            if (rep.isCompatible) "CANCEL" else "CLOSE",
            null,
        )
    }

    fun confirmUninstall(svc: ManagedService) {
        if ("jellyfin".equals(svc.id, ignoreCase = true)) {
            toast("Jellyfin is the core media server and cannot be uninstalled.")
            return
        }
        val installDir = File(svc.manifest.installDir)
        val configDir = File(svc.manifest.configDir)
        // Walking the install tree (.NET runtimes: thousands of files) must not block the UI thread.
        Thread({
            val bin = Widgets.dirSize(installDir)
            val cfg = Widgets.dirSize(configDir)
            act.runOnUiThread { if (alive()) showUninstallOptions(svc, bin, cfg) }
        }, "uninstall-size").start()
    }

    private fun showUninstallOptions(svc: ManagedService, binBytes: Long, cfgBytes: Long) {
        val name = svc.displayName
        val d = androidx.activity.ComponentDialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = UiKit.column(act).apply {
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)
        }
        val head = UiKit.row(act)
        val headText = UiKit.column(act)
        headText.addView(UiKit.title(act, SettingsKit.buttonLabel("UNINSTALL") + " " + name))
        headText.addView(UiKit.caption(act, "Storage Reclaim & Data Retention Options").apply { setPadding(0, dp(2), 0, 0) })
        head.addView(headText, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(Widgets.closeButton(d))
        root.addView(head)

        val stats = UiKit.inset(act)
        stats.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        Widgets.kv(stats, I18n.tr("Binaries"), MediaStorageManager.formatBytes(binBytes), false)
        Widgets.kv(stats, I18n.tr("Database & Configs"), MediaStorageManager.formatBytes(cfgBytes), false)
        root.addView(stats)

        fun run(purge: Boolean, title: String, message: String, done: String) {
            d.dismiss()
            val progress = TaskProgressDialog.show(act, title + " " + name.uppercase(Locale.ROOT), message, true)
            MediaServiceManager.getInstance(act).uninstallService(svc.id, purge) {
                progress.dismiss()
                onChanged.run()
                toast(done, true)
            }
        }

        val keep = UiKit.outline(act, SettingsKit.buttonLabel("RECLAIM BINARIES ONLY (KEEP DATABASE)")) {
            run(false, "UNINSTALLING", "Stopping process and reclaiming binaries...",
                "$name binaries removed. Database & config preserved!")
        }
        root.addView(keep, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(16) })
        root.addView(UiKit.caption(act, "Reclaims ~" + MediaStorageManager.formatBytes(binBytes) +
            ". Settings, API keys, and library mappings remain saved. Reinstalling later restores your existing library instantly.")
            .apply { setPadding(dp(4), dp(6), dp(4), dp(4)) })

        val purge = UiKit.danger(act, SettingsKit.buttonLabel("PURGE EVERYTHING (CLEAN WIPE)")) {
            run(true, "PURGING", "Stopping process and removing all data...",
                "$name completely purged. " + MediaStorageManager.formatBytes(binBytes + cfgBytes) + " reclaimed!")
        }
        root.addView(purge, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(12) })
        root.addView(UiKit.caption(act, "Permanently deletes binaries, SQLite databases, and all configuration files. " +
            "Downloaded media files in JellyarrMedia are NEVER deleted.").apply { setPadding(dp(4), dp(6), dp(4), 0) })

        d.setContentView(I18n.attach(root))
        Widgets.applyDialogWindow(d, 0.92f)
        Widgets.safeShow(act, d)
    }

    // ---- several services ----

    /** firstRun: nothing is ticked, the title says they are optional and CANCEL reads LATER (they stay in Settings). */
    @JvmOverloads
    fun showSelectiveInstall(firstRun: Boolean = false) {
        val candidates = companions().filter { !it.isInstalled }
        if (candidates.isEmpty()) {
            toast("All companion services are already installed!")
            return
        }
        Picker(
            badge = "MEDIA STACK INSTALLER",
            badgeColor = AppTheme.accent(),
            title = if (firstRun) "Optional services" else "Select Services to Install",
            subtitle = if (firstRun)
                "Jellyfin is ready. These extra services are optional: pick any you want now, or install them later from Settings > Companion services."
            else "Choose companion engines to deploy to your media stack:",
            selectAllLabel = "Select All (${candidates.size} available)",
            candidates = candidates,
            preselect = !firstRun,
            listHeight = 220,
            action = "INSTALL",
            actionColor = AppTheme.accent(),
            cancel = if (firstRun) "LATER" else "CANCEL",
            describe = { s ->
                val port = s.manifest?.defaultPort ?: 0
                val mb = s.manifest?.storageRequiredMb ?: 0
                "Port $port • ~$mb MB" to AppTheme.textMuted()
            },
            purgeOption = false,
        ) { picked, _ -> ServiceInstaller.installAllWithDialog(act, picked, onChanged) }.show()
    }

    fun showSelectiveUninstall() {
        val candidates = companions().filter { it.isInstalled }
        if (candidates.isEmpty()) {
            toast("No companion services installed to uninstall.")
            return
        }
        Picker(
            badge = "STORAGE MANAGEMENT",
            badgeColor = AppTheme.danger(),
            title = "Select Services to Uninstall",
            subtitle = "Choose services to remove and reclaim storage:",
            selectAllLabel = "Select All (${candidates.size} installed)",
            candidates = candidates,
            preselect = true,
            listHeight = 180,
            action = "UNINSTALL",
            actionColor = AppTheme.danger(),
            cancel = "CANCEL",
            describe = { s ->
                if (s.isRunning) "Running • Port ${s.manifest.defaultPort}" to AppTheme.success()
                else "Stopped" to AppTheme.textMuted()
            },
            purgeOption = true,
        ) { picked, purge -> ServiceInstaller.uninstallAllWithDialog(act, picked, purge, onChanged) }.show()
    }

    private fun companions(): List<ManagedService> =
        MediaServiceManager.getInstance(act).allServices.filter { !"jellyfin".equals(it.id, ignoreCase = true) }

    /** A checklist of services with "select all", an optional purge box and an action button showing the count. */
    private inner class Picker(
        val badge: String, val badgeColor: Int, val title: String, val subtitle: String, val selectAllLabel: String,
        val candidates: List<ManagedService>, val preselect: Boolean, val listHeight: Int,
        val action: String, val actionColor: Int, val cancel: String,
        val describe: (ManagedService) -> Pair<String, Int>, val purgeOption: Boolean,
        val onPicked: (List<ManagedService>, Boolean) -> Unit,
    ) {
        private val selected = LinkedHashSet<String>()
        private val boxes = ArrayList<CheckBox>()
        private var syncing = false

        private fun pill(bg: Int, border: Int, radius: Int, vPad: Int) = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(vPad), dp(12), dp(vPad))
            background = Widgets.roundedBordered(act, bg, border, dp(1), dp(radius))
        }

        private fun toggleOnTap(card: View, cb: CheckBox) {
            card.isClickable = true
            card.setOnClickListener { cb.isChecked = !cb.isChecked }
        }

        fun show() {
            if (preselect) candidates.forEach { selected.add(it.id) }
            val d = androidx.activity.ComponentDialog(act)
            d.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val root = UiKit.column(act).apply {
                setPadding(dp(18), dp(18), dp(18), dp(18))
                background = Widgets.roundedBordered(act, AppTheme.card(), AppTheme.outline(), dp(1), dp(16))
            }
            root.addView(TextView(act).apply {
                text = badge
                textSize = 9f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(badgeColor)
                letterSpacing = 0.08f
            })
            root.addView(TextView(act).apply {
                text = title
                textSize = 15f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(AppTheme.text())
                setPadding(0, dp(2), 0, 0)
            })
            root.addView(TextView(act).apply {
                text = subtitle
                textSize = 11f
                setTextColor(AppTheme.textSecondary())
                setPadding(0, dp(2), 0, dp(12))
            })

            val actionBtn = Widgets.button(act, "", actionColor, Color.WHITE)
            val refreshAction = {
                actionBtn.text = "$action (${selected.size})"
                actionBtn.isEnabled = selected.isNotEmpty()
                actionBtn.alpha = if (selected.isEmpty()) 0.35f else 1f
            }

            val allCard = pill(AppTheme.inner(), AppTheme.outline(), 10, 8)
            allCard.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            val allCb = UiStyle.newCheckBox(act).apply { isChecked = preselect }
            allCard.addView(allCb)
            allCard.addView(TextView(act).apply {
                text = selectAllLabel
                textSize = 11.5f
                typeface = UiKit.BOLD
                setTextColor(AppTheme.text())
                setPaddingRelative(dp(8), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            toggleOnTap(allCard, allCb)
            root.addView(allCard)

            val list = UiKit.column(act)
            for (s in candidates) {
                val card = pill(AppTheme.inner(), AppTheme.outline(), 10, 10)
                card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                card.addView(ImageView(act).apply {
                    setImageResource(ServiceLooks.iconRes(s.id))
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.outlineStrong(), dp(1), dp(8))
                }, LinearLayout.LayoutParams(dp(32), dp(32)))
                val col = UiKit.column(act).apply { setPadding(dp(10), 0, dp(10), 0) }
                col.addView(TextView(act).apply {
                    text = s.displayName
                    textSize = 12f
                    typeface = UiKit.BOLD
                    setTextColor(AppTheme.text())
                })
                val (desc, descColor) = describe(s)
                col.addView(TextView(act).apply {
                    text = desc
                    textSize = 10f
                    setTextColor(descColor)
                })
                card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val cb = UiStyle.newCheckBox(act).apply { isChecked = selected.contains(s.id) }
                cb.setOnCheckedChangeListener { _, on ->
                    if (syncing) return@setOnCheckedChangeListener
                    if (on) selected.add(s.id) else selected.remove(s.id)
                    syncing = true
                    allCb.isChecked = selected.size == candidates.size
                    syncing = false
                    refreshAction()
                }
                boxes.add(cb)
                card.addView(cb)
                toggleOnTap(card, cb)
                list.addView(card)
            }
            allCb.setOnCheckedChangeListener { _, on ->
                if (syncing) return@setOnCheckedChangeListener
                syncing = true
                selected.clear()
                if (on) candidates.forEach { selected.add(it.id) }
                boxes.forEach { it.isChecked = on }
                syncing = false
                refreshAction()
            }
            val sv = ScrollView(act).apply { overScrollMode = View.OVER_SCROLL_NEVER }
            sv.addView(list, LinearLayout.LayoutParams(-1, -2))
            root.addView(sv, LinearLayout.LayoutParams(-1, dp(listHeight)))

            var purgeCb: CheckBox? = null
            if (purgeOption) {
                val purgeCard = pill(Widgets.withAlpha(AppTheme.danger(), 25), AppTheme.danger(), 8, 8)
                purgeCard.setPadding(dp(10), dp(8), dp(10), dp(8))
                purgeCard.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                val cb = UiStyle.newCheckBox(act)
                purgeCard.addView(cb)
                purgeCard.addView(TextView(act).apply {
                    text = "Purge databases, configs & library indices"
                    textSize = 10.5f
                    setTextColor(AppTheme.danger())
                    setPaddingRelative(dp(6), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                toggleOnTap(purgeCard, cb)
                root.addView(purgeCard)
                purgeCb = cb
            }

            val footer = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(if (purgeOption) 12 else 14), 0, 0)
            }
            val cancelBtn = Widgets.outlineButton(act, cancel, AppTheme.outlineStrong(), AppTheme.textSecondary())
            cancelBtn.textSize = 10f
            cancelBtn.setOnClickListener { d.dismiss() }
            footer.addView(cancelBtn, LinearLayout.LayoutParams(0, dp(38), 1f))
            footer.addView(View(act), LinearLayout.LayoutParams(dp(10), 1))
            actionBtn.textSize = 10f
            actionBtn.setOnClickListener {
                d.dismiss()
                val picked = candidates.filter { selected.contains(it.id) }
                if (picked.isNotEmpty()) onPicked(picked, purgeCb?.isChecked == true)
            }
            footer.addView(actionBtn, LinearLayout.LayoutParams(0, dp(38), 1.2f))
            root.addView(footer)
            refreshAction()

            d.setContentView(I18n.attach(root))
            Widgets.applyDialogWindow(d, 0.92f)
            Widgets.safeShow(act, d)
        }
    }

    // ---- presets and sync ----

    /** Ready-made Prowlarr indexers and Radarr/Sonarr quality profiles the user picks from. */
    fun showPresets() {
        val presets = try {
            StackPresets.load(act)
        } catch (t: Throwable) {
            Toast.makeText(act, I18n.tr("Could not load the presets: ") + t.message, Toast.LENGTH_LONG).show()
            return
        }
        val pv = StackPresetsView(act, presets)
        val sv = ScrollView(act).apply { overScrollMode = View.OVER_SCROLL_NEVER }
        sv.addView(pv.view())
        sv.layoutParams = LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.62f).toInt())
        Widgets.dialog(act, "Setup Presets", "Indexers, quality and size, ready to use", sv, "APPLY", 0, {
            val sel = pv.selection()
            if (sel.isEmpty) toast("Nothing selected.") else runPresets(presets, sel)
        }, "CANCEL", null)
    }

    /** A dialog with a monospace log the caller appends lines to. */
    private class LiveLog(val view: TextView) {
        val lines = StringBuilder()
        fun add(line: String) { lines.append(line).append('\n'); view.text = lines }
    }

    private fun runPresets(presets: StackPresets, sel: StackPresets.Selection) {
        val status = mono("Applying presets...", 12.5f, AppTheme.text())
        val sv = ScrollView(act)
        sv.addView(status)
        Widgets.dialog(act, "Setup Presets", "Live progress", sv, null, 0, null, "CLOSE", null)
        val log = LiveLog(status)
        Thread({
            // Indexers need Prowlarr and the quality profiles need Radarr or Sonarr, all running.
            val ok = try {
                presets.apply(act, sel) { line -> act.runOnUiThread { log.add(line) } }
            } catch (t: Throwable) {
                val m = t.message.toString()
                act.runOnUiThread { log.add("✖ $m") }
                false
            }
            act.runOnUiThread {
                log.lines.append('\n')
                log.add(if (ok) "✔ Done" else "Finished with some issues. Start the services that are not running and apply again.")
                onChanged.run()
            }
        }, "stack-presets").start()
    }

    fun syncAll() {
        val mgr = MediaServiceManager.getInstance(act)
        val content = UiKit.column(act).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        content.addView(TextView(act).apply {
            text = "What gets synchronized:\n" +
                "• Download folders and media library folders (Movies / Series)\n" +
                "• Transmission as the download client in Radarr and Sonarr\n" +
                "• Prowlarr indexers pushed to Radarr and Sonarr\n" +
                "• Existing media imported into Radarr / Sonarr\n" +
                "• API keys between the services\n\n" +
                "Only services that are installed AND running are synchronized."
            textSize = 12f
            setTextColor(AppTheme.textSecondary())
        })
        val status = mono("Starting synchronization...", 12.5f, AppTheme.text()).apply { setPadding(0, dp(12), 0, 0) }
        content.addView(status)
        val sv = ScrollView(act)
        sv.addView(content)
        Widgets.dialog(act, "Full Sync", "Live progress", sv, null, 0, null, "CLOSE", null)

        val log = LiveLog(status)
        for ((label, id) in listOf("Transmission" to "transmission", "Radarr" to "radarr", "Sonarr" to "sonarr", "Prowlarr" to "prowlarr")) {
            val svc = runCatching { mgr.getService(id) }.getOrNull() ?: continue
            if (!svc.isInstalled) continue
            log.lines.append(if (svc.isRunning) "● " else "○ ").append(label)
                .append(if (svc.isRunning) " running" else " not running (will be skipped)").append('\n')
        }
        if (log.lines.isEmpty()) log.lines.append("No companion services are installed.\n")
        log.lines.append('\n')
        status.text = log.lines.toString() + "… Working"

        mgr.autoWireStack({ success, message ->
            log.lines.append('\n').append(if (success) "✔ " else "✖ ").append(message)
            status.text = log.lines
            onChanged.run()
        }, { line -> log.add(line) })
    }
}
