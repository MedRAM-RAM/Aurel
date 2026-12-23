package com.medram.aurelserver

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.res.ResourcesCompat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Single source of truth for every colour and shape in the app (Material 3 style colour roles).
 *
 * The look is made of independent choices, and [LOOKS] are ready-made sets of them:
 *  - mode: System / Light / Dark / AMOLED (black background and cards);
 *  - accent: the colour of the lit sign on Home, of the main button and of what is selected ([ACCENT_NAMES], or
 *    Material You "Dynamic" on Android 12+);
 *  - surface: cards filled, open (no card, only space and hairlines) or outlined;
 *  - ground: the plum ground, one tinted with the accent's hue, or neutral graphite;
 *  - icons: one fixed colour per section (movies, series, downloads...) or a single colour;
 *  - corners and contrast.
 *
 * Views bake colours when they are created, so every theme change rebuilds the activity behind a cross-fade
 * ([ThemeSwitch]); recolouring views in place missed blended colours and screens that were not on screen.
 */
object AppTheme {

    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2
    const val MODE_AMOLED = 3
    @JvmField val MODE_NAMES = arrayOf("System", "Light", "Dark", "Black")

    /** Accent index meaning "use the wallpaper colours" (Android 12+). */
    const val ACCENT_DYNAMIC = -1

    private const val PREFS = "fishbowl_settings"
    private const val KEY_MODE = "theme_mode"
    private const val KEY_ACCENT = "theme_accent"
    /** The one style choice up to 5.1.73 (0 control room, 1 tonal, 2 Aurel); only read, to carry it over. */
    private const val KEY_OLD_STYLE = "theme_style"
    private const val KEY_SURFACE = "theme_surface"
    private const val KEY_GROUND = "theme_ground"
    private const val KEY_ICONS = "theme_icons"
    private const val KEY_CORNERS = "theme_corners"
    private const val KEY_CONTRAST = "theme_contrast"
    private const val KEY_NAV = "nav_style"
    private const val KEY_MENU = "menu_style"

    /** Bottom bar: a floating card, a flat line along the bottom edge (the website's bar), or a compact island. */
    const val NAV_FLOATING = 0
    const val NAV_LINE = 1
    const val NAV_ISLAND = 2
    @JvmField val NAV_NAMES = arrayOf("Floating", "Line", "Island")

    /** The services menu behind the bar's Menu item: icons on an arc, icons in rows, a grid with names, a list with names and states. */
    const val MENU_ARC = 0
    const val MENU_ROW = 1
    const val MENU_GRID = 2
    const val MENU_LIST = 3
    @JvmField val MENU_NAMES = arrayOf("Arc", "Row", "Grid", "List")

    const val SURFACE_FILLED = 0
    const val SURFACE_OPEN = 1
    const val SURFACE_OUTLINED = 2
    @JvmField val SURFACE_NAMES = arrayOf("Filled", "No cards", "Outlined")

    const val GROUND_PLUM = 0
    const val GROUND_ACCENT = 1
    const val GROUND_NEUTRAL = 2
    @JvmField val GROUND_NAMES = arrayOf("Plum", "Accent", "Neutral")

    const val ICONS_SECTION = 0
    const val ICONS_ONE = 1
    @JvmField val ICON_NAMES = arrayOf("By section", "One colour")

    const val CORNERS_SHARP = 0
    const val CORNERS_SOFT = 1
    const val CORNERS_ROUND = 2
    @JvmField val CORNER_NAMES = arrayOf("Sharp", "Soft", "Round")
    /** How much of the designed radius is drawn for each corner choice. */
    private val CORNER_SCALE = floatArrayOf(0.25f, 0.5f, 1f)

