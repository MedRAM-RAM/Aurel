package com.medram.aurelserver.ui.shell

import com.medram.aurelserver.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** The three forms of the arc on phones of every width, from the left and from the right. */
class ArcPlacesTest {
    private val half = ArcPlaces.ITEM / 2

    /** The bar as BottomNav draws it on a screen [w] wide: five items, the first one is Menu. */
    private fun bar(nav: Int, w: Float, fromRight: Boolean): ArcPlaces.Bar {
        val left = when (nav) {
            AppTheme.NAV_LINE -> 0f
            AppTheme.NAV_ISLAND -> (w - 292f) / 2
            else -> 14f
        }
        val item = (w - 2 * left) / 5
        val menu = left + item / 2
        return ArcPlaces.Bar(left, w - left, 600f, if (fromRight) w - menu else menu, 630f)
    }

    private fun everywhere(check: (nav: Int, w: Float, bar: ArcPlaces.Bar, spots: List<ArcPlaces.Spot>) -> Unit) {
        for (nav in AppTheme.NAV_FLOATING..AppTheme.NAV_ISLAND) for (w in listOf(320f, 360f, 393f, 412f, 600f, 850f)) for (fromRight in listOf(false, true)) {
            val b = bar(nav, w, fromRight)
            check(nav, w, b, ArcPlaces.of(nav, w, b, 5, 2))
        }
    }

    @Test
    fun everyIconIsOnTheScreenAndClearOfTheBar() = everywhere { nav, w, bar, spots ->
        assertEquals(7, spots.size)
        for (s in spots) {
            assertTrue("$nav $w: ${s.x}", s.x - half >= 0f && s.x + half <= w)
            assertTrue("$nav $w: ${s.y}", s.y + half <= bar.top && s.y - half >= 300f)
        }
    }

    @Test
    fun noTwoIconsTouch() = everywhere { nav, w, _, spots ->
        for (i in spots.indices) for (j in 0 until i) {
            val apart = hypot(spots[i].x - spots[j].x, spots[i].y - spots[j].y)
            assertTrue("$nav $w: $i and $j are $apart apart", apart >= ArcPlaces.ITEM + 6f)
        }
    }

    @Test
    fun theRightIsTheMirrorOfTheLeft() {
        for (nav in AppTheme.NAV_FLOATING..AppTheme.NAV_ISLAND) {
            val left = ArcPlaces.of(nav, 393f, bar(nav, 393f, false), 5, 2)
            val right = ArcPlaces.of(nav, 393f, bar(nav, 393f, true), 5, 2)
            left.zip(right).forEach { (l, r) ->
                assertEquals(393f - l.x, r.x, 0.01f)
                assertEquals(l.y, r.y, 0.01f)
            }
            // The first entry is on the side where the reading starts.
            assertTrue(left[0].x < left[4].x)
        }
    }

    @Test
    fun theArchStandsOverTheMiddleOfTheIsland() {
        val bar = bar(AppTheme.NAV_ISLAND, 393f, true)
        val spots = ArcPlaces.of(AppTheme.NAV_ISLAND, 393f, bar, 5, 2)
        assertEquals(393f / 2, spots[2].x, 0.01f)
        assertEquals(spots[0].y, spots[4].y, 0.01f)
        assertEquals(spots[5].y, spots[6].y, 0.01f)
        // Its ends are over the ends of the island, not beyond them.
        assertEquals(bar.right - half, spots[0].x, 0.01f)
        assertEquals(bar.left + half, spots[4].x, 0.01f)
    }

    @Test
    fun theWheelHoldsItsIcons() {
        for (fromRight in listOf(false, true)) {
            val corner = if (fromRight) 360f else 0f
            ArcPlaces.of(AppTheme.NAV_LINE, 360f, bar(AppTheme.NAV_LINE, 360f, fromRight), 5, 2).forEachIndexed { i, s ->
                val r = hypot(abs(s.x - corner), 600f - s.y)
                if (i < 5) assertTrue(r - half > ArcPlaces.WHEEL_INNER && r + half < ArcPlaces.WHEEL) else assertTrue(r + half < ArcPlaces.WHEEL_INNER)
            }
        }
    }

    @Test
    fun theLibraryAloneHasAPlaceToo() {
        for (nav in AppTheme.NAV_FLOATING..AppTheme.NAV_ISLAND) {
            val b = bar(nav, 360f, false)
            val s = ArcPlaces.of(nav, 360f, b, 1, 0).single()
            assertTrue(s.y + half <= b.top && s.x - half >= 0f && s.x + half <= 360f)
        }
    }
}
