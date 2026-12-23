package com.medram.aurelserver.ui.shell

import com.medram.aurelserver.AppTheme
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the icons of the services menu stand when it is an arc. Beside each bar the arc has another form: a fan around the
 * Menu item of the floating card, a quarter wheel in the corner the line runs into, an arch that stands on both ends of
 * the island. Plain numbers (dp from the top left corner), so every width and both directions are tested on the JVM.
 */
internal object ArcPlaces {
    /** Side of one icon's touch area. */
    const val ITEM = 52f
    /** Radius of the wheel's ground, and of the line between its two rings. */
    const val WHEEL = 244f
    const val WHEEL_INNER = 160f

    private const val FAR = 216f
    private const val NEAR = 122f
    private const val WHEEL_FAR = 208f
    private const val WHEEL_NEAR = 112f
    /** From the edge of the screen, or of the bar, to the middle of the nearest icon. */
    private const val CLEAR = ITEM / 2 + 6f

    class Spot(val x: Float, val y: Float)

    /** The bottom bar on the screen: its sides and top edge, and the middle of its Menu item. */
    class Bar(val left: Float, val right: Float, val top: Float, val menuX: Float, val menuY: Float) {
        /** The bar starts at the right, as in Arabic. */
        val fromRight get() = menuX > (left + right) / 2
    }

    /** The places of [services] on the outer ring and then of [screens] on the inner one, each from the side where the bar starts. */
    fun of(nav: Int, screenWidth: Float, bar: Bar, services: Int, screens: Int): List<Spot> {
        val inward = if (bar.fromRight) -1f else 1f
        return when (nav) {
            AppTheme.NAV_LINE -> {
                val corner = if (bar.fromRight) screenWidth else 0f
                val from = degrees(asin(CLEAR / WHEEL_FAR))
                ring(corner, bar.top, inward, WHEEL_FAR, services, from, 90f - from) +
                    ring(corner, bar.top, inward, WHEEL_NEAR, screens, 22f, 68f)
            }
            AppTheme.NAV_ISLAND -> {
                val middle = (bar.left + bar.right) / 2
                // The outer icons stand on the ends of the island, as far above it as a card would.
                val foot = ITEM / 2 + 8f
                val half = minOf((bar.right - bar.left) / 2, screenWidth / 2 - 8f) - ITEM / 2
                val end = degrees(atan2(half, foot))
                val arch = if (services > 1) ring(middle, bar.top, inward, hypot(half, foot), services, -end, end) else emptyList()
                val under = services + screens - arch.size
                arch + List(under) { Spot(middle + inward * (it - (under - 1) / 2f) * 68f, bar.top - foot - 12f) }
            }
            else -> ring(bar.menuX, bar.menuY, inward, FAR, services, 0f, 70f) + ring(bar.menuX, bar.menuY, inward, NEAR, screens, 5f, 55f)
        }
    }

    /** [n] places at even steps on a circle, between two angles from straight up; positive ones lean [inward]. */
    private fun ring(cx: Float, cy: Float, inward: Float, r: Float, n: Int, from: Float, to: Float): List<Spot> = List(n) { i ->
        val a = Math.toRadians((if (n == 1) (from + to) / 2 else from + (to - from) * i / (n - 1)).toDouble()).toFloat()
        Spot(cx + inward * r * sin(a), cy - r * cos(a))
    }

    private fun degrees(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()
}