    /** The sections with a colour of their own: the same one on Home, in lists and in Settings. */
    const val MOVIES = 0
    const val SERIES = 1
    const val DOWNLOADS = 2
    const val SEARCH = 3
    const val LIBRARY = 4
    const val APPS = 5
    private val SECTION_DARK = intArrayOf(
        0xFF8DB4FF.toInt(), 0xFFFF9DC4.toInt(), 0xFFFFB27A.toInt(), 0xFF7FD8C0.toInt(), 0xFFB9A6FF.toInt(), 0xFF86D3EE.toInt())
    private val SECTION_LIGHT = intArrayOf(
        0xFF1F5FC4.toInt(), 0xFFA92C68.toInt(), 0xFF9C4D00.toInt(), 0xFF08705F.toInt(), 0xFF5639CF.toInt(), 0xFF0A6786.toInt())

    /** The gold of the lit sign: the accent until the user picks one. */
    const val ACCENT_GOLD = 8
    /** The logo's violet (the default accent of 4.68 - 5.1.73). */
    const val ACCENT_VIOLET = 9

    /** Saved by index: only ever add at the end. */
    @JvmField
    val ACCENT_NAMES = arrayOf(
        "Sky", "Lavender", "Emerald", "Amber", "Rose", "Orange", "Teal", "Indigo", "Gold", "Violet", "Lime", "Pink", "Silver")
    private val ACCENT_DARK = intArrayOf(
        0xFF38BDF8.toInt(), 0xFFA78BFA.toInt(), 0xFF34D399.toInt(), 0xFFFBBF24.toInt(),
        0xFFFB7185.toInt(), 0xFFFB923C.toInt(), 0xFF2DD4BF.toInt(), 0xFF818CF8.toInt(), 0xFFF5C04A.toInt(),
        0xFFA48FFF.toInt(), 0xFFC3DC5A.toInt(), 0xFFFF8AD1.toInt(), 0xFFE8E3F0.toInt(),
    )
    private val ACCENT_LIGHT = intArrayOf(
        0xFF0369A1.toInt(), 0xFF6D28D9.toInt(), 0xFF047857.toInt(), 0xFFB45309.toInt(),
        0xFFBE123C.toInt(), 0xFFC2410C.toInt(), 0xFF0F766E.toInt(), 0xFF4338CA.toInt(), 0xFF855800.toInt(),
        0xFF5639CF.toInt(), 0xFF4D6600.toInt(), 0xFFA8237F.toInt(), 0xFF3A3450.toInt(),
    )
    /** The picker's order; the two left out look like Violet and Gold and are only shown to those who chose them. */
    private val ACCENT_ORDER = intArrayOf(8, 9, 7, 0, 6, 2, 10, 5, 4, 11, 12)

    /** Accents to offer, in the picker's order. */
    @JvmStatic
    fun accentChoices(): List<Int> {
        ensure()
        val list = ArrayList<Int>()
        if (isDynamicAvailable()) list.add(ACCENT_DYNAMIC)
        list.addAll(ACCENT_ORDER.toList())
        if (accentIndex !in list) list.add(accentIndex)
        return list
    }

    /** A ready-made set of choices. */
    class Look(
        @JvmField val name: String, @JvmField val hint: String, val mode: Int, val accent: Int, val surface: Int, val ground: Int,
        val icons: Int, val corners: Int, val nav: Int,
    )

    @JvmField
    val LOOKS = arrayOf(
        Look("Aurel", "Plum ground, gold sign, a colour for every section",
            MODE_DARK, ACCENT_GOLD, SURFACE_FILLED, GROUND_PLUM, ICONS_SECTION, CORNERS_ROUND, NAV_FLOATING),
        Look("Daylight", "Light and calm, violet buttons",
            MODE_LIGHT, ACCENT_VIOLET, SURFACE_FILLED, GROUND_PLUM, ICONS_SECTION, CORNERS_ROUND, NAV_LINE),
        Look("Violet", "The logo's colours on a dark ground",
            MODE_DARK, ACCENT_VIOLET, SURFACE_FILLED, GROUND_PLUM, ICONS_SECTION, CORNERS_ROUND, NAV_FLOATING),
        Look("Lit sign", "No cards, one gold colour",
            MODE_DARK, ACCENT_GOLD, SURFACE_OPEN, GROUND_PLUM, ICONS_ONE, CORNERS_ROUND, NAV_ISLAND),
        Look("Black", "Pure black for OLED screens, thin outlines",
            MODE_AMOLED, ACCENT_GOLD, SURFACE_OUTLINED, GROUND_PLUM, ICONS_SECTION, CORNERS_ROUND, NAV_FLOATING),
        Look("Control room", "Neutral graphite, sharp corners",
            MODE_DARK, 0, SURFACE_OUTLINED, GROUND_NEUTRAL, ICONS_ONE, CORNERS_SHARP, NAV_LINE),
    )

