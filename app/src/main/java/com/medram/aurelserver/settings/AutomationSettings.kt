package com.medram.aurelserver.settings

import android.view.View
import android.widget.LinearLayout
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.AutomationPrefs
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.NetworkPolicyEnforcer

/** Settings > Automation: auto-recheck and Wi-Fi only per service (finished downloads are Radarr / Sonarr's job). */
class AutomationSettings(private val kit: SettingsKit) {
    private val act = kit.act

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("AUTOMATION"))
        val card = kit.sectionCard()

        card.addView(UiKit.overline(act, I18n.tr("Finished downloads")))
        card.addView(kit.caption(I18n.tr(
            "Radarr and Sonarr alone handle finished downloads: they rename each one, copy it into Movies / TV and then remove the torrent and its files from the download app. Aurel Server no longer moves or deletes anything itself.",
        ), 4, 6))
        card.addView(kit.divider())

        card.addView(kit.switchRow(
            "Auto-recheck on download error",
            "When a torrent reports any error, Aurel Server re-verifies its data and resumes it. Retries back off (5, 10, 20, 40, 80 min) and stop after 5 attempts until the error clears.",
            AutomationPrefs.isAutoRecheckEnabled(act),
        ) { _, on ->
            AutomationPrefs.setAutoRecheckEnabled(act, on)
            kit.toast(I18n.tr(if (on) "Auto-recheck enabled." else "Auto-recheck disabled."), false)
        })
        card.addView(kit.divider())

        addWifiOnly(card)
        section.addView(card)
        return section
    }

    private fun addWifiOnly(card: LinearLayout) {
        card.addView(UiKit.overline(act, I18n.tr("Wi-Fi only (per service)")))
        card.addView(kit.caption(I18n.tr(
            "A service switched on here is stopped while the phone uses mobile data and starts again automatically when Wi-Fi/Ethernet returns. Going offline does not stop it.",
        ), 4, 6))
        val msm = MediaServiceManager.getInstance()
        if (msm == null) {
            card.addView(UiKit.caption(act, I18n.tr("Service manager not ready yet - reopen this tab in a moment.")))
            return
        }
        var first = true
        for (svc in msm.allServices) {
            val isJellyfin = svc.id.equals("jellyfin", ignoreCase = true)
            if (!isJellyfin && !svc.isInstalled) continue
            if (!first) card.addView(UiKit.divider(act))
            first = false
            val state = if (svc.isRunning) "Running" else if (svc.isStarting) "Starting" else "Stopped"
            card.addView(kit.switchRow(
                // The download slot's rule covers both clients, so it says so instead of naming only the current one.
                when {
                    isJellyfin -> "Jellyfin"
                    svc.id == "transmission" -> "Downloads (qBittorrent and Transmission)"
                    else -> svc.manifest.displayName
                }, state, AutomationPrefs.isWifiOnly(act, svc.id),
            ) { _, on ->
                AutomationPrefs.setWifiOnly(act, svc.id, on)
                NetworkPolicyEnforcer.reevaluate()
            })
        }
    }
}
