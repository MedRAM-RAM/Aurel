package com.medram.aurelserver

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.termux.R

/**
 * Full-screen host of the Media storage tool ([MediaLibrariesView]), opened from Settings and the
 * storage health cards. The same tool is shown in the Media tab.
 */
class JellyfinStorageActivity : AppCompatActivity() {

    private var storage: MediaLibrariesView? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(I18n.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.init(this)
        AppTheme.applyNightMode()
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.isAppearanceLightStatusBars = !AppTheme.isDark()
        bars.isAppearanceLightNavigationBars = !AppTheme.isDark()
        window.statusBarColor = AppTheme.bg()
        window.navigationBarColor = AppTheme.bg()

        val outer = UiKit.column(this)
        outer.setBackgroundColor(AppTheme.bg())
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val sb = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nb = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(0, sb.top, 0, nb.bottom)
            insets
        }

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        val page = UiKit.column(this)
        UiKit.pagePadding(page)

        val pad = UiKit.dp(this, 8f)
        val back = ImageView(this)
        back.setImageResource(R.drawable.ic_back)
        back.setColorFilter(AppTheme.text())
        back.setPadding(pad, pad, pad, pad)
        back.background = UiKit.rowRipple(this)
        back.contentDescription = I18n.tr("Back")
        back.setOnClickListener { finish() }
        val top = UiKit.row(this)
        top.gravity = Gravity.CENTER_VERTICAL
        val size = UiKit.dp(this, 40f)
        top.addView(back, LinearLayout.LayoutParams(size, size))
        page.addView(top)

        page.addView(UiKit.header(this, I18n.tr("Media storage"), I18n.tr("Movies and TV libraries, their folders and drives"), null))
        val s = MediaLibrariesView(this)
        storage = s
        page.addView(s.view)

        scroll.addView(page)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        setContentView(I18n.attach(outer))
    }

    override fun onResume() {
        super.onResume()
        storage?.refresh(false)
    }
}
