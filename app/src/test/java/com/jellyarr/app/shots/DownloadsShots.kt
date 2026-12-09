package com.jellyarr.app.shots

import com.jellyarr.app.ui.downloads.DSort
import com.jellyarr.app.ui.downloads.DownloadItem
import com.jellyarr.app.ui.downloads.DownloadsScreen
import com.jellyarr.app.ui.downloads.DownloadsView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class DownloadsShots {

    private fun item(id: Int, name: String, status: Int, p: Double, size: Long, down: Long = 0) = DownloadItem(
        id, name, status, p, size, (size * (1 - p)).toLong(), down, 0, if (down > 0) 1200 else -1, false, "", p >= 1.0, id, id.toLong(), 0.0,
    )

    @Test
    fun downloads() {
        val act = Shots.activity()
        val items = listOf(
            item(1, "How.to.Rob.a.Bank.2026.1080p.WEBRip.AAC5.1.10bits.x265-Rapta.mkv", DownloadItem.ST_STOPPED, 0.43, 2_126_000_000),
            item(2, "Fjord (2026) [1080p] [WEBRip] [x265] [10bit] [YTS.GG - YTS.BZ]", DownloadItem.ST_DOWNLOADING, 0.24, 2_340_000_000, 3_400_000),
        )
        val noop = DownloadsView.Actions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { com.jellyarr.app.services.DownloadEngine.Limits() })
        Shots.compose(act, "downloads") { DownloadsScreen(DownloadsView.State(items, loaded = true), DSort.QUEUE, noop, 0) }
    }
}
