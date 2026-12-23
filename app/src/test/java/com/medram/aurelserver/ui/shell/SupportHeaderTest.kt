package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.ui.settings.SettingsTab
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-ldltr-w320dp-h640dp-mdpi")
class SupportHeaderTest {
    private val host = object : ServiceScreens.Host {
        override fun content() = null
        override fun setupOverlay() = null
        override fun isSetupShowing() = false
        override fun bottomInset() = 0
        override fun controller() = null
        override fun openFrom(tab: Int, returnTo: Int) {}
        override fun openDiscover() {}
        override fun openNotice(kind: String) {}
        override fun showInstall(svc: ManagedService) {}
        override fun startJellyfin() {}
        override fun openImport() {}
    }

    @Test fun settingsOnlyWithIndependentBell() = checkHeader(false)

    @Test
    @Config(qualifiers = "ar-ldrtl-w320dp-h640dp-mdpi")
    fun arabicSettings() = checkHeader(true)

    private fun checkHeader(arabic: Boolean) {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        I18n.setLanguage(act, if (arabic) I18n.LANG_AR else I18n.LANG_EN)
        val screens = ServiceScreens(act, host)
        for (mode in listOf(AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)) {
            AppTheme.setMode(act, mode)
            var bells = 0
            val header = BottomNav.buildHeader(act) { bells++ }
            header.layoutDirection = if (arabic) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val row = header.findViewWithTag<LinearLayout>(BottomNav.TAG_ACTIONS)
            BottomNav.setActions(header, act, screens.headerActionsFor(3))
            val button = row.getChildAt(0) as UiKit.IconButton
            assertTrue(button.text.contains("Ko-fi"))
            assertEquals(if (arabic) "ادعم Aurel عبر Ko-fi" else "Support Aurel on Ko-fi", button.contentDescription)
            assertEquals(AppTheme.text(), button.currentTextColor)
            assertTrue(ColorUtils.calculateContrast(button.currentTextColor, AppTheme.bg()) >= 4.5)
            val bell = header.findViewWithTag<View>(BottomNav.TAG_BADGE).parent as View
            header.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            header.layout(0, 0, 320, header.measuredHeight)
            assertTrue(button.height >= 48)
            assertTrue(if (arabic) bell.right <= row.left else row.right <= bell.left)
            button.performClick()
            val intent = shadowOf(act).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://ko-fi.com/medram", intent.dataString)
            assertEquals(0, bells)
            bell.performClick()
            assertEquals(1, bells)
            for (tab in listOf(0, 1, 2, 5, 6, ServicesMenu.TAB_DISCOVER, ServicesMenu.TAB_DOWNLOADS)) {
                BottomNav.setActions(header, act, screens.headerActionsFor(tab))
                assertNull(button.parent)
                assertFalse((0 until row.childCount).any { row.getChildAt(it) is UiKit.IconButton })
            }
        }
    }

    class NoBrowser : Activity() {
        override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
    }

    @Test fun missingBrowserShowsSupportAddress() {
        val act = Robolectric.buildActivity(NoBrowser::class.java).setup().get()
        SettingsTab.supportAction(act).onClick.run()
        assertTrue(ShadowToast.getTextOfLatestToast().contains("https://ko-fi.com/medram"))
    }
}
