package com.medram.aurelserver.settings

import android.content.Intent
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinAccountManager
import com.medram.aurelserver.gateway.AurelGateway
import com.medram.aurelserver.gateway.GatewayLinks
import com.medram.aurelserver.gateway.GatewayPeople
import com.medram.aurelserver.gateway.PlayerLinkActivity
import com.medram.aurelserver.gateway.ScanPlayerActivity
import com.medram.aurelserver.gateway.askName
import com.medram.aurelserver.install.PlayerInstall
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ThemedAlert
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/**
 * Settings > Watch in other apps > Links: one personal link per person. Pasted into a Jellyfin app's server field, it
 * opens Aurel's own watch page (library, requests, downloads) signed in as that person.
 */
class WatchLinksSettings(private val kit: SettingsKit) {
    private val act = kit.act
    private val page = LinesPage(act) { Page() }
    private var people by mutableStateOf<List<Pair<String, String>>?>(null)

    fun build(): View {
        refresh()
        return page.build()
    }

    fun refresh() = kit.runBg {
        val list = runCatching { JellyfinAccountManager.getRegisteredUsers(act) }.getOrDefault(emptyList())
            .filter { it.id.isNotEmpty() }.map { it.id to it.username }
        kit.ui {
            people = list
            page.refresh()
        }
    }

    /** Screenshot tests: people without a running library. */
    internal fun preview(list: List<Pair<String, String>>) {
        people = list
    }

    @Composable
    private fun Page() {
        PlayerCard(kit)
        Group(note = "A link opens your library on another phone, on the TV or in a browser, already signed in. Give each person only their own link.") {
            var on by remember { mutableStateOf(GatewayLinks.enabled(act)) }
            SwitchLine("Links work", "Off: no link opens.", on) {
                on = it
                GatewayLinks.setEnabled(act, it)
                if (it) AurelGateway.start(act) else AurelGateway.stop()
            }
            var own by remember { mutableStateOf(GatewayPeople.open(act)) }
            SwitchLine("Guests keep a watch history of their own", "Aurel Player asks who is watching. A guest gets a separate profile, so nobody sees what the other one watched.", own) {
                own = it
                GatewayPeople.setOpen(act, it)
            }
            OpenLine("Add a person", "With a link and a watch history of their own", R.drawable.ic_add) { askName(act, ::add) }
            OpenLine("Players that are signed in", "See them and sign one out", R.drawable.ic_tv) { showPlayers() }
        }
        val list = people
        when {
            list == null -> Note("Loading…")
            list.isEmpty() -> Note("Nobody yet. Start the server and create the account first.")
            else -> for ((id, name) in list) Person(id, name)
        }
    }

