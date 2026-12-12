package com.medram.aurelserver.shots

import com.medram.aurelserver.ui.logs.ConsoleTab
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ConsoleShots {
    @Test fun console() {
        val a = Shots.activity()
        val c = ConsoleTab(a)
        val v = c.build()
        c.preview(listOf("ALL", "JELLYFIN", "SONARR", "RADARR", "PROWLARR"), setOf("JELLYFIN", "SONARR"), listOf(
            ConsoleTab.Line("JELLYFIN", 0xFFAA5CC3.toInt(), "[INF] App: Application started. Press Ctrl+C to shut down.", 0xFFE6EAF2.toInt()),
            ConsoleTab.Line("SONARR", 0xFF35C5F4.toInt(), "[Info] RssSyncService: Starting RSS Sync", 0xFFE6EAF2.toInt()),
            ConsoleTab.Line("RADARR", 0xFFF5B845.toInt(), "[Warn] DownloadClient: Unable to connect to Transmission", 0xFFF5B845.toInt()),
            ConsoleTab.Line("PROWLARR", 0xFFE66100.toInt(), "[Error] Indexer failed: timeout after 100s", 0xFFFF5A5A.toInt()),
        ))
        Shots.view(a, "console", v)
    }
}
