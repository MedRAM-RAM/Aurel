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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class HomeShots {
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
