package com.medram.aurelserver.shots

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.ui.shell.BottomNav
import com.medram.aurelserver.ui.shell.ServicesMenu
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The services menu, open: every way to show it beside every bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w393dp-h700dp-xhdpi")
class MenuShots {
    private val bars = listOf("floating" to AppTheme.NAV_FLOATING, "line" to AppTheme.NAV_LINE, "island" to AppTheme.NAV_ISLAND)
    private val ways = listOf("arc" to AppTheme.MENU_ARC, "row" to AppTheme.MENU_ROW, "grid" to AppTheme.MENU_GRID, "list" to AppTheme.MENU_LIST)

    private fun shots(name: String, arabic: Boolean, look: Int, height: Int = 700, active: Int = 0, language: String? = null) {
        for ((bar, nav) in bars) for ((way, menu) in ways) {
            val a = Shots.activity(arabic)
            language?.let { I18n.setLanguage(a, it) }
            AppTheme.setLook(a, look)
            AppTheme.setNavStyle(a, nav)
            AppTheme.setMenuStyle(a, menu)
            open(a, "menu_${name}_${bar}_$way", UiKit.dp(a, height.toFloat()), active)
        }
    }

    private fun open(a: AppCompatActivity, name: String, height: Int, active: Int) {
        lateinit var menu: ServicesMenu
        val bar = BottomNav(a, object : BottomNav.Host {
            override fun activeTab() = active
            override fun isMediaStackEnabled() = true
            override fun isDrawerTab(tab: Int) = tab == ServicesMenu.TAB_RADARR
            override fun toggleDrawer() = menu.toggle()
            override fun switchTo(tab: Int) {}
            override fun reselected(tab: Int) {}
        })
        menu = ServicesMenu(a, object : ServicesMenu.Host {
            override fun selectTab(tab: Int) {}
            override fun activeTab() = active
            override fun isMediaStackEnabled() = true
            override fun bar() = bar
        }) { it != "prowlarr" }
        val shell = FrameLayout(a)
        shell.addView(screen(a), FrameLayout.LayoutParams(-1, -1))
        menu.build(shell)
        shell.addView(bar.build(), FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bar.applyInsets(0)
        bar.updateSelection()
        Shots.view(a, name, shell, height)   // laid out first: the menu opens from where the bar is
        menu.open()
        (shell.parent as ViewGroup).removeView(shell)
        Shots.view(a, name, shell, height)
    }

    /** Something to lie under the menu. */
    private fun screen(a: AppCompatActivity): View = UiKit.column(a).apply {
        fun dp(v: Int) = UiKit.dp(a, v.toFloat())
        setPadding(dp(16), dp(16), dp(16), 0)
        addView(View(a).apply { background = UiKit.shape(a, AppTheme.fill(), 0, 22) }, LinearLayout.LayoutParams(-1, dp(120)).apply { bottomMargin = dp(12) })
        repeat(6) {
            val row = UiKit.row(a)
            repeat(2) { i ->
                val card = UiKit.card(a)
                card.addView(UiKit.subtitle(a, "المكتبة"))
                card.addView(UiKit.caption(a, "Jellyfin"))
                row.addView(card, LinearLayout.LayoutParams(0, dp(92), 1f).apply { if (i > 0) marginStart = dp(12); bottomMargin = dp(12) })
            }
            addView(row)
        }
    }

    @Test fun black() = shots("black", true, 4)
    @Test fun daylight() = shots("daylight", true, 1, active = ServicesMenu.TAB_RADARR)
    @Test @Config(qualifiers = "en-ldltr-w320dp-h640dp-xhdpi") fun small() = shots("small", false, 0, 640, ServicesMenu.TAB_RADARR)
    /** Long words and the phone's large letters. */
    @Test @Config(qualifiers = "fr-ldltr-w360dp-h740dp-xhdpi") fun large() {
        RuntimeEnvironment.setFontScale(1.3f)
        shots("large", false, 2, 740, language = "fr")
    }
    @Test @Config(qualifiers = "en-ldltr-w800dp-h360dp-xhdpi") fun turned() = shots("turned", false, 5, 360)
}
