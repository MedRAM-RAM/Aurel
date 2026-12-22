package com.medram.aurelserver.settings

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.widget.CheckBox
import android.widget.ScrollView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupPart
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.I18n
import com.medram.aurelserver.RestartActivity
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.install.TaskProgressDialog
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import java.io.File

/**
 * Settings > Storage & backup > Backup: makes a zip of the settings, accounts and services, lists the ones on this
 * phone and restores one of them or a picked file. After a restore the app restarts so no stale copy of the
 * preferences survives.
 */
class BackupSettings(private val kit: SettingsKit, private val pickFile: Runnable) {
    private val act = kit.act
    private val page = LinesPage(act) { Page() }

    fun build(): View = page.build()

    fun refresh() = page.refresh()

    @Composable
    private fun Page() {
        val backups = BackupRestoreManager.listExistingBackups(act)
        val last = lastBackup(act)
        Group {
            Inside {
                Text(if (last > 0) F.tf("Last backup: {0}", F.dateTime(last)) else tr("There is no backup yet"),
                    color = Jx.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(tr("A backup keeps your settings, accounts, libraries and services. Movies and series are not in it."),
                    color = Jx.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                PillButton(tr("Make a backup"), { startExport() }, Modifier.fillMaxWidth().padding(top = 12.dp), style = PillStyle.PRIMARY,
                    icon = R.drawable.ic_backup)
            }
        }
        Group("Restore a backup", "What is on this phone now is replaced by what you choose from the backup.") {
            for (f in backups.take(MAX_LISTED)) {
                OpenLine(F.dateTime(f.lastModified()), F.joinDot(F.size(f.length()), f.name), R.drawable.ic_history) { open(f) }
            }
            OpenLine("Choose a file", "From Downloads, a drive or the cloud", R.drawable.ic_storage) { pickFile.run() }
        }
    }

    private fun open(f: File) {
        val d = ThemedAlert(act).setTitle(F.dateTime(f.lastModified()))
            .setItems(arrayOf(I18n.tr("Restore"), I18n.tr("Share"))) { _, i ->
                if (i == 0) restoreFromFile(f) else BackupRestoreManager.shareBackupFile(act, f)
            }
            .setNegativeButton(I18n.tr("Cancel"), null)
        kit.safeShow(d.create())
    }

    private fun progress(title: String) = TaskProgressDialog.show(act, I18n.tr(title), "", false).apply { setIndeterminate(true) }

    /** A list of the backup's parts to tick. [available]: how many files of each part the backup holds. */
    private fun choose(title: String, hint: String, ok: String, available: Map<BackupPart, Int>?, onChosen: (Set<BackupPart>) -> Unit) {
        val box = UiKit.column(act)
        val checks = LinkedHashMap<BackupPart, CheckBox>()
        for (part in BackupPart.values()) {
            val has = available == null || (available[part] ?: 0) > 0
            checks[part] = CheckBox(act).apply {
                text = I18n.tr(part.title)
                textSize = 15f
                minHeight = kit.dp(48)
                typeface = UiKit.MEDIUM
                setTextColor(if (has) AppTheme.text() else AppTheme.textMuted())
                buttonTintList = ColorStateList.valueOf(AppTheme.accent())
                isChecked = has
                isEnabled = has
            }.also { box.addView(it) }
            box.addView(UiKit.caption(act, I18n.tr(if (has) part.what else "Not in this backup")).apply {
                setPaddingRelative(kit.dp(32), 0, 0, kit.dp(8))
            })
        }
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(box) }
        Widgets.dialog(act, I18n.tr(title), I18n.tr(hint), scroll, I18n.tr(ok), 0, {
            val chosen = checks.filter { it.value.isChecked && it.value.isEnabled }.keys
            if (chosen.isEmpty()) kit.toast(I18n.tr("Nothing selected")) else onChosen(chosen)
        }, I18n.tr("Cancel"), null)
    }

    private fun startExport() = choose("Make a backup", "Leave out what you do not need.", "Make a backup", null) { parts ->
        val p = progress("Making the backup")
        BackupRestoreManager.exportBackup(act, parts, object : BackupRestoreManager.BackupCallback {
            override fun onProgress(message: String) = p.setMessage(message)

            override fun onSuccess(backupFile: File, fileSizeBytes: Long, itemsCount: Int) {
                p.dismiss()
                refresh()
                Widgets.dialog(act, I18n.tr("The backup is ready"), null, UiKit.body(act,
                    F.tf("It is {0} and lies in {1}. Keep a copy outside this phone too.", F.size(fileSizeBytes), backupFile.parent)),
                    I18n.tr("Share"), 0, { BackupRestoreManager.shareBackupFile(act, backupFile) }, I18n.tr("Done"), null)
            }

            override fun onError(error: String) {
                p.dismiss()
                Widgets.dialog(act, I18n.tr("The backup was not made"), null,
                    UiKit.body(act, I18n.tr(error)).apply { setTextIsSelectable(true) }, I18n.tr("OK"), 0, null, null, null)
            }
        })
    }

    fun restoreFromFile(file: File) = inspectThen(F.dateTime(file.lastModified()), { BackupRestoreManager.inspect(act, file) }) { parts, cb ->
        BackupRestoreManager.restoreBackup(act, file, parts, cb)
    }

    fun restoreFromUri(uri: Uri) = inspectThen(I18n.tr("The chosen file"), { BackupRestoreManager.inspect(act, uri) }) { parts, cb ->
        BackupRestoreManager.restoreBackup(act, uri, parts, cb)
    }

    /** Reads what the backup holds (off the main thread), lets the user tick what to restore, then restores it. */
    private fun inspectThen(
        source: String, read: () -> Map<BackupPart, Int>, start: (Set<BackupPart>, BackupRestoreManager.RestoreCallback) -> Unit,
    ) {
        val p = progress("Reading the backup")
        kit.runBg {
            val found = runCatching { read() }.getOrNull()
            kit.ui {
                p.dismiss()
                if (found.isNullOrEmpty()) {
                    kit.toast(I18n.tr("This file is not a readable Aurel Server backup"))
                    return@ui
                }
                choose("Restore a backup", "What you leave out stays as it is on this phone.", "Next", found) { parts ->
                    confirm(source, parts) { cb -> start(parts, cb) }
                }
            }
        }
    }

    private fun confirm(source: String, parts: Set<BackupPart>, start: (BackupRestoreManager.RestoreCallback) -> Unit) {
        val list = parts.joinToString("\n") { "• " + I18n.tr(it.title) }
        val text = I18n.tr("These are replaced by the backup's copy:") + "\n" + list + "\n\n" +
            I18n.tr("Everything else stays as it is. The app restarts at the end.")
        Widgets.dialog(act, I18n.tr("Restore now?"), source, UiKit.body(act, text), I18n.tr("Restore"), 0, {
            val p = progress("Restoring the backup")
            start(object : BackupRestoreManager.RestoreCallback {
                override fun onProgress(message: String) = p.setMessage(message)

                override fun onSuccess(restoredPrefsCount: Int, restoredConfigsCount: Int) {
                    p.dismiss()
                    // The restored preferences must be read from disk: a restart is the only way to drop the copies
                    // this process still holds (otherwise they are written back over the restored files).
                    Widgets.dialog(act, I18n.tr("The backup is restored"), null,
                        UiKit.body(act, I18n.tr("The app restarts now, so every service uses the restored settings and accounts.")),
                        I18n.tr("Restart the app"), 0, { RestartActivity.restart(act) }, null, null).setCancelable(false)
                }

                override fun onError(error: String) {
                    p.dismiss()
                    Widgets.dialog(act, I18n.tr("The backup was not restored"), null,
                        UiKit.body(act, I18n.tr(error)).apply { setTextIsSelectable(true) }, I18n.tr("OK"), 0, null, null, null)
                }
            })
        }, I18n.tr("Cancel"), null)
    }

    companion object {
        private const val MAX_LISTED = 5

        /** When the newest backup was made (exported here, or found on the phone); 0 without one. */
        private fun lastBackup(c: Context): Long =
            c.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE).getLong(BackupRestoreManager.PREF_LAST_BACKUP_TIME, 0)
                .takeIf { it > 0 } ?: BackupRestoreManager.listExistingBackups(c).firstOrNull()?.lastModified() ?: 0L

        fun summary(act: Activity): String = lastBackup(act).let {
            if (it > 0) F.tf("Last backup: {0}", F.relTime(it)) else F.tr("No backup yet")
        }
    }
}
