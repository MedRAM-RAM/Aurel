package com.jellyarr.app

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppThemeAppearanceTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE).edit().clear().commit()
        AppTheme.init(ctx)
    }

    @Test
    fun freshInstallGetsJellyarrStyleSoftCornersAndBrandAccent() {
        assertEquals(AppTheme.STYLE_JELLYARR, AppTheme.getStyle())
        assertEquals(AppTheme.CORNERS_SOFT, AppTheme.getCorners())
        assertEquals(AppTheme.ACCENT_BRAND, AppTheme.getAccentIndex())
        assertEquals(0xFF0A0C20.toInt(), AppTheme.bg())
        assertEquals(8f, AppTheme.radius(16f), 0f)
    }

    @Test
    fun anAccentChosenBeforeIsKept() {
        AppTheme.setAccent(ctx, 0)
        assertEquals(0, AppTheme.getAccentIndex())
    }

    @Test
    fun cornerChoiceScalesRadii() {
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SHARP)
        assertEquals(4f, AppTheme.radius(16f), 0f)
        AppTheme.setCorners(ctx, AppTheme.CORNERS_ROUND)
        assertEquals(16f, AppTheme.radius(16f), 0f)
    }

    @Test
    fun navyStyleBringsBackTheEarlierPalette() {
        AppTheme.setStyle(ctx, AppTheme.STYLE_NAVY)
        assertEquals(0xFF0B1220.toInt(), AppTheme.bg())
    }

    @Test
    fun controlRoomStyleIsStillAvailable() {
        AppTheme.setStyle(ctx, AppTheme.STYLE_CONTROL)
        assertEquals(0xFF0E1116.toInt(), AppTheme.bg())
    }

    @Test
    fun resetReturnsToTheJellyarrLook() {
        AppTheme.setStyle(ctx, AppTheme.STYLE_NAVY)
        AppTheme.setAccent(ctx, AppTheme.ACCENT_SIGNAL)
        AppTheme.resetAll(ctx)
        assertEquals(AppTheme.STYLE_JELLYARR, AppTheme.getStyle())
        assertEquals(AppTheme.ACCENT_BRAND, AppTheme.getAccentIndex())
    }

    @Test
    fun highContrastStrengthensMutedTextAndResetUndoesEverything() {
        val muted = AppTheme.textMuted()
        AppTheme.setHighContrast(ctx, true)
        assertTrue(AppTheme.contrast(AppTheme.textMuted(), AppTheme.card()) > AppTheme.contrast(muted, AppTheme.card()))
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SHARP)
        AppTheme.resetAll(ctx)
        assertFalse(AppTheme.isHighContrast())
        assertEquals(AppTheme.CORNERS_SOFT, AppTheme.getCorners())
        assertEquals(AppTheme.MODE_DARK, AppTheme.getMode(ctx))
    }

    @Test
    fun textOnEverySurfacePassesAa() {
        for (style in intArrayOf(AppTheme.STYLE_JELLYARR, AppTheme.STYLE_CONTROL, AppTheme.STYLE_NAVY))
        for (mode in intArrayOf(AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)) {
            AppTheme.setStyle(ctx, style)
            AppTheme.setMode(ctx, mode)
            for (surface in intArrayOf(AppTheme.bg(), AppTheme.card(), AppTheme.inner())) {
                assertTrue("muted on surface, mode $mode", AppTheme.contrast(AppTheme.textMuted(), surface) >= 4.5f)
                assertTrue("on-accent, mode $mode", AppTheme.contrast(AppTheme.onAccent(), AppTheme.accent()) >= 4.5f)
            }
        }
    }
}
