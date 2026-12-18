package com.medram.aurelserver.ui.services

import android.app.Activity
import android.os.Build
import android.widget.Toast
import com.medram.aurelserver.I18n
import com.medram.aurelserver.ThemeSwitch
import com.medram.aurelserver.services.DownloadMigration
import com.medram.aurelserver.services.DownloadSwitchGuard
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.ThemedAlert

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
        val from = if (qbit) "Transmission" else "qBittorrent"
        val to = if (qbit) "qBittorrent" else "Transmission"
        val oldInstalled = if (qbit) QBit.transmissionInstalled() else QBit.installed()
        if (!oldInstalled) return commit(act, qbit, done)
        // Count the old client's torrents off the main thread, then say what moves before switching.
        Thread {
            val count = DownloadMigration.count(act)
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                val msg = when {
                    count == null -> I18n.tr("Your downloads in {0} move to {1}. Their files stay where they are; {1} checks them and continues.")
                    count.second == 0 -> null
                    else -> I18n.tr("{2} downloads ({3} unfinished) move from {0} to {1}. Nothing is deleted: the files stay where they are, {1} checks them and continues.")
                        .replace("{2}", count.second.toString()).replace("{3}", count.first.toString())
                }?.replace("{0}", from)?.replace("{1}", to)
                if (msg == null) return@runOnUiThread commit(act, qbit, done)
                ThemedAlert(act).setTitle(I18n.tr("Switch to {0}?").replace("{0}", to)).setMessage(msg)
                    .setPositiveButton(I18n.tr("Move and switch")) { _, _ -> commit(act, qbit, done) }
                    .setNegativeButton(I18n.tr("Cancel")) { _, _ -> done(false) }
                    .setOnCancelListener { done(false) }
                    .show()
            }
        }.start()
    }

    private fun commit(act: Activity, qbit: Boolean, done: (Boolean) -> Unit) {
        MediaServiceManager.getInstance(act).chooseDownloader(qbit) { result ->
            if (result == DownloadSwitchGuard.Result.READY) {
                val name = if (qbit) "qBittorrent" else "Transmission"
                val installed = if (qbit) QBit.installed() else QBit.transmissionInstalled()
                toast(act, I18n.tr(if (installed) "Downloads now use {0}." else "Downloads now use {0}. Install it in Companion services.")
                    .replace("{0}", name))
                com.medram.aurelserver.widget.AurelWidgetProvider.updateAllWidgets(act)
                done(true)
                if (!act.isFinishing) ThemeSwitch.restart(act)
            } else if (result == DownloadSwitchGuard.Result.WIFI_ONLY) {
                toast(act, I18n.tr("Downloads are set to Wi-Fi only and the phone is on mobile data. Connect to Wi-Fi to switch, so the downloads can move."))
                done(false)
            } else {
                toast(act, I18n.tr("Could not reach the download client to move its downloads. Nothing was changed; try again when it is ready."))
                done(false)
            }
        }
    }
}