    private var mode = MODE_DARK
    private var accentIndex = ACCENT_GOLD
    private var surface = SURFACE_FILLED
    private var ground = GROUND_PLUM
    private var icons = ICONS_SECTION
    private var corners = CORNERS_ROUND
    private var highContrast = false
    private var dark = true
    private var initialized = false

    private var bg = 0; private var card = 0; private var inner = 0; private var outline = 0; private var outlineStrong = 0
    private var text = 0; private var textSecondary = 0; private var textMuted = 0
    private var accent = 0; private var onAccent = 0; private var accentContainer = 0; private var onAccentContainer = 0
    private var fill = 0; private var onFill = 0
    private var success = 0; private var warning = 0; private var danger = 0

    // ---- lifecycle ----

    /** Reads the saved choice and rebuilds the palette. Cheap; safe to call from every activity. */
    @JvmStatic
    @Synchronized
    fun init(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        AppFonts.init(app)
        val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mode = sp.getInt(KEY_MODE, MODE_DARK).let { if (it < MODE_SYSTEM || it > MODE_AMOLED) MODE_DARK else it }
        accentIndex = sp.getInt(KEY_ACCENT, ACCENT_GOLD)
        // What was chosen before the surface and the ground were separate choices.
        val old = sp.getInt(KEY_OLD_STYLE, -1)
        val ownAccent = accentIndex != ACCENT_GOLD && accentIndex != ACCENT_VIOLET
        surface = sp.getInt(KEY_SURFACE, if (old == 0) SURFACE_OUTLINED else SURFACE_FILLED).coerceIn(SURFACE_FILLED, SURFACE_OUTLINED)
        ground = sp.getInt(KEY_GROUND, if (old == 0) GROUND_NEUTRAL else if (ownAccent) GROUND_ACCENT else GROUND_PLUM)
            .coerceIn(GROUND_PLUM, GROUND_NEUTRAL)
        icons = sp.getInt(KEY_ICONS, if (old == 0) ICONS_ONE else ICONS_SECTION).coerceIn(ICONS_SECTION, ICONS_ONE)
        if (accentIndex == ACCENT_DYNAMIC && !isDynamicAvailable()) accentIndex = ACCENT_GOLD
        if (accentIndex < ACCENT_DYNAMIC || accentIndex >= ACCENT_NAMES.size) accentIndex = ACCENT_GOLD
        corners = sp.getInt(KEY_CORNERS, CORNERS_ROUND).coerceIn(CORNERS_SHARP, CORNERS_ROUND)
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

    private fun prefs(ctx: Context): SharedPreferences = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun save(ctx: Context, key: String, value: Int) {
        // The choices derived from the old style are written with the first new one, so they do not shift later.
        prefs(ctx).edit().putInt(KEY_SURFACE, surface).putInt(KEY_GROUND, ground).putInt(KEY_ICONS, icons).putInt(key, value).apply()
        init(ctx)
    }

    @JvmStatic fun getMode(@Suppress("UNUSED_PARAMETER") ctx: Context?): Int { ensure(); return mode }
    @JvmStatic fun getAccentIndex(): Int { ensure(); return accentIndex }
    @JvmStatic fun getSurface(): Int { ensure(); return surface }
    @JvmStatic fun getGround(): Int { ensure(); return ground }
    @JvmStatic fun getIcons(): Int { ensure(); return icons }
    @JvmStatic fun getCorners(): Int { ensure(); return corners }
    @JvmStatic fun isHighContrast(): Boolean { ensure(); return highContrast }

    @JvmStatic fun setMode(ctx: Context, v: Int) = save(ctx, KEY_MODE, v)
    @JvmStatic fun setAccent(ctx: Context, v: Int) = save(ctx, KEY_ACCENT, v)
    @JvmStatic fun setSurface(ctx: Context, v: Int) = save(ctx, KEY_SURFACE, v)
    @JvmStatic fun setGround(ctx: Context, v: Int) = save(ctx, KEY_GROUND, v)
    @JvmStatic fun setIcons(ctx: Context, v: Int) = save(ctx, KEY_ICONS, v)
    @JvmStatic fun setCorners(ctx: Context, v: Int) = save(ctx, KEY_CORNERS, v)

    @JvmStatic
    fun getNavStyle(ctx: Context): Int =
        prefs(ctx).getInt(KEY_NAV, NAV_FLOATING).let { if (it in NAV_FLOATING..NAV_ISLAND) it else NAV_FLOATING }

    @JvmStatic
    fun setNavStyle(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(KEY_NAV, v).apply()
    }

    /** The chosen services menu. Until one is chosen it goes with the bar: an arch over the island, a list beside the line, else a grid. */
    @JvmStatic
    fun getMenuStyle(ctx: Context): Int {
        val saved = prefs(ctx).getInt(KEY_MENU, -1)
        if (saved in MENU_ARC..MENU_LIST) return saved
        return when (getNavStyle(ctx)) {
            NAV_ISLAND -> MENU_ARC
            NAV_LINE -> MENU_LIST
            else -> MENU_GRID
        }
    }

    @JvmStatic
    fun setMenuStyle(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(KEY_MENU, v).apply()
    }

    @JvmStatic
    fun setHighContrast(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_CONTRAST, on).apply()
        init(ctx)
    }

