package com.medram.aurelserver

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
        // The logo's deep indigo.
        assertEquals(235f, AppTheme.hue(AppTheme.bg()), 3f)
        assertTrue(AppTheme.luminance(AppTheme.bg()) < 0.01f)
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
    fun groundFollowsTheAccentSoNoVioletIsLeft() {
        AppTheme.setAccent(ctx, 3) // amber
        for (c in intArrayOf(AppTheme.bg(), AppTheme.card(), AppTheme.inner(), AppTheme.outline(), AppTheme.outlineStrong())) {
            assertEquals(AppTheme.hue(AppTheme.accent()), AppTheme.hue(c), 6f)
        }
        AppTheme.setStyle(ctx, AppTheme.STYLE_TONAL)
        assertEquals(AppTheme.hue(AppTheme.accent()), AppTheme.hue(AppTheme.card()), 6f)
    }

    @Test
    fun stylesDiffer() {
        val cards = intArrayOf(AppTheme.STYLE_CONTROL, AppTheme.STYLE_TONAL, AppTheme.STYLE_JELLYARR).map {
            AppTheme.setStyle(ctx, it)
            Triple(AppTheme.bg(), AppTheme.card(), AppTheme.outline())
        }
        assertEquals(3, cards.toSet().size)
        // Tonal: the border is close to the card; Aurel Server: clearly drawn.
        AppTheme.setStyle(ctx, AppTheme.STYLE_TONAL)
        val tonal = AppTheme.contrast(AppTheme.outline(), AppTheme.card())
        AppTheme.setStyle(ctx, AppTheme.STYLE_JELLYARR)
        assertTrue(AppTheme.contrast(AppTheme.outline(), AppTheme.card()) > tonal)
    }

    @Test
    fun amoledIsPureBlackInEveryStyle() {
        AppTheme.setMode(ctx, AppTheme.MODE_AMOLED)
        for (style in intArrayOf(AppTheme.STYLE_JELLYARR, AppTheme.STYLE_CONTROL, AppTheme.STYLE_TONAL)) {
            AppTheme.setStyle(ctx, style)
            assertEquals(0xFF000000.toInt(), AppTheme.bg())
            assertEquals(0xFF000000.toInt(), AppTheme.card())
        }
    }

    @Test
    fun stylePreviewLeavesTheCurrentPaletteAlone() {
        val bg = AppTheme.bg()
        val preview = AppTheme.stylePreview(ctx, AppTheme.STYLE_CONTROL)
        assertEquals(0xFF0E1116.toInt(), preview[0])
        assertEquals(bg, AppTheme.bg())
    }

    @Test
    fun controlRoomStyleIsStillAvailable() {
        AppTheme.setStyle(ctx, AppTheme.STYLE_CONTROL)
        assertEquals(0xFF0E1116.toInt(), AppTheme.bg())
    }

    @Test
    fun resetReturnsToTheJellyarrLook() {
        AppTheme.setStyle(ctx, AppTheme.STYLE_TONAL)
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
        for (style in intArrayOf(AppTheme.STYLE_JELLYARR, AppTheme.STYLE_CONTROL, AppTheme.STYLE_TONAL))
        for (mode in intArrayOf(AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED))
        for (accent in AppTheme.ACCENT_NAMES.indices) {
            AppTheme.setStyle(ctx, style)
            AppTheme.setMode(ctx, mode)
            AppTheme.setAccent(ctx, accent)
            for (surface in intArrayOf(AppTheme.bg(), AppTheme.card(), AppTheme.inner())) {
                assertTrue("muted on surface, style $style mode $mode accent $accent", AppTheme.contrast(AppTheme.textMuted(), surface) >= 4.5f)
                assertTrue("on-accent, mode $mode", AppTheme.contrast(AppTheme.onAccent(), AppTheme.accent()) >= 4.5f)
            }
        }
    }
}
