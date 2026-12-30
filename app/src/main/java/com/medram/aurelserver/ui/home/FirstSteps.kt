package com.medram.aurelserver.ui.home

import android.app.Activity
import android.content.Context
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.NetworkUtils
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Glyph
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.RoundIconButton
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.ltr
import com.medram.aurelserver.ui.design.tr
import com.medram.aurelserver.ui.setup.SetupState
import com.medram.aurelserver.ui.setup.SetupTasks
import com.medram.aurelserver.ui.shell.ServicesMenu
import com.termux.R

/**
 * The Home card after a first setup: what to do with a server that has nothing in it yet. It stays until the user
 * closes it, and never shows on a phone that was set up before or restored from a backup.
 */
class FirstSteps(private val act: Activity, private val host: Host) {
    interface Host {
        fun selectTab(tab: Int)
        fun openImport()
        fun openPlayerDownloads()
    }

    fun build(): View = composeView(act) {
        if (isWanted(act) && (SetupTasks.autoFinished || SetupState.isDone(act))) Card()
    }

    @Composable
    private fun Card() {
        JxCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("First steps"), color = Jx.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                RoundIconButton(R.drawable.ic_close, tr("Close"), { setWanted(act, false) }, tint = Jx.muted)
            }
            Step(R.drawable.ic_discover, AppTheme.MOVIES, "Add a movie or a series",
                "Pick a title in Discover and tap Add. It is downloaded and put in your library by itself.") { host.selectTab(ServicesMenu.TAB_DISCOVER) }
            Step(R.drawable.ic_play, AppTheme.LIBRARY, "Watch on this phone", "The library shows what is ready to play.") { host.selectTab(LIBRARY) }
            val paired = androidx.compose.runtime.produceState(true) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.medram.aurelserver.gateway.GatewayLinks.hasLinkedPlayer(act.applicationContext)
                }
            }
            if (!paired.value) Step(R.drawable.ic_tv, AppTheme.SERIES, "Get Aurel Player", "TV and phone downloads") { host.openPlayerDownloads() }
            Step(R.drawable.ic_tv, AppTheme.SERIES, "Watch on a TV or another device",
                "With the Jellyfin app, on the same Wi-Fi. Tap for the address and the login.") { showOtherDevices() }
            Step(R.drawable.ic_folder_move, AppTheme.DOWNLOADS, "Add files you already have", "Choose their folder in Import: they go to the right place in your library.") { host.openImport() }
        }
    }

    @Composable
    private fun Step(icon: Int, section: Int, title: String, text: String, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(jxShape(12)).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, Jx.section(section), 26.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(tr(title), color = Jx.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(tr(text), color = Jx.muted, fontSize = 13.sp)
            }
        }
    }

    /** The address is read when asked for: the phone may have changed its network since the card was drawn. */
    private fun showOtherDevices() {
        Thread({
            val ip = try { NetworkUtils.getRawLanIp() } catch (_: Throwable) { null }
            act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) otherDevicesDialog(ip) }
        }, "first-steps-lan").start()
    }

    private fun otherDevicesDialog(ip: String?) {
        val address = if (ip.isNullOrEmpty()) null else "http://$ip:${com.medram.aurelserver.services.Ports.jellyfin}"
        val body = UiKit.body(act, otherDevicesSteps(address, UnifiedAccount.getUsername(act)))
        val title = I18n.tr("Watch on a TV or another device")
        if (address == null) Widgets.dialog(act, title, null, body, I18n.tr("Close"), AppTheme.accent(), null, null, null)
        else Widgets.dialog(act, title, null, body, I18n.tr("Copy the address"), AppTheme.accent(),
            { Widgets.copy(act, "LAN Endpoint", address) }, I18n.tr("Close"), null)
    }

    companion object {
        private const val KEY = "first_steps_card"
        private const val LIBRARY = 5
        /** Bumped by [setWanted] so the card and the setup strip redraw. */
        private var changes by mutableIntStateOf(0)

        private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fishbowl", Context.MODE_PRIVATE)

        fun isWanted(c: Context): Boolean {
            changes
            return prefs(c).getBoolean(KEY, false)
        }

        fun setWanted(c: Context, wanted: Boolean) {
            prefs(c).edit().putBoolean(KEY, wanted).apply()
            changes++
        }

        internal fun otherDevicesSteps(address: String?, user: String): String = listOf(
            I18n.tr("Connect the TV or the device to the same Wi-Fi as this phone."),
            I18n.tr("Install the Jellyfin app on it."),
            if (address == null) I18n.tr("Connect this phone to Wi-Fi first: then its address shows here.")
            else I18n.tr("Enter this server address:") + "\n" + ltr(address),
            I18n.tr("Sign in with the login you chose in the setup:") + " " + ltr(user),
        ).mapIndexed { i, step -> "${i + 1}. $step" }.joinToString("\n\n")
    }
}
