package com.medram.aurelserver.install

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.settings.CheckLine
import com.medram.aurelserver.settings.PickLine
import com.medram.aurelserver.settings.SpecLine
import com.medram.aurelserver.settings.SwitchLine
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.dot
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.setup.SetupChecks
import com.medram.aurelserver.ui.setup.SetupTasks
import java.io.File

/**
 * The questions around the services: install one, remove one (with or without its settings), install or remove several
 * at once. [onChanged] refreshes the screens after a service was added or removed.
 */
class InstallDialogs(private val act: Activity, private val onChanged: Runnable) {

    private fun alive() = !act.isFinishing && !act.isDestroyed
    private fun toast(msg: String) = Toast.makeText(act, F.tr(msg), Toast.LENGTH_LONG).show()

    private fun content(lines: @Composable ColumnScope.() -> Unit) = ComposeView(act).apply {
        setContent { JxTheme { Column(Modifier.fillMaxWidth(), content = lines) } }
    }

    private fun background(name: String, job: () -> Unit) = Thread(job, name).start()

    private fun ui(block: () -> Unit) = act.runOnUiThread { if (alive()) block() }

    // ---- one service

    fun showInstall(svc: ManagedService) {
        if (!SetupChecks.cpuSupported()) return refuse(svc, SetupChecks.CPU_ERROR)
        val need = (svc.manifest.storageRequiredMb + 50L) * 1024 * 1024
        background("install-check") {
            val free = SetupChecks.freeBytes(act)
            val taken = MediaServiceManager.getInstance(act).isPortOccupied(svc.manifest.defaultPort) && !svc.isRunning
            ui {
                if (free < need) refuse(svc, F.tf("It needs {0} of free space, and {1} are free. Delete something from the phone, then try again.", F.size(need), F.size(free)))
                else askInstall(svc, free, taken)
            }
        }
    }

    private fun refuse(svc: ManagedService, why: String) {
        Widgets.dialog(act, F.tf("{0} cannot be installed", ServiceLooks.fullName(svc.id)), null, content { Caption(tr(why), Jx.text2, size = 14.sp) },
            null, 0, null, "Close", null)
    }

    private fun askInstall(svc: ManagedService, free: Long, portTaken: Boolean) {
        var download by mutableStateOf(DownloadSizes.cached(svc.id))
        if (download == null) background("install-size") { DownloadSizes.fetch(svc.id)?.let { ui { download = it } } }
        Widgets.dialog(act, F.tf("Install {0}?", ServiceLooks.fullName(svc.id)), null, content {
            SpecLine("Download", download?.let { F.size(it) } ?: "…")
            SpecLine("On the phone", F.size(svc.manifest.storageRequiredMb * 1024L * 1024))
            SpecLine("Free now", F.size(free))
            if (portTaken) Caption(F.tf("Another app uses port {0}. If this one does not start, restart the phone.", svc.manifest.defaultPort),
                Jx.warn, modifier = Modifier.padding(top = 8.dp))
        }, "Install", AppTheme.accent(), { ServiceInstaller.installWithDialog(act, svc, onChanged) }, "Cancel", null)
    }

    fun confirmUninstall(svc: ManagedService) {
        if ("jellyfin".equals(svc.id, ignoreCase = true)) return toast("The library server cannot be removed: everything else works with it.")
        // Walking the install tree (.NET runtimes: thousands of files) must not block the UI thread.
        background("uninstall-size") {
            val program = Widgets.dirSize(File(svc.manifest.installDir))
            val settings = Widgets.dirSize(File(svc.manifest.configDir))
            ui { askRemove(svc, program, settings) }
        }
    }

    private fun askRemove(svc: ManagedService, program: Long, settings: Long) {
        var all by mutableStateOf(false)
        val name = ServiceLooks.fullName(svc.id)
        Widgets.dialog(act, F.tf("Remove {0}?", name), null, content {
            PickLine("Keep its settings", F.tf("Frees {0}. Installing it again brings everything back.", F.size(program)), !all) { all = false }
            PickLine("Delete its settings too", F.tf("Frees {0}. Its list of titles and its settings are gone for good.", F.size(program + settings)), all) { all = true }
            Caption(tr("Your movies and series files are never deleted."), modifier = Modifier.padding(top = 8.dp))
        }, "Remove", AppTheme.danger(), {
            val progress = TaskProgressDialog.show(act, F.tf("Removing {0}", name), F.tr("Stopping it and deleting its files…"), false)
            progress.setIndeterminate(true)
            MediaServiceManager.getInstance(act).uninstallService(svc.id, all) {
                progress.dismiss()
                onChanged.run()
                toast(F.tf("{0} was removed.", name))
            }
        }, "Cancel", null)
    }

    // ---- several services

    fun showSelectiveInstall() {
        val candidates = companions().filter { !it.isInstalled }
        if (candidates.isEmpty()) return toast("Everything is already installed.")
        var sizes by mutableStateOf(candidates.associate { it.id to DownloadSizes.cached(it.id) })
        background("install-sizes") {
            candidates.forEach { s -> DownloadSizes.fetch(s.id)?.let { n -> ui { sizes = sizes + (s.id to n) } } }
        }
        var chosen by mutableStateOf(candidates.map { it.id }.toSet())
        var note by mutableStateOf<String?>(null)
        val installed = companions().filter { it.isInstalled }.map { it.id }.toSet()
        Widgets.dialog(act, "Install services", null, content {
            candidates.forEach { s ->
                CheckLine(ServiceLooks.title(s.id), dot(ServiceLooks.program(s.id), sizes[s.id]?.let { F.size(it) }), s.id in chosen) { on ->
                    // Movies, Series and the search sites go together (same rule as the first setup).
                    val r = SetupTasks.pick(chosen, s.id, on, installed)
                    chosen = r.selected.filter { id -> candidates.any { it.id == id } }.toSet()
                    note = r.reason
                }
            }
            note?.let { Caption(tr(it), Jx.accent, modifier = Modifier.padding(top = 8.dp)) }
        }, "Install", AppTheme.accent(), {
            val picked = candidates.filter { it.id in chosen }
            if (picked.isEmpty()) toast("Choose at least one service.") else ServiceInstaller.installAllWithDialog(act, picked, onChanged)
        }, "Cancel", null)
    }

    fun showSelectiveUninstall() {
        val candidates = companions().filter { it.isInstalled }
        if (candidates.isEmpty()) return toast("There is nothing to remove.")
        var chosen by mutableStateOf(emptySet<String>())
        var all by mutableStateOf(false)
        Widgets.dialog(act, "Remove services", null, content {
            candidates.forEach { s ->
                CheckLine(ServiceLooks.title(s.id), ServiceLooks.program(s.id), s.id in chosen) { on -> chosen = if (on) chosen + s.id else chosen - s.id }
            }
            SwitchLine("Delete their settings too", "Their lists of titles and settings are gone for good. Your movies and series files are never deleted.", all) { all = it }
        }, "Remove", AppTheme.danger(), {
            val picked = candidates.filter { it.id in chosen }
            if (picked.isEmpty()) toast("Choose at least one service.") else ServiceInstaller.uninstallAllWithDialog(act, picked, all, onChanged)
        }, "Cancel", null)
    }

    private fun companions(): List<ManagedService> =
        MediaServiceManager.getInstance(act).allServices.filter { !"jellyfin".equals(it.id, ignoreCase = true) }
}
