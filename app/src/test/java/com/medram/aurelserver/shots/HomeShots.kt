package com.medram.aurelserver.shots

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.JellyfinController.StartupStage
import com.medram.aurelserver.JellyfinController.State
import com.medram.aurelserver.ui.home.ConnectRow
import com.medram.aurelserver.ui.home.ConnectView
import com.medram.aurelserver.ui.home.Dashboard
import com.medram.aurelserver.ui.home.ErrorCard
import com.medram.aurelserver.ui.home.ErrorDiagnosis
import com.medram.aurelserver.ui.home.HomeDashboard
import com.medram.aurelserver.ui.home.LitSign
import com.medram.aurelserver.ui.home.PerfSample
import com.medram.aurelserver.ui.home.ResetCard
import com.medram.aurelserver.ui.home.ServerStatus
import com.medram.aurelserver.ui.home.SignActions
import com.medram.aurelserver.ui.home.composeView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class HomeShots {
    @Test fun home() = home("home", 0, true)
    @Test fun homeInDaylight() = home("home_daylight", 1, true)
    @Test fun homeWithoutCards() = home("home_open", 3, true)
    @Test fun homeInBlack() = home("home_black", 4, true)
    @Test
    @Config(qualifiers = "en-ldltr-w411dp-h891dp-xhdpi", sdk = [34])
    fun homeInEnglish() = home("home_en", 2, false)

    @Test
    @Config(qualifiers = "en-ldltr-w320dp-h720dp-xhdpi", sdk = [34])
    fun homeOnASmallPhone() = home("home_small", 0, false, waiting = true)

    /** A finished file to place, and titles whose 1080p release is not out yet. */
    @Test fun homeWaiting() = home("home_waiting", 0, true, waiting = true)

    private fun home(name: String, look: Int, arabic: Boolean, waiting: Boolean = false) {
        val a = Shots.activity(arabic)
        AppTheme.setLook(a, look)
        val data = HomeDashboard.Snapshot(
            storageUsed = 81_000_000_000, storageTotal = 128_000_000_000,
            perf = PerfSample(28, 3_000_000_000, 8_000_000_000, 35f, 3_240_000, 850_000,
                listOf(5, 10, 12, 9, 8, 18, 27, 19, 25, 10, 11, 15, 19, 17, 25, 28)),
            services = listOf(
                HomeDashboard.Service("jellyfin", "Jellyfin", 2, ""),
                HomeDashboard.Service("radarr", "Radarr", 2, "1h"),
                HomeDashboard.Service("sonarr", "Sonarr", 4, ""),
                HomeDashboard.Service("prowlarr", "Prowlarr", 3, ""),
                HomeDashboard.Service("transmission", "Transmission", 1, ""),
                HomeDashboard.Service("stremio", "Stremio", 0, "", "Add"),
            ), loaded = true, pendingImports = if (waiting) 1 else 0, held = if (waiting) mapOf("radarr" to 2) else emptyMap(),
        )
        val host = object : HomeDashboard.Host {
            override fun jellyfinState() = 2
            override fun openService(id: String) {}
            override fun openDownloads() {}
            override fun openMedia() {}
            override fun openQueue(service: String) {}
            override fun openAddons() {}
            override fun serviceAction(id: String, action: String) {}
        }
        Shots.compose(a, name) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LitSign(ServerStatus.signFor(State.RUNNING, StartupStage.READY, null, 0, 8040), "192.168.1.20:8096", ACTIONS)
                Dashboard(data, host)
            }
        }
    }

    /** The sign in every state but "on". */
    @Test fun sign() {
        val a = Shots.activity()
        fun state(s: State, stage: StartupStage = StartupStage.NONE) = ServerStatus.signFor(s, stage, null, 0, 0)
        Shots.view(a, "home_sign", composeView(a) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LitSign(state(State.STOPPED), null, ACTIONS)
                LitSign(state(State.STARTING, StartupStage.WAITING_FOR_SERVER), null, ACTIONS)
                LitSign(state(State.STOPPING), null, ACTIONS)
                LitSign(state(State.FAILED), null, ACTIONS)
                LitSign(state(State.CRASH_LOOP), null, SignActions({}, {}, {}, {}, "Repair the library database and start", {}, true, {}))
                LitSign(ServerStatus.signFor(State.RUNNING, StartupStage.READY, null, 0, 8040), null, ACTIONS)
            }
        }, 3000)
    }

    @Test fun cards() {
        val a = Shots.activity()
        val port = ErrorDiagnosis.diagnose(State.FAILED, "bind failed: address already in use", 9000)
        val full = ErrorDiagnosis.diagnose(State.FAILED, "ENOSPC: no space left on device", 40)
        Shots.view(a, "home_cards", composeView(a) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ErrorCard(port, "bind failed: address already in use", {}, {}, {}, {}, {})
                ErrorCard(full, "ENOSPC: no space left on device", {}, {}, {}, {}, {})
                ResetCard("admin", "4821", "04:12", {}, {}, {})
                ConnectView(listOf(ConnectRow("For your other devices, on the same Wi-Fi", "192.168.1.20:8096", true, true) {},
                    ConnectRow("On this phone", "127.0.0.1:8096", true, true) {}))
            }
        }, 3000)
    }

    private companion object {
        val ACTIONS = SignActions({}, {}, {}, {})
    }
}
