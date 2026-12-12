package com.medram.aurelserver.settings

import android.view.View
import android.widget.LinearLayout
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.TrackerList
import com.medram.aurelserver.settings.SettingsKit.Companion.buttonLabel

/** Settings > Trackers: the public tracker list added to every public torrent in Transmission. */
class TrackerSettings(private val kit: SettingsKit) {
    private val act = kit.act

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("TRACKERS"))
        val card = kit.sectionCard()
        val mgr = MediaServiceManager.getInstance(act)

        card.addView(kit.subtitle("Trackers"))
        val trackers = kit.caption("", 4, 6)
        card.addView(kit.caption(I18n.tr(
            "Many working public trackers are added to every public torrent (new and still downloading). The list is refreshed daily from an online list that only keeps trackers that answer.",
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
}
