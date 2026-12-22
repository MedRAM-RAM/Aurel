package com.medram.aurelserver

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppThemeAppearanceTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs().edit().clear().commit()
        AppTheme.init(ctx)
    }

    private fun prefs() = ctx.getSharedPreferences("fishbowl_settings", Context.MODE_PRIVATE)

    private val grounds = intArrayOf(AppTheme.GROUND_PLUM, AppTheme.GROUND_ACCENT, AppTheme.GROUND_NEUTRAL)
    private val modes = intArrayOf(AppTheme.MODE_LIGHT, AppTheme.MODE_DARK, AppTheme.MODE_AMOLED)
    private val surfaces = intArrayOf(AppTheme.SURFACE_FILLED, AppTheme.SURFACE_OPEN, AppTheme.SURFACE_OUTLINED)
    private val sections = intArrayOf(AppTheme.MOVIES, AppTheme.SERIES, AppTheme.DOWNLOADS, AppTheme.SEARCH, AppTheme.LIBRARY, AppTheme.APPS)

    @Test
    fun freshInstallGetsTheFirstLook() {
        assertEquals(0, AppTheme.getLook(ctx))
        assertEquals(AppTheme.ACCENT_GOLD, AppTheme.getAccentIndex())
        assertEquals(AppTheme.CORNERS_ROUND, AppTheme.getCorners())
        assertEquals(AppTheme.NAV_FLOATING, AppTheme.getNavStyle(ctx))
        assertTrue(AppTheme.isDark())
        assertEquals(16f, AppTheme.radius(16f), 0f)
    }

    @Test
    fun anAccentChosenBeforeIsKept() {
        AppTheme.setAccent(ctx, 0)
        AppTheme.init(ctx)
        assertEquals(0, AppTheme.getAccentIndex())
        assertEquals(-1, AppTheme.getLook(ctx))
    }

    @Test
    fun everyLookSetsAllItsChoicesAndIsRecognised() {
        for (i in AppTheme.LOOKS.indices) {
            AppTheme.setLook(ctx, i)
            assertEquals(AppTheme.LOOKS[i].name, i, AppTheme.getLook(ctx))
            assertEquals(AppTheme.LOOKS[i].nav, AppTheme.getNavStyle(ctx))
        }
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SOFT)
        assertEquals("a changed look is the user's own", -1, AppTheme.getLook(ctx))
    }

    @Test
    fun noTwoLooksDrawTheSame() {
        val seen = AppTheme.LOOKS.indices.map { i ->
            AppTheme.setLook(ctx, i)
            listOf(AppTheme.bg(), AppTheme.cardFill(), AppTheme.cardStroke(), AppTheme.fill(), AppTheme.section(AppTheme.MOVIES))
        }
        assertEquals(seen.size, seen.toSet().size)
    }

    @Test
    fun cornerChoiceScalesRadii() {
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SHARP)
        assertEquals(4f, AppTheme.radius(16f), 0f)
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SOFT)
        assertEquals(8f, AppTheme.radius(16f), 0f)
    }

    @Test
    fun theAccentGroundTakesTheAccentsHueAndTheNeutralOneHasNone() {
        AppTheme.setAccent(ctx, 3) // amber
        AppTheme.setGround(ctx, AppTheme.GROUND_ACCENT)
        for (c in intArrayOf(AppTheme.bg(), AppTheme.card(), AppTheme.inner(), AppTheme.outline(), AppTheme.outlineStrong())) {
            assertEquals(AppTheme.hue(AppTheme.accent()), AppTheme.hue(c), 8f)
        }
        val tinted = AppTheme.card()
        AppTheme.setGround(ctx, AppTheme.GROUND_NEUTRAL)
        assertNotEquals(tinted, AppTheme.card())
        val c = AppTheme.card()
        val channels = listOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
        assertTrue("graphite, not a colour: $channels", channels.max() - channels.min() <= 16)
    }

    @Test
    fun cardsAreFilledOpenOrOutlined() {
        AppTheme.setSurface(ctx, AppTheme.SURFACE_OPEN)
        assertEquals(0, AppTheme.cardFill())
        assertEquals(0, AppTheme.cardStroke())
        AppTheme.setSurface(ctx, AppTheme.SURFACE_OUTLINED)
        assertNotEquals(0, AppTheme.cardStroke())
        AppTheme.setSurface(ctx, AppTheme.SURFACE_FILLED)
        assertEquals(AppTheme.card(), AppTheme.cardFill())
    }

    @Test
    fun oneColourIconsAllUseTheSameColour() {
        AppTheme.setIcons(ctx, AppTheme.ICONS_SECTION)
        assertEquals(sections.size, sections.map { AppTheme.section(it) }.toSet().size)
        AppTheme.setIcons(ctx, AppTheme.ICONS_ONE)
        assertEquals(1, sections.map { AppTheme.section(it) }.toSet().size)
    }

    @Test
    fun amoledIsPureBlackOnEveryGround() {
        AppTheme.setMode(ctx, AppTheme.MODE_AMOLED)
        for (g in grounds) {
            AppTheme.setGround(ctx, g)
            assertEquals(0xFF000000.toInt(), AppTheme.bg())
            assertEquals(0xFF000000.toInt(), AppTheme.card())
        }
    }

    @Test
    fun aPictureOfALookLeavesTheCurrentPaletteAlone() {
        val before = listOf(AppTheme.bg(), AppTheme.card(), AppTheme.fill(), AppTheme.getAccentIndex(), AppTheme.getSurface())
        val dark = AppTheme.isDark()
        for (i in AppTheme.LOOKS.indices) AppTheme.lookPreview(ctx, i)
        assertEquals(before, listOf(AppTheme.bg(), AppTheme.card(), AppTheme.fill(), AppTheme.getAccentIndex(), AppTheme.getSurface()))
        assertEquals(dark, AppTheme.isDark())
        assertNotEquals(AppTheme.bg(), AppTheme.lookPreview(ctx, 1).bg)
    }

    @Test
    fun resetReturnsToTheFirstLookWithNormalContrast() {
        AppTheme.setLook(ctx, 5)
        AppTheme.setHighContrast(ctx, true)
        AppTheme.setCorners(ctx, AppTheme.CORNERS_SHARP)
        AppTheme.resetAll(ctx)
        assertEquals(0, AppTheme.getLook(ctx))
        assertFalse(AppTheme.isHighContrast())
    }

    @Test
    fun highContrastStrengthensMutedText() {
        val muted = AppTheme.textMuted()
        AppTheme.setHighContrast(ctx, true)
        assertTrue(AppTheme.contrast(AppTheme.textMuted(), AppTheme.card()) > AppTheme.contrast(muted, AppTheme.card()))
    }

    /** Every combination a user can put together stays readable (WCAG AA: 4.5 for text, 3 for icons). */
    @Test
    fun everyMixIsReadable() {
        for (ground in grounds) for (mode in modes) for (accent in AppTheme.ACCENT_NAMES.indices) for (surface in surfaces) {
            prefs().edit().putInt("theme_ground", ground).putInt("theme_mode", mode).putInt("theme_accent", accent)
                .putInt("theme_surface", surface).commit()
            AppTheme.init(ctx)
            val mix = "ground $ground mode $mode accent ${AppTheme.ACCENT_NAMES[accent]} surface $surface"
            for (on in intArrayOf(AppTheme.bg(), AppTheme.card(), AppTheme.inner())) {
                assertTrue("text, $mix", AppTheme.contrast(AppTheme.text(), on) >= 4.5f)
                assertTrue("second text, $mix", AppTheme.contrast(AppTheme.textSecondary(), on) >= 4.5f)
                assertTrue("muted, $mix: ${AppTheme.contrast(AppTheme.textMuted(), on)}", AppTheme.contrast(AppTheme.textMuted(), on) >= 4.5f)
                assertTrue("accent as text, $mix: ${AppTheme.contrast(AppTheme.accent(), on)}", AppTheme.contrast(AppTheme.accent(), on) >= 4.5f)
                for (s in sections) assertTrue("section $s icon, $mix: ${AppTheme.contrast(AppTheme.section(s), on)}",
                    AppTheme.contrast(AppTheme.section(s), on) >= 3f)
            }
            assertTrue("on accent, $mix", AppTheme.contrast(AppTheme.onAccent(), AppTheme.accent()) >= 4.5f)
            assertTrue("on fill, $mix: ${AppTheme.contrast(AppTheme.onFill(), AppTheme.fill())}", AppTheme.contrast(AppTheme.onFill(), AppTheme.fill()) >= 4.5f)
            assertTrue("on accent container, $mix", AppTheme.contrast(AppTheme.onAccentContainer(), AppTheme.accentContainer()) >= 4.5f)
            for (c in intArrayOf(AppTheme.success(), AppTheme.warning(), AppTheme.danger())) {
                assertTrue("state colour, $mix: ${AppTheme.contrast(c, AppTheme.card())}", AppTheme.contrast(c, AppTheme.card()) >= 4.5f)
            }
        }
    }
}
