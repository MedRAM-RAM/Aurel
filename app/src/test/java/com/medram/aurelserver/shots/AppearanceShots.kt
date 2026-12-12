package com.medram.aurelserver.shots

import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.settings.AppearanceSettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.ui.shell.BottomNav
import com.medram.aurelserver.ui.shell.MenuMorphDrawable
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class AppearanceShots {

    private fun themed(mode: Int, accent: Int, style: Int, nav: Int = AppTheme.NAV_FLOATING): AppCompatActivity {
        val a = Shots.activity()
        AppTheme.setMode(a, mode)
        AppTheme.setAccent(a, accent)
        AppTheme.setStyle(a, style)
        AppTheme.setNavStyle(a, nav)
        return a
    }

    private fun settings(a: AppCompatActivity): ScrollView {
        val body = AppearanceSettings(SettingsKit(a), Runnable {}).build()
        return ScrollView(a).apply {
            setPadding(UiKit.dp(a, 16f), 0, UiKit.dp(a, 16f), 0)
            addView(body)
        }
    }

    @Test fun appearanceAmberJellyarr() {
        val a = themed(AppTheme.MODE_DARK, 3, AppTheme.STYLE_JELLYARR)
        Shots.view(a, "appearance_amber", settings(a), 3400)
    }

    @Test fun appearanceAmoledTonal() {
        val a = themed(AppTheme.MODE_AMOLED, 2, AppTheme.STYLE_TONAL)
        Shots.view(a, "appearance_amoled_tonal", settings(a), 1800)
    }

    @Test fun bars() {
        val a = themed(AppTheme.MODE_DARK, 3, AppTheme.STYLE_JELLYARR)
        val col = UiKit.column(a)
        for (nav in intArrayOf(AppTheme.NAV_FLOATING, AppTheme.NAV_LINE, AppTheme.NAV_ISLAND)) {
            AppTheme.setNavStyle(a, nav)
            val bn = BottomNav(a, object : BottomNav.Host {
                override fun activeTab() = 0
                override fun isMediaStackEnabled() = true
                override fun isDrawerTab(tab: Int) = false
                override fun toggleDrawer() {}
                override fun switchTo(tab: Int) {}
                override fun reselected(tab: Int) {}
            })
            val frame = FrameLayout(a)
            val v = bn.build()
            frame.addView(v, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
            bn.applyInsets(0)
            bn.updateSelection()
            col.addView(frame, LinearLayout.LayoutParams(-1, UiKit.dp(a, 110f)))
        }
        val morphs = UiKit.row(a)
        for (p in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val m = MenuMorphDrawable(UiKit.dp(a, 2.5f).toFloat(), AppTheme.text(), AppTheme.accent()).apply { progress = p }
            morphs.addView(android.widget.ImageView(a).apply { setImageDrawable(m) }, LinearLayout.LayoutParams(0, UiKit.dp(a, 64f), 1f))
        }
        col.addView(morphs)
        Shots.view(a, "bars", col, 900)
    }
}
