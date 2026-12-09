package com.jellyarr.app.shots

import android.view.View
import com.jellyarr.app.JellyfinController
import com.jellyarr.app.model.ManagedService
import com.jellyarr.app.services.MediaServiceManager
import com.jellyarr.app.ui.services.ServicesTab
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
        override fun refreshCompanionButtons() {}
        override fun refreshHomeServicesBadge() {}
        override fun triggerServerAction(action: String) {}
        override fun syncAll() {}
        override fun showPresets() {}
        override fun buildAccountCard(): com.jellyarr.app.ui.page.Block = com.jellyarr.app.ui.page.Block.Custom { }
        override fun syncAccounts() {}
        override fun showInstall(svc: ManagedService) {}
        override fun confirmUninstall(svc: ManagedService) {}
        override fun lanIp(): String? = "192.168.1.20"
    }

    @Test fun services() {
        val a = Shots.activity()
        val t = ServicesTab(a, host(a))
        Shots.view(a, "media", t.build())
    }

    @Test fun details() {
        val a = Shots.activity()
        val t = ServicesTab(a, host(a))
        val v = t.build()
        t.showDetails(MediaServiceManager.getInstance(a).allServices.first { it.id != "jellyfin" })
        val sheet = t.sheets.first()
        val cv = androidx.compose.ui.platform.ComposeView(a)
        cv.setContent { com.jellyarr.app.ui.design.JxTheme { com.jellyarr.app.ui.page.SheetBody(sheet) } }
        Shots.view(a, "media_details", cv, 2200)
    }
}
