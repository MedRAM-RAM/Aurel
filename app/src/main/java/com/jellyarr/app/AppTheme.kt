package com.jellyarr.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.res.ResourcesCompat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Single source of truth for every colour in the app (Material 3 style colour roles).
 *
 * Styles: "Jellyarr" (4.68.0, the default: the logo's deep indigo ground with a violet accent), "Control room"
 * (4.37.0: graphite ground, hairline cards, signal-amber accent) and "Navy" (the 4.2.0 control-center look). Modes: System / Light / Dark / AMOLED. Accent: 10 presets, or Material You
 * "Dynamic" (wallpaper colours, Android 12+). Corners (sharp / soft / round) and contrast are user choices too.
 *
 * Views bake colours when they are created, so a theme change recreates the activity (Settings > Appearance).
 */
object AppTheme {

    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2
    const val MODE_AMOLED = 3

    /** Accent index meaning "use the wallpaper colours" (Android 12+). */
    const val ACCENT_DYNAMIC = -1

    private const val PREFS = "fishbowl_settings"
    private const val KEY_MODE = "theme_mode"
    private const val KEY_ACCENT = "theme_accent"
    private const val KEY_STYLE = "theme_style"
    private const val KEY_CORNERS = "theme_corners"
    private const val KEY_CONTRAST = "theme_contrast"
    private const val KEY_NAV = "nav_style"

    /** Bottom bar: a floating rounded card, or a flat line along the bottom edge (the website's bar). */
    const val NAV_FLOATING = 0
    const val NAV_LINE = 1
    @JvmField val NAV_NAMES = arrayOf("Floating", "Line")

    const val STYLE_CONTROL = 0
    const val STYLE_NAVY = 1
    const val STYLE_JELLYARR = 2
    @JvmField val STYLE_NAMES = arrayOf("Control room", "Navy", "Jellyarr")

    const val CORNERS_SHARP = 0
    const val CORNERS_SOFT = 1
    const val CORNERS_ROUND = 2
    @JvmField val CORNER_NAMES = arrayOf("Sharp", "Soft", "Round")
    /** How much of the designed radius is drawn for each corner choice. */
    private val CORNER_SCALE = floatArrayOf(0.25f, 0.5f, 1f)

    /** The control-room signal amber (the default before 4.68.0). */
    const val ACCENT_SIGNAL = 8

    /** Accent used until the user picks one: the logo's violet. */
    const val ACCENT_BRAND = 9

    @JvmField
    val ACCENT_NAMES = arrayOf("Sky", "Violet", "Emerald", "Amber", "Rose", "Orange", "Teal", "Indigo", "Signal", "Jellyarr")
    private val ACCENT_DARK = intArrayOf(
        0xFF38BDF8.toInt(), 0xFFA78BFA.toInt(), 0xFF34D399.toInt(), 0xFFFBBF24.toInt(),
        0xFFFB7185.toInt(), 0xFFFB923C.toInt(), 0xFF2DD4BF.toInt(), 0xFF818CF8.toInt(), 0xFFF5B84B.toInt(),
        0xFF9D88FF.toInt(),
    )
    private val ACCENT_LIGHT = intArrayOf(
        0xFF0369A1.toInt(), 0xFF6D28D9.toInt(), 0xFF047857.toInt(), 0xFFB45309.toInt(),
        0xFFBE123C.toInt(), 0xFFC2410C.toInt(), 0xFF0F766E.toInt(), 0xFF4338CA.toInt(), 0xFF9A6200.toInt(),
        0xFF5B3FD6.toInt(),
    )

    private var mode = MODE_DARK
    private var accentIndex = ACCENT_BRAND
    private var style = STYLE_JELLYARR
    private var corners = CORNERS_SOFT
    private var highContrast = false
    private var dark = true
    private var initialized = false

    private var bg = 0; private var card = 0; private var inner = 0; private var outline = 0; private var outlineStrong = 0
    private var text = 0; private var textSecondary = 0; private var textMuted = 0
    private var accent = 0; private var onAccent = 0; private var accentContainer = 0; private var onAccentContainer = 0
    private var success = 0; private var warning = 0; private var danger = 0

    // ---- lifecycle ----

    /** Reads the saved choice and rebuilds the palette. Cheap; safe to call from every activity. */
    @JvmStatic
    @Synchronized
    fun init(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mode = sp.getInt(KEY_MODE, MODE_DARK).let { if (it < MODE_SYSTEM || it > MODE_AMOLED) MODE_DARK else it }
        accentIndex = sp.getInt(KEY_ACCENT, ACCENT_BRAND)
        if (accentIndex == ACCENT_DYNAMIC && !isDynamicAvailable()) accentIndex = ACCENT_BRAND
        if (accentIndex < ACCENT_DYNAMIC || accentIndex >= ACCENT_NAMES.size) accentIndex = ACCENT_BRAND
        style = sp.getInt(KEY_STYLE, STYLE_JELLYARR).let { if (it in STYLE_CONTROL..STYLE_JELLYARR) it else STYLE_JELLYARR }
        corners = sp.getInt(KEY_CORNERS, CORNERS_SOFT).coerceIn(CORNERS_SHARP, CORNERS_ROUND)
        highContrast = sp.getBoolean(KEY_CONTRAST, false)
        dark = when (mode) {
            MODE_LIGHT -> false
            // Application resources carry the real system setting; an Activity may already hold an AppCompat override.
            MODE_SYSTEM -> (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            else -> true
        }
        build(ctx)
        initialized = true
    }

    private fun ensure() {
        if (!initialized) {
            mode = MODE_DARK
            accentIndex = ACCENT_BRAND
            style = STYLE_JELLYARR
            dark = true
            build(null)
            initialized = true
        }
    }

    /** Applies the matching AppCompat night mode. Call before super.onCreate(). */
    @JvmStatic
    fun applyNightMode() {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                MODE_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                MODE_SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            },
        )
    }

    @JvmStatic fun isDynamicAvailable(): Boolean = Build.VERSION.SDK_INT >= 31

    @JvmStatic fun getMode(@Suppress("UNUSED_PARAMETER") ctx: Context?): Int { ensure(); return mode }

    @JvmStatic fun getAccentIndex(): Int { ensure(); return accentIndex }

    @JvmStatic
    fun setMode(ctx: Context, newMode: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_MODE, newMode).apply()
        init(ctx)
    }

    @JvmStatic
    fun setAccent(ctx: Context, newAccent: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_ACCENT, newAccent).apply()
        init(ctx)
    }

    @JvmStatic fun getStyle(): Int { ensure(); return style }
    @JvmStatic fun getCorners(): Int { ensure(); return corners }
    @JvmStatic fun isHighContrast(): Boolean { ensure(); return highContrast }

    /** Multiplier for designed corner radii (pills and circles are never scaled). */
    @JvmStatic fun cornerScale(): Float { ensure(); return CORNER_SCALE[corners] }

    /** [designedDp] scaled for the chosen corners, in dp. */
    @JvmStatic fun radius(designedDp: Float): Float = designedDp * cornerScale()

    @JvmStatic
    fun setStyle(ctx: Context, v: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_STYLE, v).apply()
        init(ctx)
    }

    @JvmStatic
    fun setCorners(ctx: Context, v: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_CORNERS, v).apply()
        init(ctx)
    }

    @JvmStatic
    fun getNavStyle(ctx: Context): Int =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_NAV, NAV_FLOATING)
            .let { if (it == NAV_LINE) NAV_LINE else NAV_FLOATING }

    @JvmStatic
    fun setNavStyle(ctx: Context, v: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_NAV, v).apply()
    }

    @JvmStatic
    fun setHighContrast(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONTRAST, on).apply()
        init(ctx)
    }

    /** Back to the shipped look: Jellyarr style, dark, brand accent, soft corners, normal contrast. */
    @JvmStatic
    fun resetAll(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MODE, MODE_DARK).putInt(KEY_ACCENT, ACCENT_BRAND).putInt(KEY_STYLE, STYLE_JELLYARR)
            .putInt(KEY_CORNERS, CORNERS_SOFT).putBoolean(KEY_CONTRAST, false).putInt(KEY_NAV, NAV_FLOATING).apply()
        init(ctx)
    }

    /** Preview colour shown on the accent picker swatch for the current dark/light state. */
    @JvmStatic
    fun accentPreview(ctx: Context, index: Int): Int {
        if (index == ACCENT_DYNAMIC) {
            if (isDynamicAvailable()) {
                try { return Dyn.accentPreview(ctx, dark) } catch (_: Throwable) {}
            }
            return ACCENT_DARK[ACCENT_BRAND]
        }
        return if (dark) ACCENT_DARK[index] else ACCENT_LIGHT[index]
    }

    // ---- palette ----

    private fun build(ctx: Context?) {
        val amoled = mode == MODE_AMOLED
        when (style) {
            STYLE_NAVY -> navy(amoled)
            STYLE_CONTROL -> control(amoled)
            else -> brand(amoled)
        }
        if (highContrast) {
            textSecondary = mix(textSecondary, text, 0.55f)
            textMuted = mix(textMuted, text, 0.45f)
            outline = outlineStrong
            outlineStrong = mix(outlineStrong, text, 0.35f)
        }
        var usedDynamic = false
        if (accentIndex == ACCENT_DYNAMIC && ctx != null && isDynamicAvailable()) {
            try {
                val d = Dyn.palette(ctx, dark, amoled)
                bg = d[0]; card = d[1]; inner = d[2]; outline = d[3]; outlineStrong = d[4]
                text = d[5]; textSecondary = d[6]; textMuted = d[7]
                accent = d[8]; accentContainer = d[9]; onAccentContainer = d[10]
                usedDynamic = true
            } catch (_: Throwable) {
                usedDynamic = false
            }
        }
        if (!usedDynamic) {
            val idx = if (accentIndex < 0) ACCENT_BRAND else accentIndex
            accent = if (dark) ACCENT_DARK[idx] else ACCENT_LIGHT[idx]
            if (dark) {
                accentContainer = mix(card, accent, 0.20f)
                onAccentContainer = mix(accent, 0xFFFFFFFF.toInt(), 0.45f)
            } else {
                accentContainer = mix(0xFFFFFFFF.toInt(), accent, 0.14f)
                onAccentContainer = mix(accent, 0xFF000000.toInt(), 0.40f)
            }
        }
        onAccent = contrastOn(accent)
    }

    /** Graphite ground, hairline cards, neutral greys: the control-room look. */
    private fun control(amoled: Boolean) {
        if (dark) {
            bg = if (amoled) 0xFF000000.toInt() else 0xFF0E1116.toInt()
            card = if (amoled) 0xFF0B0E12.toInt() else 0xFF161B22.toInt()
            inner = if (amoled) 0xFF14181E.toInt() else 0xFF1E242C.toInt()
            outline = if (amoled) 0xFF1F252D.toInt() else 0xFF29313B.toInt()
            outlineStrong = 0xFF3D4753.toInt()
            text = 0xFFE6EDF3.toInt()
            textSecondary = 0xFFBAC4CE.toInt()
            textMuted = 0xFF9AA7B5.toInt()
            success = 0xFF3FB950.toInt()
            warning = 0xFFE3B341.toInt()
            danger = 0xFFF85149.toInt()
        } else {
            bg = 0xFFF5F6F8.toInt()
            card = 0xFFFFFFFF.toInt()
            inner = 0xFFEEF0F3.toInt()
            outline = 0xFFD8DDE3.toInt()
            outlineStrong = 0xFFB4BCC6.toInt()
            text = 0xFF1A1F24.toInt()
            textSecondary = 0xFF3F4650.toInt()
            textMuted = 0xFF5A6370.toInt()
            success = 0xFF1A7F37.toInt()
            warning = 0xFF9A6200.toInt()
            danger = 0xFFCF222E.toInt()
        }
    }

    /** The logo's colours: deep indigo ground, indigo-tinted cards and lines (the default since 4.68.0). */
    private fun brand(amoled: Boolean) {
        if (dark) {
            bg = if (amoled) 0xFF000000.toInt() else 0xFF0A0C20.toInt()
            card = if (amoled) 0xFF0A0C20.toInt() else 0xFF12142E.toInt()
            inner = if (amoled) 0xFF12142E.toInt() else 0xFF1A1D40.toInt()
            outline = if (amoled) 0xFF1A1D40.toInt() else 0xFF262A57.toInt()
            outlineStrong = 0xFF3B4180.toInt()
            text = 0xFFE8EAFB.toInt()
            textSecondary = 0xFFBDC1E6.toInt()
            textMuted = 0xFF9CA1CF.toInt()
            success = 0xFF34D399.toInt()
            warning = 0xFFFBBF24.toInt()
            danger = 0xFFF87171.toInt()
        } else {
            bg = 0xFFF4F5FD.toInt()
            card = 0xFFFFFFFF.toInt()
            inner = 0xFFECEEFB.toInt()
            outline = 0xFFDADDF3.toInt()
            outlineStrong = 0xFFB7BCE3.toInt()
            text = 0xFF0B0D24.toInt()
            textSecondary = 0xFF34386B.toInt()
            textMuted = 0xFF565B8C.toInt()
            success = 0xFF047857.toInt()
            warning = 0xFFB45309.toInt()
            danger = 0xFFDC2626.toInt()
        }
    }

    /** The 4.2.0 navy control-center look. */
    private fun navy(amoled: Boolean) {
        if (dark) {
            bg = if (amoled) 0xFF04070D.toInt() else 0xFF0B1220.toInt()
            card = if (amoled) 0xFF0B1220.toInt() else 0xFF131C2E.toInt()
            inner = if (amoled) 0xFF131C2E.toInt() else 0xFF1A2540.toInt()
            outline = if (amoled) 0xFF1A2540.toInt() else 0xFF22304A.toInt()
            outlineStrong = 0xFF33456A.toInt()
            text = 0xFFE6EDF7.toInt()
            textSecondary = 0xFFB4C1D6.toInt()
            textMuted = 0xFF94A5C0.toInt()
            success = 0xFF34D399.toInt()
            warning = 0xFFFBBF24.toInt()
            danger = 0xFFF87171.toInt()
        } else {
            bg = 0xFFF3F6FB.toInt()
            card = 0xFFFFFFFF.toInt()
            inner = 0xFFEAF0F8.toInt()
            outline = 0xFFD9E2EE.toInt()
            outlineStrong = 0xFFB8C6DA.toInt()
            text = 0xFF0B1220.toInt()
            textSecondary = 0xFF33415A.toInt()
            textMuted = 0xFF56647D.toInt()
            success = 0xFF047857.toInt()
            warning = 0xFFB45309.toInt()
            danger = 0xFFDC2626.toInt()
        }
    }

    /** Wallpaper-derived colours via the Android 12 system palette resources. */
    private object Dyn {
        fun c(ctx: Context, id: Int): Int = ResourcesCompat.getColor(ctx.resources, id, ctx.theme)

        fun accentPreview(ctx: Context, dark: Boolean): Int =
            if (dark) c(ctx, android.R.color.system_accent1_200) else c(ctx, android.R.color.system_accent1_600)

        fun palette(ctx: Context, dark: Boolean, amoled: Boolean): IntArray {
            val o = IntArray(11)
            if (dark) {
                val n900 = c(ctx, android.R.color.system_neutral1_900)
                val n800 = c(ctx, android.R.color.system_neutral1_800)
                o[0] = if (amoled) 0xFF000000.toInt() else n900
                o[1] = if (amoled) mix(0xFF000000.toInt(), n900, 0.7f) else mix(n900, n800, 0.5f)
                o[2] = if (amoled) n900 else n800
                o[3] = c(ctx, android.R.color.system_neutral1_700)
                o[4] = c(ctx, android.R.color.system_neutral2_600)
                o[5] = c(ctx, android.R.color.system_neutral1_100)
                o[6] = c(ctx, android.R.color.system_neutral2_200)
                o[7] = c(ctx, android.R.color.system_neutral2_400)
                o[8] = c(ctx, android.R.color.system_accent1_200)
                o[9] = c(ctx, android.R.color.system_accent1_700)
                o[10] = c(ctx, android.R.color.system_accent1_100)
            } else {
                o[0] = c(ctx, android.R.color.system_neutral1_10)
                o[1] = c(ctx, android.R.color.system_neutral1_0)
                o[2] = c(ctx, android.R.color.system_neutral1_50)
                o[3] = c(ctx, android.R.color.system_neutral1_200)
                o[4] = c(ctx, android.R.color.system_neutral2_300)
                o[5] = c(ctx, android.R.color.system_neutral1_900)
                o[6] = c(ctx, android.R.color.system_neutral2_700)
                o[7] = c(ctx, android.R.color.system_neutral2_500)
                o[8] = c(ctx, android.R.color.system_accent1_600)
                o[9] = c(ctx, android.R.color.system_accent1_100)
                o[10] = c(ctx, android.R.color.system_accent1_900)
            }
            return o
        }
    }

    // ---- colour math (pure) ----

    @JvmStatic
    fun mix(from: Int, to: Int, t: Float): Int {
        val a = (alpha(from) + (alpha(to) - alpha(from)) * t).toInt()
        val r = (red(from) + (red(to) - red(from)) * t).toInt()
        val g = (green(from) + (green(to) - green(from)) * t).toInt()
        val b = (blue(from) + (blue(to) - blue(from)) * t).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    @JvmStatic fun withAlpha(color: Int, alpha: Int): Int = (alpha shl 24) or (color and 0x00FFFFFF)

    @JvmStatic
    fun luminance(color: Int): Float = 0.2126f * lin(red(color)) + 0.7152f * lin(green(color)) + 0.0722f * lin(blue(color))

    @JvmStatic
    fun contrast(a: Int, b: Int): Float {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    /** Readable foreground (near-black or white) for text/icons drawn on [background]. */
    @JvmStatic
    fun contrastOn(background: Int): Int {
        val darkInk = 0xFF0B1220.toInt()
        val lightInk = 0xFFFFFFFF.toInt()
        return if (contrast(background, darkInk) >= contrast(background, lightInk)) darkInk else lightInk
    }

    private fun lin(c8: Int): Float {
        val c = c8 / 255f
        return if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    private fun alpha(c: Int) = (c ushr 24) and 0xFF
    private fun red(c: Int) = (c shr 16) and 0xFF
    private fun green(c: Int) = (c shr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF

    // ---- role getters ----

    @JvmStatic fun isDark(): Boolean { ensure(); return dark }
    @JvmStatic fun bg(): Int { ensure(); return bg }
    @JvmStatic fun card(): Int { ensure(); return card }
    @JvmStatic fun inner(): Int { ensure(); return inner }
    @JvmStatic fun outline(): Int { ensure(); return outline }
    @JvmStatic fun outlineStrong(): Int { ensure(); return outlineStrong }
    @JvmStatic fun text(): Int { ensure(); return text }
    @JvmStatic fun textSecondary(): Int { ensure(); return textSecondary }
    @JvmStatic fun textMuted(): Int { ensure(); return textMuted }
    @JvmStatic fun accent(): Int { ensure(); return accent }
    @JvmStatic fun onAccent(): Int { ensure(); return onAccent }
    @JvmStatic fun accentContainer(): Int { ensure(); return accentContainer }
    @JvmStatic fun onAccentContainer(): Int { ensure(); return onAccentContainer }
    @JvmStatic fun success(): Int { ensure(); return success }
    @JvmStatic fun warning(): Int { ensure(); return warning }
    @JvmStatic fun danger(): Int { ensure(); return danger }

    /** Soft tinted fills used behind status text (error / success / warning banners and badges). */
    @JvmStatic fun dangerContainer(): Int = mix(card(), danger(), if (dark) 0.18f else 0.12f)
    @JvmStatic fun successContainer(): Int = mix(card(), success(), if (dark) 0.18f else 0.12f)
    @JvmStatic fun warningContainer(): Int = mix(card(), warning(), if (dark) 0.18f else 0.12f)

    /** Text/icon colour for content drawn on a [danger] fill. */
    @JvmStatic fun onDanger(): Int = contrastOn(danger())
}
