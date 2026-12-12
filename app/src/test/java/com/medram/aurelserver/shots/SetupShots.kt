package com.medram.aurelserver.shots

import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.permissions.AppPermissionManager
import com.medram.aurelserver.ui.setup.SetupOverlay
import com.medram.aurelserver.ui.setup.SetupStep
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
        override fun openSettings(section: String) {}
        override fun onSetupFinished() {}
    })

    private fun shot(name: String, step: SetupStep, arabic: Boolean = true, percent: Int = 0, message: String = "",
                     backups: List<File>? = null) {
        val a = Shots.activity(arabic)
        val o = overlay(a)
        o.backups = backups
        o.staticSpinners = true
        o.permissions = { AppPermissionManager.PermissionStatus(storageGranted = false, notificationGranted = true, batteryExempted = false, allEssentialGranted = false) }
        val v = o.build()
        o.preview(step, percent, message)
        Shots.view(a, name, v, 1900)
    }

    /**
     * One test for every step: the screens read MediaServiceManager, a process-wide singleton that keeps the first
     * test's application and looper, so a second test in the same sandbox would wait on it forever.
     */
    @Test fun steps() {
        shot("setup_1_permissions", SetupStep.PERMISSIONS)
        shot("setup_2_runtime", SetupStep.RUNTIME, percent = 52, message = "Extracting Jellyfin runtime...")
        shot("setup_3_services", SetupStep.SERVICES)
        shot("setup_4_backup", SetupStep.BACKUP, backups = sampleBackups())
        shot("setup_4_backup_none", SetupStep.BACKUP, backups = emptyList())
        shot("setup_5_account", SetupStep.ACCOUNT)
        shot("setup_6_sync", SetupStep.SYNC)
        shot("setup_7_done", SetupStep.DONE)
        shot("setup_1_permissions_en", SetupStep.PERMISSIONS, arabic = false)
    }

    private fun sampleBackups(): List<File> {
        val root = kotlin.io.path.createTempDirectory("setup_shots").toFile()
        fun zip(dir: String, name: String, size: Int, time: Long) = File(root, dir).let { d ->
            d.mkdirs()
            File(d, name).apply { writeBytes(ByteArray(size)); setLastModified(time) }
        }
        return listOf(
            zip("AurelServerMedia/Backups", "Jellyarr_Backup_Latest.zip", 2_400_000, 1_765_000_000_000),
            zip("JellyarrMedia/Backups", "Jellyarr_Backup_Latest.zip", 8_100_000, 1_760_000_000_000),
        )
    }
}
