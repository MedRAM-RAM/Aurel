package com.jellyarr.app.settings

import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.JellyarrQuickSettingsTileService
import com.jellyarr.app.UiKit
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.ui.Widgets

/** Settings > General & Startup: start on launch, companion auto-start, media stack, Quick Settings tile. */
class GeneralSettings(private val kit: SettingsKit, private val host: Host) {
    /** What the section needs from the activity. */
    interface Host {
        /** Starts the full server now if "start on app launch" is on. */
        fun autoStartIfEnabled()
        fun isMediaStackEnabled(): Boolean
        fun setMediaStackEnabled(enabled: Boolean)
    }

    private val act = kit.act

    fun build(): View {
        val section = UiKit.column(act)
        section.addView(kit.sectionHeader("GENERAL & STARTUP"))
        val card = kit.sectionCard()

        val prefs = act.getSharedPreferences("fishbowl", android.content.Context.MODE_PRIVATE)
        val onLaunch = prefs.getBoolean("auto_start_app", prefs.getBoolean("auto_start", false))
        card.addView(kit.switchRow("Start on App Launch",
            "Automatically start the full server (Jellyfin + Radarr, Sonarr, Prowlarr, Transmission and other installed services) when opening Jellyarr",
            onLaunch) { _, checked ->
            prefs.edit().putBoolean("auto_start_app", checked).putBoolean("auto_start", checked).apply()
            if (checked) host.autoStartIfEnabled()
        })
        card.addView(kit.divider())

        val mgr = MediaServiceManager.getInstance(act)
        card.addView(kit.switchRow("Auto-Start Companion Services",
            "Automatically launch companion services (Radarr, Sonarr, etc.) when Jellyarr starts. Disabled by default to prevent port conflicts.",
            mgr.isCompanionAutoStartEnabled) { _, checked ->
            mgr.isCompanionAutoStartEnabled = checked
            kit.toast(I18n.tr(if (checked) "Companion auto-start enabled." else "Companion auto-start disabled (on-demand only)."), false)
        })
        card.addView(kit.divider())

        card.addView(kit.switchRow("Media Stack Subsystem",
            "Enable Radarr, Sonarr, Prowlarr & companion services. Disable for Jellyfin-only mode to save storage.",
            host.isMediaStackEnabled()) { _, checked ->
            host.setMediaStackEnabled(checked)
            kit.toast(I18n.tr(if (checked) "Media Stack enabled." else "Media Stack disabled (Jellyfin-only mode)."), false)
        })
        card.addView(kit.divider())

        card.addView(tileRow())
        section.addView(card)
        return section
    }

    private fun tileRow(): View {
        val row = UiKit.row(act)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, kit.dp(2), 0, kit.dp(4))
        val text = UiKit.column(act)
        text.addView(UiKit.text(act, I18n.tr("Quick Settings Tile"), 13.5f, AppTheme.text(), UiKit.BOLD))
        text.addView(UiKit.caption(act, I18n.tr("Toggle Jellyfin server and check live status from notification shade"))
            .apply { setPaddingRelative(0, kit.dp(2), kit.dp(8), 0) })
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))

        val add = Widgets.button(act, "ADD TILE", AppTheme.withAlpha(AppTheme.accent(), 25), AppTheme.accent())
        add.textSize = 10f
        add.setPadding(kit.dp(10), 0, kit.dp(10), 0)
        add.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                JellyarrQuickSettingsTileService.requestAddTile(act,
                    { kit.toast(I18n.tr("Jellyarr Quick Settings tile added!"), false) },
                    { kit.toast(I18n.tr("Quick Settings tile request cancelled or already present."), false) })
            } else {
                kit.toast(I18n.tr("To add the Jellyarr tile: swipe down twice from the top of your screen, tap Edit (pencil icon), and drag the Jellyarr tile into active tiles."))
            }
        }
        row.addView(add, LinearLayout.LayoutParams(-2, kit.dp(32)))
        return row
    }
}
