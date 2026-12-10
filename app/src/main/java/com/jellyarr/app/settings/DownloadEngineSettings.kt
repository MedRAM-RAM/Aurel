package com.jellyarr.app.settings

import android.view.View
import android.widget.LinearLayout
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.DownloadEngine
import com.jellyarr.app.services.EngineSwitcher
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.services.TrackerList
import com.jellyarr.app.settings.SettingsKit.Companion.buttonLabel

/** Settings > Download engine: Transmission or aria2 (experimental) for Radarr / Sonarr, and the public tracker list. */
class DownloadEngineSettings(private val kit: SettingsKit) {
    private val act = kit.act

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("DOWNLOAD ENGINE"))
        val card = kit.sectionCard()
        val mgr = MediaServiceManager.getInstance(act)

        card.addView(kit.subtitle("Torrent engine"))
        val status = kit.caption("", 4, 6)
        card.addView(kit.caption(I18n.tr(
            "Only one engine runs at a time. Switching moves every download with its files, the speed limits and the Radarr / Sonarr link to the new engine, then stops the other one. You can also switch from the top of the Downloads tab. aria2 is experimental: install it first from Companion services.",
        ), 2, 4))
        card.addView(status)
        val row = UiKit.row(act)
        val tr = UiKit.tonal(act, "Transmission") { switchTo(DownloadEngine.TRANSMISSION, status) }
        val ar = UiKit.tonal(act, "aria2") { switchTo(DownloadEngine.ARIA2, status) }
        row.addView(tr, LinearLayout.LayoutParams(0, kit.dp(44), 1f).apply { marginEnd = kit.dp(6) })
        row.addView(ar, LinearLayout.LayoutParams(0, kit.dp(44), 1f))
        card.addView(row)
        refreshStatus(status, mgr)
        card.addView(kit.divider())

        card.addView(kit.subtitle("Trackers"))
        val trackers = kit.caption("", 4, 6)
        card.addView(kit.caption(I18n.tr(
            "Many working public trackers are added to every public torrent (new and still downloading), in Transmission and aria2. The list is refreshed daily from an online list that only keeps trackers that answer.",
        ), 2, 4))
        card.addView(trackers)
        trackers.text = countText()
        card.addView(UiKit.outline(act, buttonLabel("UPDATE TRACKERS NOW")) {
            trackers.text = I18n.tr("Updating…")
            kit.runBg {
                val ok = TrackerList.refresh(act, true)
                var n = 0
                runCatching { if (mgr.isServiceRunning("transmission")) n = TrackerList.applyToTransmission(act) }
                kit.ui {
                    trackers.text = countText() + (if (ok) "" else " · " + I18n.tr("offline, built-in list used")) +
                        (if (n > 0) " · " + I18n.tr("added to") + " $n" else "")
                }
            }
        }, LinearLayout.LayoutParams(-1, kit.dp(42)))

        section.addView(card)
        return section
    }

    private fun countText() = I18n.tr("Trackers in the list") + ": " + TrackerList.current(act).size

    private fun refreshStatus(status: android.widget.TextView, mgr: MediaServiceManager) {
        val e = DownloadEngine.get(act)
        status.text = I18n.tr("Active engine") + ": " + (if (e == DownloadEngine.ARIA2) "aria2" else "Transmission") +
            " · " + I18n.tr(if (mgr.isServiceRunning(e)) "running" else "not running")
    }

    private fun switchTo(engine: String, status: android.widget.TextView) {
        val mgr = MediaServiceManager.getInstance(act)
        if (engine == DownloadEngine.get(act) && mgr.isServiceRunning(engine)) return
        status.text = I18n.tr("Switching…")
        kit.runBg {
            val r = EngineSwitcher.switchTo(act, engine) { msg -> kit.ui { status.text = I18n.tr(msg) } }
            kit.ui {
                refreshStatus(status, mgr)
                kit.toast(I18n.tr(r.message), true)
            }
        }
    }

}
