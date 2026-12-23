package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-ldltr-w392dp-h850dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServicesMenuTest {
    private lateinit var act: Activity
    private lateinit var shell: FrameLayout
    private lateinit var screen: View
    private lateinit var nav: BottomNav
    private lateinit var menu: ServicesMenu
    private var stack = true
    private var active = 0
    private val selected = ArrayList<Int>()
    private val again = ArrayList<Int>()

    private val bars = AppTheme.NAV_FLOATING..AppTheme.NAV_ISLAND
    private val ways = AppTheme.MENU_ARC..AppTheme.MENU_LIST

    @Before
    fun setUp() {
        act = Robolectric.buildActivity(Activity::class.java).setup().get()
        act.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE).edit().clear().commit()
        AppTheme.init(act)
        I18n.init(act)
    }

    private fun build(bar: Int = AppTheme.NAV_FLOATING, way: Int? = null) {
        AppTheme.setNavStyle(act, bar)
        way?.let { AppTheme.setMenuStyle(act, it) }
        shell = FrameLayout(act)
        screen = View(act)
        shell.addView(screen, FrameLayout.LayoutParams(-1, -1))
        nav = BottomNav(act, object : BottomNav.Host {
            override fun activeTab() = active
            override fun isMediaStackEnabled() = stack
            override fun isDrawerTab(tab: Int) = tab == ServicesMenu.TAB_RADARR
            override fun toggleDrawer() = menu.toggle()
            override fun switchTo(tab: Int) { active = tab }
            override fun reselected(tab: Int) { again.add(tab) }
        })
        menu = ServicesMenu(act, object : ServicesMenu.Host {
            override fun selectTab(tab: Int) { selected.add(tab); active = tab; menu.close() }
            override fun activeTab() = active
            override fun isMediaStackEnabled() = stack
            override fun bar() = nav
        }) { it == "jellyfin" }
        menu.build(shell)
        shell.addView(nav.build(), FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        nav.applyInsets(0)
        nav.updateSelection()
        act.setContentView(shell)
        layout()
    }

    private fun layout(w: Int = act.resources.displayMetrics.widthPixels, h: Int = act.resources.displayMetrics.heightPixels) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        shell.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        shell.layout(0, 0, w, h)
    }

    private fun tapMenu(h: Int = act.resources.displayMetrics.heightPixels) {
        nav.menuItem()!!.performClick()
        layout(h = h)
    }

    private fun overlay() = shell.getChildAt(1) as FrameLayout

    /** The entries of the open menu, in reading order. */
    private fun entries(): List<View> = everything(overlay()).filter { it.isClickable && it.contentDescription != null }

    private fun everything(v: View): List<View> =
        if (v is ViewGroup) (0 until v.childCount).flatMap { val c = v.getChildAt(it); listOf(c) + everything(c) } else emptyList()

    private fun names() = entries().map { it.contentDescription.toString().substringBefore(",") }

    private fun placeOf(v: View) = Rect(0, 0, v.width, v.height).also { shell.offsetDescendantRectToMyCoords(v, it) }

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    private val all = listOf("Library · Jellyfin", "Movies · Radarr", "Series · Sonarr", "Downloads · Transmission",
        "Search sites · Prowlarr", "Media", "Activity")

    /** Every way beside every bar: all entries, large enough to press, on the screen, clear of the bar and of each other. */
    private fun checkEverywhere() {
        for (bar in bars) for (way in ways) {
            val at = "bar $bar, way $way"
            build(bar, way)
            tapMenu()
            assertTrue(at, menu.isOpen)
            assertEquals(at, all.sorted(), names().sorted())
            val places = entries().map { placeOf(it) }
            val top = placeOf(nav.view).top
            places.forEachIndexed { i, r ->
                assertTrue("$at: ${names()[i]} is $r", r.width() >= dp(46) && r.height() >= dp(46))
                assertTrue("$at: ${names()[i]} is $r of ${shell.width}", r.left >= 0 && r.right <= shell.width && r.top >= 0 && r.bottom <= top)
                // Round icons on an arc may share a corner of their squares (ArcPlacesTest measures them).
                if (way != AppTheme.MENU_ARC) for (j in 0 until i) assertFalse("$at: ${names()[i]} lies on ${names()[j]}", Rect.intersects(r, places[j]))
            }
            // No name is cut, and no word of one is broken.
            for (t in everything(overlay()).filterIsInstance<TextView>()) for (l in 0 until (t.layout?.lineCount ?: 0)) {
                assertEquals("$at: \"${t.text}\" is cut", 0, t.layout.getEllipsisCount(l))
                val end = t.layout.getLineEnd(l)
                assertTrue("$at: \"${t.text}\" is broken at $end", end == t.text.length || t.text[end - 1] == ' ')
            }
        }
    }

    @Test fun fitsAUsualPhone() = checkEverywhere()

    @Test @Config(qualifiers = "en-ldltr-w320dp-h640dp-xhdpi") fun fitsASmallPhone() = checkEverywhere()

    /** The written names in every language of the app and with the phone's large letters. */
    @Test @Config(qualifiers = "en-ldltr-w360dp-h740dp-xhdpi")
    fun namesStayWholeInEveryLanguageAndLetterSize() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            setUp()
            for (code in I18n.languages.keys) {
                I18n.setLanguage(act, code)
                for (bar in bars) for (way in listOf(AppTheme.MENU_GRID, AppTheme.MENU_LIST)) {
                    build(bar, way)
                    tapMenu()
                    val at = "$code, letters $scale, bar $bar, way $way"
                    for (t in everything(overlay()).filterIsInstance<TextView>()) for (l in 0 until t.layout.lineCount) {
                        val end = t.layout.getLineEnd(l)
                        assertEquals("$at: \"${t.text}\" is cut", 0, t.layout.getEllipsisCount(l))
                        assertTrue("$at: \"${t.text}\" is broken at $end",
                            end == t.text.length || t.text[end - 1] == ' ' || code in setOf("ja", "zh"))
                        assertTrue("$at: \"${t.text}\" is higher than its row", t.layout.height <= t.height)
                    }
                    val sheet = placeOf(overlay().getChildAt(0))
                    assertTrue("$at: $sheet", sheet.left >= 0 && sheet.right <= shell.width && sheet.top >= 0 && sheet.bottom <= placeOf(nav.view).top)
                }
            }
        }
    }

    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h640dp-xhdpi")
    fun fitsInArabicAndStartsAtTheRight() {
        I18n.setLanguage(act, I18n.LANG_EN)   // the names to compare with; the direction is the phone's
        checkEverywhere()
        for (bar in bars) for (way in ways) {
            build(bar, way)
            tapMenu()
            val first = placeOf(entries().first { it.contentDescription.startsWith("Library") })
            val last = placeOf(entries().first { it.contentDescription.startsWith("Activity") })
            val menuItem = placeOf(nav.menuItem()!!)
            assertTrue(menuItem.centerX() > shell.width / 2)
            if (way != AppTheme.MENU_LIST) assertTrue("bar $bar, way $way", first.centerX() > last.centerX() || way == AppTheme.MENU_GRID)
            else assertTrue("bar $bar: the list hangs at the side of the Menu item", first.right >= menuItem.centerX())
        }
    }

    @Test
    fun theLibrarySaysItIsOnAndTheOthersThatTheyAreOff() {
        build()
        tapMenu()
        assertEquals("Library · Jellyfin, On", entries()[0].contentDescription)
        assertEquals("Movies · Radarr, Off", entries()[1].contentDescription)
        assertEquals("Media", entries()[5].contentDescription)
    }

    @Test
    fun anEntryOpensItsScreenAndClosesTheMenu() {
        for (way in ways) {
            build(way = way)
            tapMenu()
            entries().first { it.contentDescription.startsWith("Movies") }.performClick()
            layout()
            assertEquals(ServicesMenu.TAB_RADARR, selected.last())
            assertFalse(menu.isOpen)
            assertEquals(View.GONE, overlay().visibility)
            assertEquals(0, overlay().childCount)
        }
    }

    @Test
    fun theOpenScreenIsMarked() {
        active = ServicesMenu.TAB_RADARR
        for (bar in bars) for (way in ways) {
            build(bar, way)
            tapMenu()
            assertEquals(listOf("Movies · Radarr"), entries().filter { it.isSelected }.map { it.contentDescription.toString().substringBefore(",") })
        }
    }

    @Test
    fun theBarStaysLitAndWorksWhileTheMenuIsOpen() {
        build()
        tapMenu()
        fun item(tab: Int) = nav.view.findViewWithTag<View>(tab)
        assertEquals("Close", item(-1).contentDescription)
        assertTrue(shell.indexOfChild(nav.view) > shell.indexOfChild(overlay()))
        assertTrue("the Menu item is the lit one", item(-1).isSelected && !item(0).isSelected)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, screen.importantForAccessibility)
        // The screen that is shown already: back to it, not a second tap on it.
        item(0).performClick()
        layout()
        assertFalse(menu.isOpen)
        assertTrue(again.isEmpty())
        assertEquals("Menu", item(-1).contentDescription)
        assertTrue(item(0).isSelected && !item(-1).isSelected)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, screen.importantForAccessibility)
    }

    @Test
    fun aTapOutsideOrATurnedPhoneClosesIt() {
        build()
        tapMenu()
        overlay().performClick()
        layout()
        assertFalse(menu.isOpen)
        tapMenu()
        assertTrue(menu.isOpen)
        layout(shell.height, shell.width)
        layout(shell.width, shell.height)
        assertFalse("its places belong to the other size", menu.isOpen)
    }

    @Test
    fun withoutTheMediaStackOnlyTheLibraryIsShown() {
        stack = false
        for (bar in bars) for (way in ways) {
            build(bar, way)
            tapMenu()
            assertEquals("bar $bar, way $way", listOf("Library · Jellyfin"), names())
        }
    }

    @Test @Config(qualifiers = "en-ldltr-w800dp-h360dp-xhdpi")
    fun aLowScreenScrollsTheList() {
        for (bar in bars) {
            build(bar, AppTheme.MENU_LIST)
            tapMenu()
            val sheet = overlay().getChildAt(0) as android.widget.ScrollView
            val r = placeOf(sheet)
            assertTrue("$r", r.top >= 0 && r.bottom <= placeOf(nav.view).top)
            assertTrue(sheet.getChildAt(0).height > sheet.height)
        }
    }

    @Test
    fun aLowWindowGetsRowsInsteadOfAnArcThatWouldLeaveIt() {
        for (bar in bars) {
            build(bar, AppTheme.MENU_ARC)
            layout(h = dp(260))
            tapMenu(h = dp(260))
            val places = entries().map { placeOf(it) }
            assertEquals(7, places.size)
            assertTrue("bar $bar: $places", places.all { it.top >= 0 && it.bottom <= placeOf(nav.view).top })
            assertEquals("bar $bar: five in one line", 1, places.take(5).map { it.top }.distinct().size)
        }
    }

    @Test
    fun untilOneIsChosenTheMenuGoesWithTheBar() {
        fun style() = AppTheme.getMenuStyle(act)
        assertEquals(AppTheme.MENU_GRID, style())
        AppTheme.setNavStyle(act, AppTheme.NAV_LINE)
        assertEquals(AppTheme.MENU_LIST, style())
        AppTheme.setNavStyle(act, AppTheme.NAV_ISLAND)
        assertEquals(AppTheme.MENU_ARC, style())
        AppTheme.setMenuStyle(act, AppTheme.MENU_ROW)
        AppTheme.setNavStyle(act, AppTheme.NAV_LINE)
        assertEquals("the choice stays", AppTheme.MENU_ROW, style())
        AppTheme.setLook(act, 3)
        assertEquals("a look changes the bar, not the chosen menu", AppTheme.MENU_ROW, style())
        AppTheme.resetAll(act)
        assertEquals(AppTheme.NAV_FLOATING, AppTheme.getNavStyle(act))
        assertEquals(AppTheme.MENU_GRID, style())
    }

    @Test
    fun theLineLiesOnTheEdgeAndTheCardKeepsItsMargins() {
        build(AppTheme.NAV_LINE)
        assertTrue(nav.isLine)
        assertEquals(Rect(0, shell.height - nav.view.height, shell.width, shell.height), placeOf(nav.view))
        build(AppTheme.NAV_FLOATING)
        assertFalse(nav.isLine)
        assertTrue(placeOf(nav.view).left > 0)
    }
}
