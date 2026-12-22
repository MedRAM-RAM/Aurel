package com.medram.aurelserver.ui.services

import android.app.Activity
import android.os.Build
import android.widget.Toast
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ThemeSwitch
import com.medram.aurelserver.services.DownloadSwitchGuard
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.ThemedAlert

/**
 * Switches the download slot between Transmission and qBittorrent. On success the activity is rebuilt, so every
 * screen, tile, menu and widget shows the new client's name and logo. It refuses while the current client still
 * holds downloads (running, or finished and not imported by Radarr / Sonarr yet).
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
        MediaServiceManager.getInstance(act).chooseDownloader(qbit) { result, counts ->
            when (result) {
                DownloadSwitchGuard.Result.READY -> {
                    val name = if (qbit) "qBittorrent" else "Transmission"
                    val installed = if (qbit) QBit.installed() else QBit.transmissionInstalled()
                    toast(act, I18n.tr(if (installed) "Downloads now use {0}." else "Downloads now use {0}. Install it in Settings > Start & stop services.")
                        .replace("{0}", name))
                    com.medram.aurelserver.widget.AurelWidgetProvider.updateAllWidgets(act)
                    done(true)
                    if (!act.isFinishing) ThemeSwitch.restart(act)
                }
                DownloadSwitchGuard.Result.HAS_DOWNLOADS -> {
                    done(false)
                    if (!act.isFinishing) showBlocked(act, if (qbit) "Transmission" else "qBittorrent", counts)
                }
                DownloadSwitchGuard.Result.WIFI_ONLY -> {
                    toast(act, I18n.tr("Downloads are set to Wi-Fi only and the phone is on mobile data. Connect to Wi-Fi to switch, so the app can check the current client's downloads."))
                    done(false)
                }
                else -> {
                    toast(act, I18n.tr("Could not reach the current download client to check its downloads. Nothing was changed; try again when it is ready."))
                    done(false)
                }
            }
        }
    }

    /** The switch would drop running downloads and finished ones Radarr / Sonarr have not imported: say so, change nothing. */
    private fun showBlocked(act: Activity, from: String, counts: Pair<Int, Int>?) {
        val total = counts?.second ?: 0
        val unfinished = counts?.first ?: 0
        val msg = I18n.tr("{0} still has {1} downloads ({2} running or waiting, {3} finished but not imported yet). Switching now would lose these downloads and their tasks. Wait until they finish and Radarr / Sonarr have imported them, or remove them in Downloads, then switch again.")
            .replace("{0}", from).replace("{1}", total.toString()).replace("{2}", unfinished.toString())
            .replace("{3}", (total - unfinished).toString())
        ThemedAlert(act).setTitle(I18n.tr("Can't switch yet")).setMessage(msg)
            .setPositiveButton(I18n.tr("OK")) { _, _ -> }
            .show()
    }
}
