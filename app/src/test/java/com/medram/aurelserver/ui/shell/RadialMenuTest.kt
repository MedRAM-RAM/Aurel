package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.medram.aurelserver.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w392dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadialMenuTest {
    private lateinit var act: Activity
    private lateinit var shell: FrameLayout
    private var stack = true
    private var active = 0
    private val selected = ArrayList<Int>()

    @Before
    fun setUp() {
        act = Robolectric.buildActivity(Activity::class.java).setup().get()
        act.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE).edit().clear().commit()
        AppTheme.init(act)
    }

    private fun build(style: Int = AppTheme.NAV_FLOATING): Pair<BottomNav, RadialMenu> {
        AppTheme.setNavStyle(act, style)
        shell = FrameLayout(act)
        shell.setBackgroundColor(AppTheme.bg())
        lateinit var menu: RadialMenu
        val nav = BottomNav(act, object : BottomNav.Host {
            override fun activeTab() = active
            override fun isMediaStackEnabled() = stack
            override fun isDrawerTab(tab: Int) = false
            override fun toggleDrawer() = menu.toggle()
            override fun switchTo(tab: Int) { active = tab }
            override fun reselected(tab: Int) {}
        })
        shell.addView(nav.build(), FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM))
        nav.applyInsets(0)
        nav.updateSelection()
        menu = RadialMenu(act, object : RadialMenu.Host {
            override fun selectTab(tab: Int) { selected.add(tab); active = tab; menu.close() }
            override fun activeTab() = active
            override fun isMediaStackEnabled() = stack
            override fun menuAnchor(): View? = nav.menuItem()
        })
        menu.build(shell)
        act.setContentView(shell)
        layout()
        return nav to menu
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idle()
        val w = act.resources.displayMetrics.widthPixels
        val h = act.resources.displayMetrics.heightPixels
        shell.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        shell.layout(0, 0, w, h)
    }

    private fun overlay(): FrameLayout = shell.getChildAt(shell.childCount - 1) as FrameLayout

    private fun icons(): List<View> = (0 until overlay().childCount).map { overlay().getChildAt(it) }
        .filter { it.isClickable && it.contentDescription != null && it.contentDescription != "Close" }

    private fun snapshot(name: String) {
        val dir = System.getProperty("radial.shots") ?: return
        layout()
        val bmp = Bitmap.createBitmap(shell.width, shell.height, Bitmap.Config.ARGB_8888)
        shell.draw(Canvas(bmp))
        java.io.File(dir).mkdirs()
        java.io.FileOutputStream(java.io.File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun menuItemOpensTheFanWithServicesAndNoBottomBarDuplicates() {
        val (nav, menu) = build()
        nav.menuItem()!!.performClick()
        layout()
        assertTrue(menu.isOpen)
        assertEquals(View.VISIBLE, overlay().visibility)
        val names = icons().map { it.contentDescription.toString().substringBefore(",") }
        assertEquals(listOf("Library · Jellyfin", "Series · Sonarr", "Movies · Radarr", "Search sites · Prowlarr", "Downloads · Transmission", "Media", "Activity"), names)
        // Services say whether they run; plain screens are just their name.
        assertTrue(icons()[1].contentDescription.endsWith("Stopped"))
        assertEquals("Media", icons()[5].contentDescription)
        // Every icon is inside the screen and above the bottom edge.
        for (v in icons()) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            assertTrue(lp.leftMargin >= 0 && lp.leftMargin + v.layoutParams.width <= shell.width)
            assertTrue(lp.topMargin >= 0 && lp.topMargin + v.layoutParams.height <= shell.height)
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        snapshot("radial-open")
    }

    @Test
    fun tappingAnIconOpensItsScreenAndCloses() {
        val (nav, menu) = build()
        nav.menuItem()!!.performClick()
        layout()
        icons().first { it.contentDescription.startsWith("Movies") }.performClick()
        assertEquals(listOf(RadialMenu.TAB_RADARR), selected)
        assertFalse(menu.isOpen)
    }

    @Test
    fun withoutTheMediaStackOnlyTheLibraryIsShown() {
        stack = false
        val (_, menu) = build()
        menu.open()
        layout()
        assertEquals(listOf("Library · Jellyfin"), icons().map { it.contentDescription.toString().substringBefore(",") })
    }

    @Test
    fun barStyleIsSavedAndResetGoesBackToFloating() {
        assertEquals(AppTheme.NAV_FLOATING, AppTheme.getNavStyle(act))
        val (nav, _) = build(AppTheme.NAV_LINE)
        assertTrue(nav.isLine)
        val lp = nav.view.layoutParams as FrameLayout.LayoutParams
        assertEquals(0, lp.leftMargin)
        assertEquals(0, lp.bottomMargin)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        snapshot("nav-line")
        AppTheme.resetAll(act)
        assertEquals(AppTheme.NAV_FLOATING, AppTheme.getNavStyle(act))
    }

    @Test
    fun floatingBarKeepsItsMargins() {
        val (nav, _) = build(AppTheme.NAV_FLOATING)
        assertFalse(nav.isLine)
        assertTrue((nav.view.layoutParams as FrameLayout.LayoutParams).leftMargin > 0)
        snapshot("nav-floating")
    }
}
