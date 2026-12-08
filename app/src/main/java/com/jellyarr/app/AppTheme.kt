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
 * The "control center" look (4.2.0): a deep navy ground, slightly lighter navy cards with a hairline, a sky-blue
 * accent and green / amber / red for state. Modes: System / Light / Dark (navy) / AMOLED (near-black navy).
 * Accent: 8 presets, or Material You "Dynamic" (wallpaper colours, Android 12+).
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

    @JvmField
    val ACCENT_NAMES = arrayOf("Sky", "Violet", "Emerald", "Amber", "Rose", "Orange", "Teal", "Indigo")
    private val ACCENT_DARK = intArrayOf(
        0xFF38BDF8.toInt(), 0xFFA78BFA.toInt(), 0xFF34D399.toInt(), 0xFFFBBF24.toInt(),
        0xFFFB7185.toInt(), 0xFFFB923C.toInt(), 0xFF2DD4BF.toInt(), 0xFF818CF8.toInt(),
    )
    private val ACCENT_LIGHT = intArrayOf(
        0xFF0369A1.toInt(), 0xFF6D28D9.toInt(), 0xFF047857.toInt(), 0xFFB45309.toInt(),
        0xFFBE123C.toInt(), 0xFFC2410C.toInt(), 0xFF0F766E.toInt(), 0xFF4338CA.toInt(),
    )

    private var mode = MODE_DARK
    private var accentIndex = 0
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
        accentIndex = sp.getInt(KEY_ACCENT, 0)
        if (accentIndex == ACCENT_DYNAMIC && !isDynamicAvailable()) accentIndex = 0
        if (accentIndex < ACCENT_DYNAMIC || accentIndex >= ACCENT_NAMES.size) accentIndex = 0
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
            accentIndex = 0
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

    /** Preview colour shown on the accent picker swatch for the current dark/light state. */
    @JvmStatic
    fun accentPreview(ctx: Context, index: Int): Int {
        if (index == ACCENT_DYNAMIC) {
            if (isDynamicAvailable()) {
                try { return Dyn.accentPreview(ctx, dark) } catch (_: Throwable) {}
            }
            return ACCENT_DARK[0]
        }
        return if (dark) ACCENT_DARK[index] else ACCENT_LIGHT[index]
    }

    // ---- palette ----

    private fun build(ctx: Context?) {
        val amoled = mode == MODE_AMOLED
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
            val idx = max(accentIndex, 0)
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
