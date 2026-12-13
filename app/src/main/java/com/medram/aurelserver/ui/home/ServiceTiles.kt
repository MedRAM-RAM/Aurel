package com.medram.aurelserver.ui.home

import android.content.Context
import java.util.Locale

/**
 * How the Home screen lays out the service tiles (Settings > Appearance > Home services): the shape of the rows
 * and the order of the tiles. The row maths and the ordering are pure so they are tested on the JVM.
 */
object ServiceTiles {
    /** Rows of up to three that always fill the width (5 = 3 + 2, 7 = 3 + 2 + 2). */
    const val LAYOUT_BALANCED = 0
    /** Three equal columns; a short last row keeps the tile size. */
    const val LAYOUT_GRID = 1
    /** Two columns of short tiles. */
    const val LAYOUT_COMPACT = 2
    /** One service per row, with its state and uptime. */
    const val LAYOUT_LIST = 3
    @JvmField val LAYOUT_NAMES = arrayOf("Balanced", "Grid", "Compact", "List")

    const val ORDER_DEFAULT = 0
    const val ORDER_RUNNING = 1
    const val ORDER_NAME = 2
    const val ORDER_CUSTOM = 3
    @JvmField val ORDER_NAMES = arrayOf("Default", "Running first", "A–Z", "Custom")

    /** Every tile Home can show, in the default order, with its name. */
    @JvmField val KNOWN = listOf(
        "jellyfin" to "Jellyfin", "sonarr" to "Sonarr", "radarr" to "Radarr", "prowlarr" to "Prowlarr",
        "transmission" to "Transmission", "stremio" to "Stremio",
    )

    private const val PREFS = "fishbowl_settings"
    private const val KEY_LAYOUT = "home_tiles_layout"
    private const val KEY_ORDER = "home_tiles_order"
    private const val KEY_CUSTOM = "home_tiles_custom"

    /** Preserve the chosen style when labels fit. Use fewer columns on narrow or large-text screens. */
    internal fun adaptiveLayout(layout: Int, textWidth: Float): Int = when {
        layout == LAYOUT_LIST || textWidth < 270f -> LAYOUT_LIST
        layout == LAYOUT_COMPACT || textWidth < 330f -> LAYOUT_COMPACT
        else -> layout
    }

    /** Number of tiles in each row for [n] tiles. */
    @JvmStatic
    fun rows(n: Int, layout: Int): List<Int> {
        if (n <= 0) return emptyList()
        return when (layout) {
            LAYOUT_GRID -> List((n + 2) / 3) { i -> minOf(3, n - i * 3) }
            LAYOUT_COMPACT -> List((n + 1) / 2) { i -> minOf(2, n - i * 2) }
            LAYOUT_LIST -> List(n) { 1 }
            else -> {
                val count = (n + 2) / 3
                val base = n / count
                val extra = n % count
                List(count) { i -> if (i < extra) base + 1 else base }
            }
        }
    }

    /** [items] in the chosen [mode]; [custom] is the user's order of ids (unknown ids go last, in default order). */
    @JvmStatic
    fun <T> order(items: List<T>, mode: Int, custom: List<String>, id: (T) -> String, name: (T) -> String, running: (T) -> Boolean): List<T> =
        when (mode) {
            ORDER_RUNNING -> items.sortedBy { if (running(it)) 0 else 1 } // stable: keeps the default order within each group
            ORDER_NAME -> items.sortedBy { name(it).lowercase(Locale.ROOT) }
            ORDER_CUSTOM -> items.sortedBy { custom.indexOf(id(it)).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            else -> items
        }

    /** [ids] with [id] moved [delta] places (clamped to the list). */
    @JvmStatic
    fun move(ids: List<String>, id: String, delta: Int): List<String> {
        val i = ids.indexOf(id)
        if (i < 0) return ids
        val j = (i + delta).coerceIn(0, ids.size - 1)
        if (i == j) return ids
        val out = ids.toMutableList()
        out.removeAt(i)
        out.add(j, id)
        return out
    }

    /** The saved custom order, completed with any tile it does not name yet. */
    @JvmStatic
    fun completeOrder(saved: List<String>): List<String> {
        val known = KNOWN.map { it.first }
        return saved.filter { it in known }.distinct() + known.filter { it !in saved }
    }

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @JvmStatic fun layout(c: Context): Int = sp(c).getInt(KEY_LAYOUT, LAYOUT_BALANCED).coerceIn(LAYOUT_BALANCED, LAYOUT_LIST)
    @JvmStatic fun setLayout(c: Context, v: Int) = sp(c).edit().putInt(KEY_LAYOUT, v).apply()
    @JvmStatic fun orderMode(c: Context): Int = sp(c).getInt(KEY_ORDER, ORDER_DEFAULT).coerceIn(ORDER_DEFAULT, ORDER_CUSTOM)
    @JvmStatic fun setOrderMode(c: Context, v: Int) = sp(c).edit().putInt(KEY_ORDER, v).apply()

    @JvmStatic
    fun custom(c: Context): List<String> =
        completeOrder(sp(c).getString(KEY_CUSTOM, "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() })

    @JvmStatic fun setCustom(c: Context, ids: List<String>) = sp(c).edit().putString(KEY_CUSTOM, ids.joinToString(",")).apply()

    /** Back to the shipped layout and order. */
    @JvmStatic
    fun reset(c: Context) = sp(c).edit().remove(KEY_LAYOUT).remove(KEY_ORDER).remove(KEY_CUSTOM).apply()
}
