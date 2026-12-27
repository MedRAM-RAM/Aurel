package com.medram.aurelserver.shots

import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.ui.home.FirstSteps
import com.medram.aurelserver.ui.setup.SetupChecks
import com.medram.aurelserver.ui.setup.SetupOverlay
import com.medram.aurelserver.ui.setup.SetupState
import com.medram.aurelserver.ui.setup.SetupStep
import com.medram.aurelserver.ui.setup.SetupTasks
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class SetupShots {

    private fun overlay(a: AppCompatActivity) = SetupOverlay(a, object : SetupOverlay.Host {
        override fun controller(): JellyfinController? = null
        override fun statusBarInsetTop() = 0
        override fun statusBarInsetBottom() = 0
        override fun setChromeForSetup(active: Boolean) {}
        override fun renderActiveTab() {}
        override fun triggerServerAction(action: String) {}
        override fun showReinstallConfirmation() {}
        override fun restoreBackup(file: File) {}
        override fun pickBackupFile() {}
        override fun onSetupFinished() {}
        override fun openFirstSteps() {}
    })

    private fun shot(name: String, step: SetupStep, arabic: Boolean = true, percent: Int = 0, message: String = "",
                     backups: List<File>? = null, height: Int = 1782, change: (SetupOverlay) -> Unit = {}) {
        val a = Shots.activity(arabic)
        val o = overlay(a)
        o.backups = backups
        o.staticSpinners = true
        o.cpuSupported = { true }
        o.freeBytes = { 64L shl 30 }
        o.online = { true }
        o.permissions = { AppPermissionManager.PermissionStatus(storageGranted = false, notificationGranted = true, batteryExempted = false, allEssentialGranted = false) }
        change(o)
        val v = o.build()
        o.preview(step, percent, message)
        Shots.view(a, name, v, height)
    }

    private fun failedStages() {
        SetupTasks.Stage.values().forEach { SetupTasks.stageState[it] = SetupTasks.StageState.WAITING }
        SetupTasks.stageState[SetupTasks.Stage.JELLYFIN] = SetupTasks.StageState.FAILED
        SetupTasks.stageNote[SetupTasks.Stage.JELLYFIN] = SetupChecks.explain("Unable to resolve host \"github.com\" (UnknownHostException)")
        SetupTasks.autoLog.add("✗ Jellyfin: Unable to resolve host (UnknownHostException)")
    }

    private fun steps(suffix: String, height: Int = 1782) {
        shot("setup_1$suffix", SetupStep.WELCOME, height = height)
        shot("setup_2$suffix", SetupStep.ACCOUNT, height = height)
        shot("setup_3$suffix", SetupStep.PERMISSIONS, height = height) { it.autostartNeeded = { true } }
    }

    private fun runningStages() {
        SetupTasks.stageNote.clear()
        SetupTasks.stageState[SetupTasks.Stage.JELLYFIN] = SetupTasks.StageState.DONE
        SetupTasks.stageState[SetupTasks.Stage.SERVICES] = SetupTasks.StageState.RUNNING
        SetupTasks.installCurrent = "radarr"
        SetupTasks.installPercent = 38
        SetupTasks.autoRunning = true
        SetupTasks.installResults["sonarr"] = SetupChecks.explain("HTTP 503")
    }

    /**
     * One test for every step: the screens read MediaServiceManager, a process-wide singleton that keeps the first
     * test's application and looper, so a second test in the same sandbox would wait on it forever.
     */
    @Test fun everyScreen() {
        steps("")
        shot("setup_1_en", SetupStep.WELCOME, arabic = false)
        shot("setup_2_en", SetupStep.ACCOUNT, arabic = false)
        shot("setup_3_en", SetupStep.PERMISSIONS, arabic = false) { it.autostartNeeded = { true } }
        shot("setup_1_problems", SetupStep.WELCOME) { it.freeBytes = { 700L shl 20 }; it.online = { false } }
        shot("setup_1_unsupported", SetupStep.WELCOME) { it.cpuSupported = { false } }
        shot("setup_backup", SetupStep.BACKUP, backups = sampleBackups())
        shot("setup_backup_none", SetupStep.BACKUP, backups = emptyList())
        shot("setup_repair", SetupStep.RUNTIME, percent = 52, message = "Unpacking the library…")
        shot("setup_2_keyboard", SetupStep.ACCOUNT, height = 1000)   // what is left above an open keyboard
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w320dp-h640dp-xhdpi")
        steps("_small", 1180)   // less the bars of the system
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w891dp-h411dp-land-xhdpi")
        steps("_land", 822)
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w411dp-h891dp-port-xhdpi")
        failedStages()
        shot("setup_failed", SetupStep.AUTO)
        runningStages()
        shot("setup_progress", SetupStep.AUTO)
        val a = Shots.activity(true)
        Shots.view(a, "setup_strip_stopped", overlay(a).also { it.staticSpinners = true }.buildStrip(), 300)
        SetupState.markDoneFile(a)
        FirstSteps.setWanted(a, true)
        Shots.view(a, "home_first_steps", FirstSteps(a, object : FirstSteps.Host {
            override fun openPlayerDownloads() {}
            override fun selectTab(tab: Int) {}
            override fun openImport() {}
        }).build(), 900)
    }

    private fun sampleBackups(): List<File> {
        val root = kotlin.io.path.createTempDirectory("setup_shots").toFile()
        fun zip(dir: String, name: String, size: Int, time: Long) = File(root, dir).let { d ->
            d.mkdirs()
            File(d, name).apply { writeBytes(ByteArray(size)); setLastModified(time) }
        }
        return listOf(
            zip("AurelServerMedia/Backups", "Aurel_Backup_Latest.zip", 2_400_000, 1_765_000_000_000),
            zip("JellyarrMedia/Backups", "Aurel_Backup_Latest.zip", 8_100_000, 1_760_000_000_000),
        )
    }
}