    /** Multiplier for designed corner radii (pills and circles are never scaled). */
    @JvmStatic fun cornerScale(): Float { ensure(); return CORNER_SCALE[corners] }

    /** [designedDp] scaled for the chosen corners, in dp. */
    @JvmStatic fun radius(designedDp: Float): Float = designedDp * cornerScale()

    // ---- ready-made looks ----

    /** Makes every choice of [LOOKS] number [i] at once (contrast is an accessibility choice and stays). */
    @JvmStatic
    fun setLook(ctx: Context, i: Int) {
        val l = LOOKS[i]
        prefs(ctx).edit().putInt(KEY_MODE, l.mode).putInt(KEY_ACCENT, l.accent).putInt(KEY_SURFACE, l.surface)
            .putInt(KEY_GROUND, l.ground).putInt(KEY_ICONS, l.icons).putInt(KEY_CORNERS, l.corners).putInt(KEY_NAV, l.nav).apply()
        init(ctx)
    }

    /** The look the current choices make up, or -1 when the user mixed their own. */
    @JvmStatic
    fun getLook(ctx: Context): Int {
        ensure()
        val nav = getNavStyle(ctx)
        return LOOKS.indexOfFirst {
            it.mode == mode && it.accent == accentIndex && it.surface == surface && it.ground == ground &&
                it.icons == icons && it.corners == corners && it.nav == nav
        }
    }

