package com.medram.aurelserver.settings

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.gateway.AurelGateway
import com.medram.aurelserver.gateway.GatewayLinks

/**
 * Settings > Watch links: one personal link per Jellyfin user. Pasted into a Jellyfin app's server field, it opens
 * Aurel's own watch page (library, requests, downloads) signed in as that user.
 */
class WatchLinksSettings(private val kit: SettingsKit) {
    private val act = kit.act
    private fun dp(v: Int) = kit.dp(v)

    fun build(): View {
        val section = UiKit.column(act)

        section.addView(kit.sectionHeader("HOW WATCH LINKS WORK"))
        val about = kit.sectionCard()
        section.addView(about)
        about.addView(kit.caption(I18n.tr(
            "Watch your library in Aurel's own page instead of Jellyfin's:\n" +
                "1. Copy a user's link below.\n" +
                "2. In the Jellyfin app, choose Add server and paste the link as the server address (Host).\n" +
                "3. The app opens Aurel's page, already signed in as that user: library, requests and downloads.\n" +
                "A link signs in without a password, so give it only to that person. It works on your home network, and NEW LINK makes the old one stop working.",
        ), 0, 0))
        about.addView(kit.switchRow("Watch-link server", "Port ${AurelGateway.PORT}. Off: no link works.", GatewayLinks.enabled(act)) { _, on ->
            GatewayLinks.setEnabled(act, on)
            if (on) AurelGateway.start(act) else AurelGateway.stop()
        })

        section.addView(kit.sectionHeader("USERS"))
        val users = kit.sectionCard()
        section.addView(users)
        fun draw() {
            users.removeAllViews()
            users.addView(kit.caption(I18n.tr("Loading…")))
            kit.runBg {
                val list = try { JellyfinAccountManager.getRegisteredUsers(act) } catch (_: Throwable) { emptyList() }
                kit.ui {
                    users.removeAllViews()
                    if (list.isEmpty()) {
                        users.addView(kit.caption(I18n.tr("No Jellyfin users yet. Start Jellyfin and finish its setup first.")))
                        return@ui
                    }
                    list.filter { it.id.isNotEmpty() }.forEachIndexed { i, u ->
                        if (i > 0) users.addView(kit.divider())
                        userBlock(users, u.id, u.username) { draw() }
                    }
                }
            }
        }
        draw()
        return section
    }

    private fun userBlock(card: LinearLayout, userId: String, name: String, redraw: () -> Unit) {
        card.addView(kit.subtitle(name).apply { setPadding(0, dp(8), 0, dp(2)) })
        val link = GatewayLinks.forUser(act, userId)
        val buttons = UiKit.row(act)
        fun lp() = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
        if (link == null) {
            card.addView(kit.caption(I18n.tr("No link yet.")))
            buttons.addView(UiKit.tonal(act, SettingsKit.buttonLabel("CREATE LINK")) {
                GatewayLinks.ensure(act, userId, name)
                redraw()
            }, lp())
        } else {
            val url = GatewayLinks.url(link)
            if (url == null) card.addView(kit.caption(I18n.tr("Connect the phone to Wi-Fi to see the link.")))
            else card.addView(kit.copyRow(null, url, true, "Watch link", url))
            if (url != null) buttons.addView(UiKit.tonal(act, SettingsKit.buttonLabel("OPEN")) {
                try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Throwable) {
                    kit.toast(I18n.tr("Could not open the browser."))
                }
            }, lp())
            buttons.addView(UiKit.outline(act, SettingsKit.buttonLabel("NEW LINK")) {
                com.medram.aurelserver.ui.ThemedAlert(act)
                    .setMessage(I18n.tr("Make a new link for this user? The current link stops working at once."))
                    .setPositiveButton(SettingsKit.buttonLabel("NEW LINK")) { _, _ ->
                        kit.runBg {
                            GatewayLinks.ensure(act, userId, name, renew = true)
                            kit.ui { redraw() }
                        }
                    }
                    .setNegativeButton(I18n.tr("Cancel"), null).show()
            }, lp())
            buttons.addView(UiKit.danger(act, SettingsKit.buttonLabel("REMOVE")) {
                kit.runBg {
                    GatewayLinks.remove(act, userId)
                    kit.ui { redraw() }
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(8) })
    }
}
