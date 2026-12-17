package com.medram.aurelserver.ui.services

import android.app.Activity
import android.os.Build
import android.widget.Toast
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ThemeSwitch
import com.medram.aurelserver.services.DownloadSwitchGuard
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit

/**
 * Switches the download slot between Transmission and qBittorrent. On success the activity is rebuilt, so every
 * screen, tile, menu and widget shows the new client's name and logo.
 */
object DownloadClientSwitch {
    private fun toast(act: Activity, text: String) = Toast.makeText(act, text, Toast.LENGTH_LONG).show()

    fun switchTo(act: Activity, qbit: Boolean, done: (Boolean) -> Unit = {}) {
        if (qbit && Build.VERSION.SDK_INT < 26) {
            toast(act, I18n.tr("qBittorrent needs Android 8 or newer."))
            done(false)
            return
        }
        if (QBit.enabled(act) == qbit) {
            done(true)
            return
        }
        MediaServiceManager.getInstance(act).chooseDownloader(qbit) { result ->
            if (result == DownloadSwitchGuard.Result.READY) {
                val name = if (qbit) "qBittorrent" else "Transmission"
                val installed = if (qbit) QBit.installed() else QBit.transmissionInstalled()
                toast(act, I18n.tr(if (installed) "Downloads now use {0}." else "Downloads now use {0}. Install it in Companion services.")
                    .replace("{0}", name))
                com.medram.aurelserver.widget.AurelWidgetProvider.updateAllWidgets(act)
                done(true)
                if (!act.isFinishing) ThemeSwitch.restart(act)
            } else {
                toast(act, I18n.tr(if (result == DownloadSwitchGuard.Result.ACTIVE)
                    "Pause active and queued downloads before switching clients."
                else "Could not verify the download client. Try again when it is ready."))
                done(false)
            }
        }
    }
}