    /** Back to the shipped look with normal contrast. */
    @JvmStatic
    fun resetAll(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_CONTRAST, false).remove(KEY_MENU).apply()
        setLook(ctx, 0)
    }

    /** The colours look [i] draws with, for its picture in the picker. */
    class Preview(
        val bg: Int, val card: Int, val stroke: Int, val text: Int, val muted: Int, val line: Int,
        val fill: Int, val onFill: Int, val sections: IntArray, val nav: Int, val radius: Float,
    )

    @JvmStatic
    @Synchronized
    fun lookPreview(ctx: Context, i: Int): Preview {
        ensure()
        val keep = intArrayOf(mode, accentIndex, surface, ground, icons, corners)
        val keepDark = dark
        val l = LOOKS[i]
        mode = l.mode; accentIndex = l.accent; surface = l.surface; ground = l.ground; icons = l.icons; corners = l.corners
        dark = l.mode != MODE_LIGHT
        build(ctx)
        val out = Preview(bg, cardFill(), cardStroke(), text, textMuted, outline, fill, onFill,
            IntArray(SECTION_DARK.size) { section(it) }, card, cornerScale())
        mode = keep[0]; accentIndex = keep[1]; surface = keep[2]; ground = keep[3]; icons = keep[4]; corners = keep[5]
        dark = keepDark
        build(ctx)
        return out
    }

    /** Preview colour shown on the accent picker swatch for the current dark/light state. */
    @JvmStatic
    fun accentPreview(ctx: Context, index: Int): Int {
        if (index == ACCENT_DYNAMIC) {
            if (isDynamicAvailable()) {
                try { return Dyn.accentPreview(ctx, dark) } catch (_: Throwable) {}
            }
            return ACCENT_DARK[ACCENT_GOLD]
        }
        return fillOf(index)
    }

    // ---- palette ----

    private fun build(ctx: Context?) {
        val amoled = mode == MODE_AMOLED
        when (ground) {
            GROUND_NEUTRAL -> neutral()
            GROUND_ACCENT -> tinted()
            else -> plum()
        }
        val dynamic = accentIndex == ACCENT_DYNAMIC && ctx != null && isDynamicAvailable()
        var dyn: IntArray? = null
        if (dynamic) {
            dyn = try { Dyn.palette(ctx!!, dark) } catch (_: Throwable) { null }
            if (dyn != null && ground == GROUND_ACCENT) {
                bg = dyn[0]; card = dyn[1]; inner = dyn[2]; outline = dyn[3]; outlineStrong = dyn[4]
                text = dyn[5]; textSecondary = dyn[6]; textMuted = dyn[7]
            }
        }
        if (amoled) {
            // Black page and cards; only the inner boxes and the lines keep a trace of the ground's colour.
            inner = mix(0xFF000000.toInt(), inner, 0.45f)
            outline = mix(0xFF000000.toInt(), outline, 0.85f)
            bg = 0xFF000000.toInt()
            card = 0xFF000000.toInt()
        }
        if (dark) {
            success = 0xFF7BD88F.toInt(); warning = 0xFFFFAE57.toInt(); danger = 0xFFFF8A7A.toInt()
        } else {
            success = 0xFF146C43.toInt(); warning = 0xFF8A4B00.toInt(); danger = 0xFFB3261E.toInt()
        }
        if (highContrast) {
            textSecondary = mix(textSecondary, text, 0.55f)
            textMuted = mix(textMuted, text, 0.45f)
            outline = outlineStrong
            outlineStrong = mix(outlineStrong, text, 0.35f)
        }
        if (dyn != null) {
            accent = readable(dyn[8]); accentContainer = dyn[9]; onAccentContainer = dyn[10]
            fill = accent
        } else {
            val idx = if (accentIndex < 0) ACCENT_GOLD else accentIndex
            accent = readable(if (dark) ACCENT_DARK[idx] else ACCENT_LIGHT[idx])
            fill = fillOf(idx)
            if (dark) {
                accentContainer = mix(if (amoled) inner else card, accent, 0.20f)
                onAccentContainer = mix(accent, 0xFFFFFFFF.toInt(), 0.45f)
            } else {
                accentContainer = mix(0xFFFFFFFF.toInt(), accent, 0.13f)
                onAccentContainer = mix(accent, 0xFF000000.toInt(), 0.35f)
            }
        }
        onAccent = contrastOn(accent)
        onFill = contrastOn(fill)
    }

    /** [c] moved towards white or black until it can be read as text on every surface of the page (WCAG AA). */
    private fun readable(c: Int): Int {
        val end = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        var out = c
        repeat(24) {
            if (minOf(contrast(out, bg), contrast(out, card), contrast(out, inner)) >= 4.5f) return out
            out = mix(out, end, 0.05f)
        }
        return out
    }

    /** The accent as a filled area. Gold, amber and lime stay bright on a light page; as text there they are darkened. */
    private fun fillOf(idx: Int): Int = if (dark || idx == ACCENT_GOLD || idx == 3 || idx == 10) ACCENT_DARK[idx] else ACCENT_LIGHT[idx]

    /** A deep plum page, and its pale violet-grey counterpart in the light mode. */
    private fun plum() {
        if (dark) {
            bg = 0xFF17131F.toInt(); card = 0xFF231E2E.toInt(); inner = 0xFF2F283D.toInt()
            outline = 0xFF352E44.toInt(); outlineStrong = 0xFF5A5070.toInt()
            text = 0xFFF5F0FA.toInt(); textSecondary = 0xFFD2CADE.toInt(); textMuted = 0xFFABA3BC.toInt()
        } else {
            bg = 0xFFF4F3F8.toInt(); card = 0xFFFFFFFF.toInt(); inner = 0xFFECEAF3.toInt()
            outline = 0xFFE3E0ED.toInt(); outlineStrong = 0xFFB9B3CC.toInt()
            text = 0xFF1B1630.toInt(); textSecondary = 0xFF433D5A.toInt(); textMuted = 0xFF625C78.toInt()
        }
    }

    /** Graphite, no colour at all. */
    private fun neutral() {
        if (dark) {
            bg = 0xFF0E1116.toInt(); card = 0xFF181D24.toInt(); inner = 0xFF222932.toInt()
            outline = 0xFF2C343F.toInt(); outlineStrong = 0xFF4A5563.toInt()
            text = 0xFFE9EFF5.toInt(); textSecondary = 0xFFC0CAD4.toInt(); textMuted = 0xFF9CA9B7.toInt()
        } else {
            bg = 0xFFF4F5F7.toInt(); card = 0xFFFFFFFF.toInt(); inner = 0xFFEAEDF0.toInt()
            outline = 0xFFDDE1E6.toInt(); outlineStrong = 0xFFB1B9C3.toInt()
            text = 0xFF161B21.toInt(); textSecondary = 0xFF3B434D.toInt(); textMuted = 0xFF58616D.toInt()
        }
    }

    /** Tinted with the accent's own hue, so the whole screen follows the chosen colour. */
    private fun tinted() {
        val idx = if (accentIndex < 0) ACCENT_GOLD else accentIndex
        // Silver has no hue worth following: it takes the plum's.
        val h = if (idx == 12) 262f else hue(ACCENT_DARK[idx])
        // Deep warm grounds (gold, orange) turn muddy when saturated: they get less of the hue.
        val k = if (h in 15f..75f) 0.55f else 1f
        fun c(s: Float, l: Float) = hsl(h, s * k, l)
        if (dark) {
            bg = c(0.38f, 0.075f); card = c(0.34f, 0.13f); inner = c(0.34f, 0.18f)
            outline = c(0.30f, 0.21f); outlineStrong = c(0.28f, 0.37f)
            text = c(0.50f, 0.95f); textSecondary = c(0.30f, 0.83f); textMuted = c(0.22f, 0.71f)
        } else {
            bg = c(0.45f, 0.965f); card = 0xFFFFFFFF.toInt(); inner = c(0.42f, 0.93f)
            outline = c(0.38f, 0.90f); outlineStrong = c(0.30f, 0.76f)
            text = c(0.45f, 0.10f); textSecondary = c(0.30f, 0.26f); textMuted = c(0.20f, 0.37f)
        }
    }

    /** Wallpaper-derived colours via the Android 12 system palette resources. */
    private object Dyn {
        fun c(ctx: Context, id: Int): Int = ResourcesCompat.getColor(ctx.resources, id, ctx.theme)

        fun accentPreview(ctx: Context, dark: Boolean): Int =
            if (dark) c(ctx, android.R.color.system_accent1_200) else c(ctx, android.R.color.system_accent1_600)

        fun palette(ctx: Context, dark: Boolean): IntArray {
            val o = IntArray(11)
            if (dark) {
                val n900 = c(ctx, android.R.color.system_neutral1_900)
                val n800 = c(ctx, android.R.color.system_neutral1_800)
                o[0] = n900
                o[1] = mix(n900, n800, 0.5f)
                o[2] = n800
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

    /** Opaque colour from hue (0..360), saturation and lightness (0..1). */
    @JvmStatic
    fun hsl(h: Float, s: Float, l: Float): Int {
        val c = (1f - kotlin.math.abs(2f * l - 1f)) * s.coerceIn(0f, 1f)
        val hp = ((h % 360f + 360f) % 360f) / 60f
        val x = c * (1f - kotlin.math.abs(hp % 2f - 1f))
        val (r1, g1, b1) = when {
            hp < 1 -> Triple(c, x, 0f)
            hp < 2 -> Triple(x, c, 0f)
            hp < 3 -> Triple(0f, c, x)
            hp < 4 -> Triple(0f, x, c)
            hp < 5 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = l - c / 2f
        fun ch(v: Float) = ((v + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r1) shl 16) or (ch(g1) shl 8) or ch(b1)
    }

    /** Hue of [color] in degrees (0 for greys). */
    @JvmStatic
    fun hue(color: Int): Float {
        val r = red(color) / 255f
        val g = green(color) / 255f
        val b = blue(color) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        if (d <= 0f) return 0f
        val h = when (mx) {
            r -> ((g - b) / d) % 6f
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        return if (h < 0f) h + 360f else h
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

    /** The accent as a filled area (the lit sign, the main button) and the text on it. */
    @JvmStatic fun fill(): Int { ensure(); return fill }
    @JvmStatic fun onFill(): Int { ensure(); return onFill }

    /** What a card is painted with: nothing at all when the surface is open. */
    @JvmStatic
    fun cardFill(): Int { ensure(); return if (surface == SURFACE_OPEN) 0 else card }

    /** The card's outline, 0 for none. Black cards on a black page always need one, and so does high contrast. */
    @JvmStatic
    fun cardStroke(): Int {
        ensure()
        return when {
            surface == SURFACE_OPEN -> 0
            surface == SURFACE_OUTLINED || highContrast || card == bg -> outline
            else -> 0
        }
    }

    /** The colour of section [s] ([MOVIES]...) for its icon and its progress. */
    @JvmStatic
    fun section(s: Int): Int {
        ensure()
        return if (icons == ICONS_ONE) textSecondary else if (dark) SECTION_DARK[s] else SECTION_LIGHT[s]
    }

    /** A card belonging to section [s]: a breath of its colour, where cards are filled at all. */
    @JvmStatic
    fun sectionFill(s: Int): Int {
        ensure()
        if (icons == ICONS_ONE || surface != SURFACE_FILLED || card == bg) return cardFill()
        return mix(card, if (dark) SECTION_DARK[s] else SECTION_LIGHT[s], if (dark) 0.10f else 0.12f)
    }

    /** Soft tinted fills used behind status text (error / success / warning banners and badges). */
    @JvmStatic fun dangerContainer(): Int = mix(card(), danger(), if (dark) 0.18f else 0.12f)
    @JvmStatic fun successContainer(): Int = mix(card(), success(), if (dark) 0.18f else 0.12f)
    @JvmStatic fun warningContainer(): Int = mix(card(), warning(), if (dark) 0.18f else 0.12f)

    /** Text/icon colour for content drawn on a [danger] fill. */
    @JvmStatic fun onDanger(): Int = contrastOn(danger())
}
