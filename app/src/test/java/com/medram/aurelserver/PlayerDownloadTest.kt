package com.medram.aurelserver

import com.medram.aurelserver.install.PlayerDownload
import com.medram.aurelserver.settings.SettingsPages
import org.junit.Assert.*
import org.junit.Test

class PlayerDownloadTest {
    @Test fun aliasesLeaveVersionedFilesSelectable() {
        val base = "https://github.com/MedRAM-RAM/AurelPlayer/releases/latest/download/"
        assertEquals(base + "AurelPlayer-tv.apk", PlayerDownload.TV)
        assertEquals(base + "AurelPlayer-phone.apk", PlayerDownload.PHONE)
        val phone = "AurelPlayer-2.14.3-arm64-v8a.apk"
        val tv = "AurelPlayer-2.14.3-universal.apk"
        val names = listOf("AurelPlayer-tv.apk", "AurelPlayer-phone.apk", tv, phone).flatMap { listOf(it, "$it.sha256") }
        assertEquals(phone, ApkAssets.pick(names, listOf("arm64-v8a"))?.apk)
        assertEquals("$tv.sha256", ApkAssets.pick(names, listOf("armeabi-v7a"))?.sha256)
        assertEquals("2274676", PlayerDownload.DOWNLOADER_CODE_TV)
        assertTrue(PlayerDownload.DOWNLOADER_CODE_PHONE.isEmpty())
        assertTrue(PlayerDownload.DOWNLOADER_CODE_TV.all { it in '0'..'9' })
    }

    @Test fun pathsResolveLegacyNames() {
        assertEquals(listOf("Addons", SettingsPages.APPS, "Links"), SettingsPages.path("Addons", "Watch links", "Links"))
        assertEquals(listOf("System", "Updates"), SettingsPages.path("System", "Software Updates", null))
        assertEquals(listOf("Addons", SettingsPages.SUBTITLES), SettingsPages.path("Addons", "Addons & Subtitles", null))
    }
}
