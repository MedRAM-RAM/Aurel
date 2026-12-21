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
        about.addView(kit.caption(I18n.tr("Scan the QR on your player to sign it in, or enter its code. Share a watch link only with the account owner."), 0, 0))
        about.addView(kit.switchRow("Watch-link server", "Port ${AurelGateway.PORT}. Off: no link works.", GatewayLinks.enabled(act)) { _, on ->
            GatewayLinks.setEnabled(act, on)
            if (on) AurelGateway.start(act) else AurelGateway.stop()
        })

        about.addView(UiKit.outline(act, I18n.tr("Paired players")) {
            kit.runBg {
                val devices = GatewayLinks.playerDevices(act)
                kit.ui {
                    when {
                        devices == null -> kit.toast(I18n.tr("Could not load devices."))
                        devices.isEmpty() -> kit.toast(I18n.tr("No paired players."))
                        else -> com.medram.aurelserver.ui.ThemedAlert(act).setTitle(I18n.tr("Paired players"))
                            .setItems(devices.map { it.label }.toTypedArray()) { _, index ->
                                val device = devices[index]
                                com.medram.aurelserver.ui.ThemedAlert(act).setTitle(device.label)
                                    .setMessage(I18n.tr("Sign out this device?"))
                                    .setPositiveButton(android.R.string.ok) { _, _ ->
                                        kit.runBg {
                                            val ok = GatewayLinks.removePlayer(act, device)
                                            kit.ui { kit.toast(I18n.tr(if (ok) "Device removed." else "Could not remove device.")) }
                                        }
                                    }.setNegativeButton(android.R.string.cancel, null).show()
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    }
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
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

    /** Opens Aurel Player, which signs itself in on this phone (the link is copied too); without it, its download page. */
    private fun openInPlayer(url: String) {
        kit.copyToClipboard("Watch link", url)
        val launch = act.packageManager.getLaunchIntentForPackage(PLAYER_PACKAGE)
        if (launch != null) {
            act.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            kit.toast(I18n.tr("Opening Aurel Player. It signs in by itself; the link is copied too."))
            return
        }
        kit.toast(I18n.tr("Link copied. Aurel Player is not installed: opening its download page."))
        try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PLAYER_DOWNLOAD))) } catch (_: Throwable) {
            kit.toast(I18n.tr("Could not open the browser."))
        }
    }

    private fun pair(userId: String, name: String, scan: Boolean) {
        act.startActivity(Intent(act, com.medram.aurelserver.gateway.ScanPlayerActivity::class.java)
            .putExtra("userId", userId).putExtra("name", name).putExtra("scan", scan))
    }

    private fun userBlock(card: LinearLayout, userId: String, name: String, redraw: () -> Unit) {
        card.addView(kit.subtitle(name).apply { setPadding(0, dp(8), 0, dp(2)) })
        card.addView(UiKit.primary(act, I18n.tr("Scan QR")) { pair(userId, name, true) },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        card.addView(UiKit.tonal(act, "Quick Connect  ·  " + I18n.tr("APPROVE")) { pair(userId, name, false) },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8); bottomMargin = dp(8) })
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
            val here = GatewayLinks.localUrl(link)
            card.addView(kit.copyRow(I18n.tr("On this phone"), here, true, "Watch link", here))
            if (url == null) card.addView(kit.caption(I18n.tr("Connect the phone to Wi-Fi to see the link for other devices.")))
            else card.addView(kit.copyRow("Wi-Fi", url, true, "Watch link", url))
            buttons.addView(UiKit.tonal(act, SettingsKit.buttonLabel("AUREL PLAYER")) { openInPlayer(url ?: here) }, lp())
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
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(4) })

    }

    companion object {
        const val PLAYER_PACKAGE = "com.medram.aurelplayer"
        const val PLAYER_DOWNLOAD = "https://github.com/MedRAM-RAM/AurelPlayer/releases/latest"
    }
}
