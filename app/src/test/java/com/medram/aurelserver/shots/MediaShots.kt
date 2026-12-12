package com.medram.aurelserver.shots

import android.view.View
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.services.ServicesTab
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class MediaShots {
    private fun host(a: android.app.Activity) = object : ServicesTab.Host {
        override fun controller(): JellyfinController? = null
        override fun isShown() = true
        override fun isMediaStackEnabled() = true
        override fun setMediaStackEnabled(enabled: Boolean) {}
        override fun showInstallServices() {}
        override fun showUninstallServices() {}
        override fun refreshHomeServicesBadge() {}
        override fun triggerServerAction(action: String) {}
        override fun showInstall(svc: ManagedService) {}
        override fun confirmUninstall(svc: ManagedService) {}
        override fun lanIp(): String? = "192.168.1.20"
    }

    @Test fun services() {
        val a = Shots.activity()
        val t = ServicesTab(a, host(a))
        Shots.view(a, "media", t.build())
    }

    private fun importTab(a: android.app.Activity): com.medram.aurelserver.ui.media.MediaTab {
        val t = com.medram.aurelserver.ui.media.MediaTab(a, object : com.medram.aurelserver.ui.media.MediaTab.Host {
            override fun isShown() = true
            override fun openCompanionServices() {}
        })
        t.build()
        val q = org.json.JSONObject().put("quality", org.json.JSONObject().put("name", "WEBRip-1080p"))
        val arr = org.json.JSONArray()
            .put(org.json.JSONObject().put("path", "/storage/emulated/0/AurelServerMedia/Downloads/radarr/How.to.Rob.a.Bank.2026.1080p.WEBRip.AAC5.1.10bits.x265-Rapta.mkv")
                .put("relativePath", "How.to.Rob.a.Bank.2026.1080p.WEBRip.AAC5.1.10bits.x265-Rapta.mkv").put("size", 2_126_000_000L)
                .put("quality", q).put("downloadId", "5BF4DCCC")
                .put("movie", org.json.JSONObject().put("id", 259).put("title", "How to Rob a Bank").put("year", 2026)))
            .put(org.json.JSONObject().put("path", "/storage/emulated/0/AurelServerMedia/Downloads/radarr/Fjord.2026.2160p.WEB-DL.mkv")
                .put("relativePath", "Fjord.2026.2160p.WEB-DL.mkv").put("size", 8_400_000_000L)
                .put("quality", org.json.JSONObject().put("quality", org.json.JSONObject().put("name", "WEBDL-2160p")))
                .put("movie", org.json.JSONObject().put("id", 260).put("title", "Fjord").put("year", 2026))
                .put("rejections", org.json.JSONArray().put(org.json.JSONObject().put("reason", "Not an upgrade for existing movie file(s)").put("type", "permanent"))))
            .put(org.json.JSONObject().put("path", "/storage/emulated/0/AurelServerMedia/Downloads/radarr/home.video.2019.mp4")
                .put("relativePath", "home.video.2019.mp4").put("size", 734_000_000L)
                .put("quality", org.json.JSONObject().put("quality", org.json.JSONObject().put("name", "Unknown"))))
        val list = com.medram.aurelserver.services.ArrManualImport.parse("radarr", arr)
        val w = com.medram.aurelserver.services.ArrManualImport.waiting(org.json.JSONObject().put("records", org.json.JSONArray()
            .put(org.json.JSONObject().put("downloadId", "5BF4DCCC").put("trackedDownloadState", "importBlocked")
                .put("statusMessages", org.json.JSONArray().put(org.json.JSONObject()
                    .put("messages", org.json.JSONArray().put("One or more movies expected in this release were not imported or missing")))))))
        t.previewImport("radarr", list, w)
        return t
    }

    @Test fun importList() {
        val a = Shots.activity()
        val t = importTab(a)
        Shots.view(a, "media_import", t.getView(), 2400)
    }

    @Test fun importListEnglish() {
        val a = Shots.activity(arabic = false)
        val t = importTab(a)
        Shots.view(a, "media_import_en", t.getView(), 2400)
    }

    @Test fun importDetails() {
        val a = Shots.activity()
        val t = importTab(a)
        t.getView()
        t.previewCandidate(1)
        val sheet = t.sheets.first()
        val cv = androidx.compose.ui.platform.ComposeView(a)
        cv.setContent { com.medram.aurelserver.ui.design.JxTheme { com.medram.aurelserver.ui.page.SheetBody(sheet) } }
        Shots.view(a, "media_import_details", cv, 1400)
    }

    @Test fun details() {
        val a = Shots.activity()
        val t = ServicesTab(a, host(a))
        val v = t.build()
        t.showDetails(MediaServiceManager.getInstance(a).allServices.first { it.id != "jellyfin" })
        val sheet = t.sheets.first()
        val cv = androidx.compose.ui.platform.ComposeView(a)
        cv.setContent { com.medram.aurelserver.ui.design.JxTheme { com.medram.aurelserver.ui.page.SheetBody(sheet) } }
        Shots.view(a, "media_details", cv, 2200)
    }
}