    @Composable
    private fun Note(text: String) = Text(tr(text), color = Jx.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 20.dp))

    @Composable
    private fun Person(id: String, name: String) {
        val link = GatewayLinks.forUser(act, id)
        Group(name) {
            OpenLine("Sign in a player with its picture code", "Point this phone at the square code on the player.", R.drawable.ic_eye) { pair(id, name, true) }
            OpenLine("Sign in a player with its number", "Type the number the player shows.", R.drawable.ic_key) { pair(id, name, false) }
            var asks by remember(id) { mutableStateOf(GatewayLinks.mayAsk(act, id)) }
            SwitchLine("Can request movies and series", "On the watch page and in Aurel Player.", asks) {
                asks = it
                GatewayLinks.setMayAsk(act, id, it)
            }
            if (link == null) {
                Inside {
                    PillButton(tr("Make a link"), {
                        GatewayLinks.ensure(act, id, name)
                        page.refresh()
                    }, Modifier.fillMaxWidth())
                }
                return@Group
            }
            val url = GatewayLinks.url(link)
            val here = GatewayLinks.localUrl(link)
            CopyLine("Link on this phone", here) { kit.copyToClipboard("Watch link", here) }
            if (url != null) CopyLine("Link for the same Wi-Fi", url) { kit.copyToClipboard("Watch link", url) }
            else Inside { Text(tr("Connect the phone to Wi-Fi to see the link for other devices."), color = Jx.muted, fontSize = 13.sp) }
            Inside {
                PillButton(tr("Open in Aurel Player"), { openInPlayer(url ?: here) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_play)
                PillButton(tr("Change or remove the link"), { change(id, name) }, Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.OUTLINE)
                if (GatewayPeople.isMade(act, id)) PillButton(tr("Remove this person"), { askRemove(id, name) }, Modifier.fillMaxWidth().padding(top = 8.dp), style = PillStyle.OUTLINE)
            }
        }
    }

    private fun add(name: String) = kit.runBg {
        val admin = JellyfinAccountManager.getRegisteredUsers(act).let { all -> all.firstOrNull { it.isAdmin } ?: all.firstOrNull() }
        val made = admin != null && runCatching { GatewayPeople.add(act, name, admin.id) }.isSuccess
        kit.ui { kit.toast(I18n.tr(if (made) "Added. Send this person their own link." else "The person was not added. Start the server and try again.")) }
        refresh()
    }

    private fun askRemove(id: String, name: String) {
        kit.safeShow(ThemedAlert(act).setTitle(F.tf("Remove {0}?", name))
            .setMessage(I18n.tr("Their link stops working and their watch history is deleted. Films and series stay."))
            .setPositiveButton(I18n.tr("Remove")) { _, _ ->
                kit.runBg {
                    val ok = GatewayPeople.remove(act, id)
                    kit.ui { if (!ok) kit.toast(I18n.tr("The person was not removed. Start the server and try again.")) }
                    refresh()
                }
            }.setNegativeButton(I18n.tr("Cancel"), null).create())
    }

    private fun change(id: String, name: String) {
        val d = ThemedAlert(act).setTitle(F.tf("Link of {0}", name))
            .setMessage(I18n.tr("The link that is used now stops working at once."))
            .setPositiveButton(I18n.tr("New link")) { _, _ -> kit.runBg { GatewayLinks.ensure(act, id, name, renew = true); kit.ui { page.refresh() } } }
            .setNeutralButton(I18n.tr("Remove the link")) { _, _ -> kit.runBg { GatewayLinks.remove(act, id); kit.ui { page.refresh() } } }
            .setNegativeButton(I18n.tr("Cancel"), null)
        kit.safeShow(d.create())
    }

    private fun showPlayers() = kit.runBg {
        val devices = GatewayLinks.playerDevices(act)
        kit.ui {
            if (devices.isNullOrEmpty()) {
                kit.toast(I18n.tr(if (devices == null) "The library did not answer. Start the server and try again." else "No player is signed in."))
                return@ui
            }
            kit.safeShow(ThemedAlert(act).setTitle(I18n.tr("Players that are signed in"))
                .setItems(devices.map { it.label }.toTypedArray()) { _, i -> askSignOut(devices[i]) }
                .setNegativeButton(I18n.tr("Close"), null).create())
        }
    }

    private fun askSignOut(device: GatewayLinks.PlayerDevice) {
        kit.safeShow(ThemedAlert(act).setTitle(device.label)
            .setMessage(I18n.tr("Sign out this player?"))
            .setPositiveButton(I18n.tr("Sign out")) { _, _ ->
                kit.runBg {
                    val ok = GatewayLinks.removePlayer(act, device)
                    kit.ui { kit.toast(I18n.tr(if (ok) "The player is signed out." else "The player was not signed out. Try again.")) }
                }
            }.setNegativeButton(I18n.tr("Cancel"), null).create())
    }

    /** Opens Aurel Player, which signs itself in on this phone (the link is copied too); without it, the version for this device is downloaded. */
    private fun openInPlayer(url: String) {
        kit.copyToClipboard("Watch link", url)
        val launch = act.packageManager.getLaunchIntentForPackage(PlayerLinkActivity.PLAYER_PACKAGE)?.putExtra("link_here", true)
        if (launch != null) {
            act.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            kit.toast(I18n.tr("Opening Aurel Player. It signs in by itself; the link is copied too."))
            return
        }
        PlayerInstall.start(act)
    }

    private fun pair(userId: String, name: String, scan: Boolean) = act.startActivity(Intent(act, ScanPlayerActivity::class.java)
        .putExtra("userId", userId).putExtra("name", name).putExtra("scan", scan))
}
