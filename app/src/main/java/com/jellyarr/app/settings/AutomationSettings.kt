package com.jellyarr.app.settings

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.AutoImport
import com.jellyarr.app.services.AutomationPrefs
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.services.NetworkPolicyEnforcer
import com.jellyarr.app.services.TransmissionAutoCleanup
import com.jellyarr.app.settings.SettingsKit.Companion.buttonLabel
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Settings > Automation: cleanup after import, auto-recheck, moving finished downloads, Wi-Fi only per service. */
class AutomationSettings(private val kit: SettingsKit) {
    private val act = kit.act

    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("AUTOMATION"))
        val card = kit.sectionCard()

        // finished downloads: one choice for what happens after they are in the library
        card.addView(UiKit.overline(act, I18n.tr("Downloads cleanup")))
        card.addView(afterImportRow())

        val status = kit.caption(lastRunText(), 4, 6)
        card.addView(status)
        val btns = UiKit.row(act)
        val preview = UiKit.tonal(act, buttonLabel("PREVIEW")) { runCleanup(true, status) }
        val clean = UiKit.outline(act, buttonLabel("CLEAN NOW")) { runCleanup(false, status) }
        clean.setTextColor(AppTheme.danger())
        btns.addView(preview, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
        btns.addView(clean, LinearLayout.LayoutParams(0, dp(40), 1f))
        card.addView(btns)
        card.addView(kit.divider())

        card.addView(kit.switchRow(
            "Auto-recheck on download error",
            "When a torrent reports any error, Jellyarr re-verifies its data and resumes it. Retries back off (5, 10, 20, 40, 80 min) and stop after 5 attempts until the error clears.",
            AutomationPrefs.isAutoRecheckEnabled(act),
        ) { _, on ->
            AutomationPrefs.setAutoRecheckEnabled(act, on)
            kit.toast(I18n.tr(if (on) "Auto-recheck enabled." else "Auto-recheck disabled."), false)
        })
        card.addView(kit.divider())

        card.addView(kit.switchRow(
            "Move finished downloads to the library",
            "Every 10 minutes (and with CHECK in the Media tab): finished downloads that are not in the library yet are copied there by Radarr / Sonarr, or by the app when they fail. A file they do not recognize is identified from its name and the movie or series is added; when it is already in the library, or cannot be identified, it waits in the Media tab for you to confirm.",
            AutoImport.isEnabled(act),
        ) { _, on -> AutoImport.setEnabled(act, on) })
        card.addView(kit.divider())

        addWifiOnly(card)
        section.addView(card)
        return section
    }

    private fun afterImportRow(): View {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(8), 0, dp(4))
        val text = UiKit.column(act)
        text.addView(kit.subtitle("After a download is in the library"))
        text.addView(UiKit.caption(act, I18n.tr(
            "Radarr / Sonarr copy each finished download into the library and the download keeps seeding. It is deleted (torrent and files) after the time chosen here. Only downloads that are in the library are deleted.",
        )))
        val value = UiKit.caption(act, "")
        value.setTextColor(AppTheme.accent())
        text.addView(value)
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val show = { value.text = I18n.tr(AutomationPrefs.afterImportLabel(AutomationPrefs.getAfterImport(act))) }
        show()
        val change = UiKit.outline(act, I18n.tr("Change")) {
            val keys = arrayOf(
                AutomationPrefs.AFTER_IMPORT_NOW, AutomationPrefs.AFTER_IMPORT_24H, AutomationPrefs.AFTER_IMPORT_3D,
                AutomationPrefs.AFTER_IMPORT_7D, AutomationPrefs.AFTER_IMPORT_KEEP,
            )
            val labels = keys.map { I18n.tr(AutomationPrefs.afterImportLabel(it)) }.toTypedArray()
            AlertDialog.Builder(act)
                .setTitle(I18n.tr("After a download is in the library"))
                .setSingleChoiceItems(labels, keys.indexOf(AutomationPrefs.getAfterImport(act)).coerceAtLeast(0)) { d, which ->
                    AutomationPrefs.setAfterImport(act, keys[which])
                    show()
                    d.dismiss()
                }
                .setNegativeButton(I18n.tr("Cancel"), null)
                .show()
        }
        change.textSize = 12f
        row.addView(change, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(8) })
        return row
    }

    private fun lastRunText(): String {
        val last = AutomationPrefs.getCleanupLastRun(act)
        if (last <= 0) return I18n.tr("Checks every 10 minutes. Not run yet.")
        val locale = if (I18n.isArabic()) Locale("ar") else Locale.getDefault()
        return I18n.tr("Last run") + ": " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(last)) +
            "\n" + AutomationPrefs.getCleanupLastSummary(act)
    }

    private fun runCleanup(dryRun: Boolean, status: TextView) {
        status.text = I18n.tr(if (dryRun) "Checking..." else "Cleaning...")
        kit.runBg {
            val msg = try {
                TransmissionAutoCleanup.run(act, dryRun).describe()
            } catch (t: Throwable) {
                "Failed: " + t.message
            }
            kit.ui { status.text = I18n.tr(msg) }
        }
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
                if (isJellyfin) "Jellyfin" else svc.manifest.displayName, state, AutomationPrefs.isWifiOnly(act, svc.id),
            ) { _, on ->
                AutomationPrefs.setWifiOnly(act, svc.id, on)
                NetworkPolicyEnforcer.reevaluate()
            })
        }
    }
}
