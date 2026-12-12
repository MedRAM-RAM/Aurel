package com.medram.aurelserver.settings

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.RestartActivity
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.install.TaskProgressDialog
import com.medram.aurelserver.ui.Widgets
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings > Backup & Restore: export a zip of settings and service configs, restore one from the backup
 * folder or a picked file. After a restore the app restarts so no stale copy of the preferences survives.
 */
class BackupSettings(private val kit: SettingsKit, private val pickFile: Runnable) {
    private val act = kit.act
    private var status: TextView? = null

    private fun dp(v: Int) = kit.dp(v)
    private fun date(ms: Long) = SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.getDefault()).format(Date(ms))

    fun build(): View {
        val content = UiKit.column(act)
        content.addView(TextView(act).apply {
            text = "Create a portable compressed backup of your Aurel Server settings, credentials, and service configurations, or restore from an existing backup archive."
            textSize = 12f
            setTextColor(AppTheme.textSecondary())
            setLineSpacing(dp(3).toFloat(), 1.15f)
            setPadding(0, dp(2), 0, dp(10))
        })

        val snap = UiKit.column(act).apply {
            background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.outline(), dp(1), dp(8))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        snap.addView(UiKit.text(act, "BACKUP SNAPSHOT", 10.5f, AppTheme.textMuted(), UiKit.BOLD))
        status = UiKit.text(act, "", 12.5f, AppTheme.text(), null).apply { setPadding(0, dp(4), 0, dp(2)) }
            .also { snap.addView(it) }
        snap.addView(UiKit.text(act, "Directory: /Download/" + BackupRestoreManager.BACKUP_DIR_NAME, 11f, AppTheme.textSecondary(), null))
        content.addView(snap)
        refresh()

        val export = Widgets.button(act, "EXPORT BACKUP", TEAL, AppTheme.card()).apply { setOnClickListener { choosePartsThen("CREATE BACKUP", "Choose what goes into the backup. Unticked items are left out.", "BACK UP", null) { export(it) } } }
        val restore = Widgets.outlineButton(act, "RESTORE...", AppTheme.outlineStrong(), AppTheme.text()).apply {
            setOnClickListener { showRestoreOptions() }
        }
        content.addView(UiKit.buttonRow(act, export, restore).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        })
        return Widgets.card(act, content)
    }

    /** Shows when the last backup was made (or the newest one found). */
    fun refresh() {
        val tv = status ?: return
        val sp = act.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE)
        val last = sp.getLong(BackupRestoreManager.PREF_LAST_BACKUP_TIME, 0)
        val size = sp.getLong(BackupRestoreManager.PREF_LAST_BACKUP_SIZE, 0)
        tv.text = when {
            last > 0 -> "Last Exported: " + date(last) + if (size > 0) " (" + MediaStorageManager.formatBytes(size) + ")" else ""
            else -> BackupRestoreManager.listExistingBackups(act).firstOrNull()?.let {
                "Latest Found: " + date(it.lastModified()) + " (" + MediaStorageManager.formatBytes(it.length()) + ")"
            } ?: "No backups created yet"
        }
    }

    private fun progress(title: String, msg: String) =
        TaskProgressDialog.show(act, title, msg, false).apply { setIndeterminate(true) }

    /** Checkbox list of the backup parts. [available] limits it to what a backup file holds (counts of files). */
    private fun choosePartsThen(
        title: String, subtitle: String, okLabel: String, available: Map<com.medram.aurelserver.BackupPart, Int>?,
        onChosen: (Set<com.medram.aurelserver.BackupPart>) -> Unit,
    ) {
        val box = UiKit.column(act)
        val checks = LinkedHashMap<com.medram.aurelserver.BackupPart, android.widget.CheckBox>()
        for (part in com.medram.aurelserver.BackupPart.values()) {
            val has = available == null || (available[part] ?: 0) > 0
            val row = UiKit.column(act).apply { setPadding(0, dp(6), 0, dp(6)) }
            val cb = android.widget.CheckBox(act).apply {
                text = com.medram.aurelserver.I18n.tr(part.title) + if (available != null && has) "  (" + available[part] + ")" else ""
                textSize = 13.5f
                setTextColor(if (has) AppTheme.text() else AppTheme.textMuted())
                buttonTintList = android.content.res.ColorStateList.valueOf(AppTheme.accent())
                isChecked = has
                isEnabled = has
            }
            checks[part] = cb
            row.addView(cb)
            row.addView(UiKit.text(act, com.medram.aurelserver.I18n.tr(if (has) part.what else "Not in this backup"), 11f, AppTheme.textMuted(), null)
                .apply { setPadding(dp(32), 0, 0, 0) })
            box.addView(row)
        }
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(box) }
        Widgets.dialog(act, title, subtitle, scroll, okLabel, TEAL, {
            val chosen = checks.filter { it.value.isChecked && it.value.isEnabled }.keys
            if (chosen.isEmpty()) kit.toast("Nothing selected") else onChosen(chosen)
        }, "CANCEL", null)
    }

    private fun export(parts: Set<com.medram.aurelserver.BackupPart>) {
        val p = progress("EXPORTING BACKUP", "Staging preferences and service configs...")
        BackupRestoreManager.exportBackup(act, parts, object : BackupRestoreManager.BackupCallback {
            override fun onProgress(message: String) = p.setMessage(message)

            override fun onSuccess(backupFile: File, fileSizeBytes: Long, itemsCount: Int) {
                p.dismiss()
                refresh()
                showExported(backupFile, fileSizeBytes, itemsCount)
            }

            override fun onError(error: String) {
                p.dismiss()
                val tv = TextView(act).apply {
                    text = error
                    textSize = 11.5f
                    setTextColor(AppTheme.danger())
                    setTextIsSelectable(true)
                }
                Widgets.dialog(act, "BACKUP FAILED", "Details (select to copy)", tv, "OK", AppTheme.accent(), null, null, null)
            }
        })
    }

    private fun body(text: String) = TextView(act).apply {
        this.text = text
        textSize = 11.5f
        setTextColor(AppTheme.text())
        setLineSpacing(dp(2).toFloat(), 1.15f)
    }

    private fun showExported(file: File, size: Long, items: Int) {
        val info = body("Aurel Server configuration archive created successfully:\n\n" +
            "File: " + file.name + "\n" +
            "Size: " + MediaStorageManager.formatBytes(size) + "\n" +
            "Items: " + items + " files\n" +
            "Path: " + file.absolutePath)
        Widgets.dialog(act, "BACKUP EXPORTED", null, info, "SHARE / SEND", TEAL,
            { BackupRestoreManager.shareBackupFile(act, file) }, "DONE", null)
    }

    private fun showRestoreOptions() {
        val box = UiKit.column(act)
        val backups = BackupRestoreManager.listExistingBackups(act)
        lateinit var dialog: android.app.Dialog
        if (backups.isEmpty()) {
            box.addView(UiKit.text(act, "No backups found in /Download/" + BackupRestoreManager.BACKUP_DIR_NAME, 11f, AppTheme.textSecondary(), null)
                .apply { setPadding(0, dp(6), 0, dp(12)) })
        }
        for (f in backups) {
            val item = UiKit.column(act).apply {
                background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.outline(), dp(1), dp(8))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                isClickable = true
                setOnClickListener {
                    dialog.dismiss()
                    restoreFromFile(f)
                }
            }
            item.addView(UiKit.text(act, f.name, 12f, AppTheme.text(), UiKit.BOLD))
            item.addView(UiKit.text(act, date(f.lastModified()) + " • " + MediaStorageManager.formatBytes(f.length()), 10.5f, AppTheme.textMuted(), null)
                .apply { setPadding(0, dp(2), 0, 0) })
            box.addView(item)
        }
        val pick = Widgets.outlineButton(act, "CHOOSE FROM FILES... (SAF)", TEAL, TEAL).apply {
            setOnClickListener {
                dialog.dismiss()
                pickFile.run()
            }
        }
        box.addView(pick, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(4) })
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(box)
            layoutParams = LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.45).toInt())
        }
        if (backups.size < 4) scroll.layoutParams = LinearLayout.LayoutParams(-1, -2)
        dialog = Widgets.dialog(act, "RESTORE CONFIGURATION", "Select a backup to restore preferences and service configs:",
            scroll, null, 0, null, "CANCEL", null)
    }

    fun restoreFromFile(file: File) = inspectThen(file.name, { BackupRestoreManager.inspect(act, file) }) { parts, cb ->
        BackupRestoreManager.restoreBackup(act, file, parts, cb)
    }

    fun restoreFromUri(uri: Uri) = inspectThen("Selected File Archive", { BackupRestoreManager.inspect(act, uri) }) { parts, cb ->
        BackupRestoreManager.restoreBackup(act, uri, parts, cb)
    }

    /** Reads what the backup holds (off the main thread), lets the user tick what to restore, then restores it. */
    private fun inspectThen(
        source: String, read: () -> Map<com.medram.aurelserver.BackupPart, Int>,
        start: (Set<com.medram.aurelserver.BackupPart>, BackupRestoreManager.RestoreCallback) -> Unit,
    ) {
        val p = progress("READING BACKUP", "Checking what the backup holds...")
        Thread({
            val found = try { read() } catch (t: Throwable) { null }
            act.runOnUiThread {
                p.dismiss()
                if (found == null || found.isEmpty()) {
                    kit.toast("This file is not a readable Aurel Server backup")
                    return@runOnUiThread
                }
                choosePartsThen("RESTORE FROM " + source, "Tick what to restore. Unticked items keep their current state on this phone.", "NEXT", found) {
                    confirm(source, it) { cb -> start(it, cb) }
                }
            }
        }, "backup-inspect").start()
    }

    private fun confirm(source: String, parts: Set<com.medram.aurelserver.BackupPart>, start: (BackupRestoreManager.RestoreCallback) -> Unit) {
        val msg = body("Restoring from:\n" + source + "\n\n" +
            "Will be replaced with the backup's copy:\n" + parts.joinToString("\n") { "• " + com.medram.aurelserver.I18n.tr(it.title) } + "\n\n" +
            "Everything else on this phone is left as it is.\n\n" +
            "Are you sure you want to proceed?")
        Widgets.dialog(act, "CONFIRM RESTORE", null, msg, "RESTORE NOW", AppTheme.warning(), {
            val p = progress("RESTORING CONFIGURATION", "Extracting and applying configuration files...")
            start(object : BackupRestoreManager.RestoreCallback {
                override fun onProgress(message: String) = p.setMessage(message)

                override fun onSuccess(restoredPrefsCount: Int, restoredConfigsCount: Int) {
                    p.dismiss()
                    showRestored(restoredPrefsCount, restoredConfigsCount)
                }

                override fun onError(error: String) {
                    p.dismiss()
                    kit.toast(error)
                }
            })
        }, "CANCEL", null)
    }

    private fun showRestored(prefs: Int, configs: Int) {
        val info = body("Successfully restored configuration files:\n\n" +
            "• Preferences: " + prefs + " files\n" +
            "• Service Configs: " + configs + " files\n\n" +
            "Aurel Server restarts now so every service and screen uses the restored settings and accounts.")
        // The restored preferences must be read from disk: a restart is the only way to drop the copies
        // this process still holds (otherwise they are written back over the restored files).
        Widgets.dialog(act, "CONFIGURATION RESTORED", null, info, "RESTART AUREL SERVER", TEAL,
            { RestartActivity.restart(act) }, null, null).setCancelable(false)
    }

    private companion object {
        val TEAL = Color.parseColor("#55A9A0")
    }
}
