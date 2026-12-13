package com.medram.aurelserver.shots

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.ui.home.ConnectRow
import com.medram.aurelserver.ui.home.ServerControlsModel
import com.medram.aurelserver.ui.home.ServerStatus
import com.medram.aurelserver.ui.home.composeView
import com.medram.aurelserver.ui.home.ConnectView
import com.medram.aurelserver.ui.home.Dock
import com.medram.aurelserver.ui.home.ErrorCard
import com.medram.aurelserver.ui.home.Hero
import com.medram.aurelserver.ui.home.ResetCard
import com.medram.aurelserver.ui.home.StartupCard
import com.medram.aurelserver.ui.home.Dashboard
import com.medram.aurelserver.ui.home.HomeDashboard
import com.medram.aurelserver.ui.home.PerfSample
import com.termux.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class HomeShots {
    @Test fun dashboardArabic() = dashboard(true)

    @Test
    @Config(qualifiers = "en-ldltr-w320dp-h720dp-xhdpi", sdk = [34])
    fun dashboardCompact() = dashboard(false)

    private fun dashboard(arabic: Boolean) {
        val a = Shots.activity(arabic)
        val data = HomeDashboard.Snapshot(
            storageUsed = 81_000_000_000, storageTotal = 128_000_000_000,
            perf = PerfSample(28, 3_000_000_000, 8_000_000_000, 35f, 3_240_000, 850_000,
                listOf(5, 10, 12, 9, 8, 18, 27, 19, 25, 10, 11, 15, 19, 17, 25, 28)),
            services = listOf(
                HomeDashboard.Service("jellyfin", "Jellyfin", R.drawable.logo_jellyfin, 2, ""),
                HomeDashboard.Service("radarr", "Radarr", R.drawable.logo_radarr, 2, "1h"),
                HomeDashboard.Service("sonarr", "Sonarr", R.drawable.logo_sonarr, 4, ""),
                HomeDashboard.Service("prowlarr", "Prowlarr", R.drawable.logo_prowlarr, 3, ""),
                HomeDashboard.Service("transmission", "Transmission", R.drawable.logo_transmission, 1, ""),
                HomeDashboard.Service("stremio", "Stremio", R.drawable.logo_stremio_addon, 0, "", "Add"),
            ), loaded = true,
        )
        val host = object : HomeDashboard.Host {
            override fun jellyfinState() = 2
            override fun openService(id: String) {}
            override fun openDownloads() {}
            override fun openMedia() {}
            override fun openAddons() {}
            override fun serviceAction(id: String, action: String) {}
        }
        Shots.compose(a, if (arabic) "dashboard_ar" else "dashboard_compact") {
            Column(Modifier.padding(16.dp)) { Dashboard(data, host) }
        }
    }

    @Test fun cards() {
        val a = Shots.activity()
        val v = composeView(a) {
            Column(Modifier.padding(16.dp)) {
                Hero("SERVER RUNNING", AppTheme.success(), "2h 14m 5s")
                StartupCard("Starting companion services...", false, listOf(
                    ServerStatus.Step("1. Runtime environment ready", 2), ServerStatus.Step("2. Launching Aurel Server core server process", 1),
                    ServerStatus.Step("3. Waiting for server (binding port 8096)", 0)),
                    listOf(ServerStatus.Step("Sonarr", 1), ServerStatus.Step("Radarr", 0)))
                ErrorCard("PORT CONFLICT", "HTTP Port 8096 is already bound or in use.",
                    "Another instance of Jellyfin or another network server on your phone is occupying TCP port 8096.",
                    "1. Tap RESTART SERVER to terminate stale process sockets.", "State: FAILED\nError: bind failed", true, {}, {}, {}, {}, {})
                ResetCard("Password reset requested for user: admin", "4821", "Expires in 04:12", {}, {}, {})
                ConnectView(listOf(ConnectRow("DEFAULT", "192.0.0.2:8096", true, true) {}, ConnectRow("Wi-Fi", "192.168.1.20:8096", true, true) {},
                    ConnectRow("ACCOUNT", "admin (Admin)", true, false) {}))
                Dock("RESET CRASH LOOP", true, true, ServerControlsModel("Stop server", Color(AppTheme.danger()), Color.White, true, true), {}, {}, {}, {})
            }
        }
        Shots.view(a, "home_cards", v, 3000)
    }
}
