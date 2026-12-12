package com.medram.aurelserver

/**
 * Shape scale + surface helpers shared by every tab. Colours come from [AppTheme];
 * this object only normalises radii to the Material 3 shape scale.
 */
object UiTheme {
    /** Kept for call-site compatibility: card / border / inner surface of the active theme. */
    @JvmStatic fun card(): Int = AppTheme.card()
    @JvmStatic fun border(): Int = AppTheme.outline()
    @JvmStatic fun inner(): Int = AppTheme.inner()

    @JvmStatic fun normalizeFill(c: Int): Int = c

    @JvmStatic fun normalizeBorder(c: Int): Int = c

    /** M3 shape scale: cards/dialogs 16dp, inner boxes 12dp, small chips 8dp; tiny bars (<4dp) untouched. */
    @JvmStatic
    fun normalizeRadius(px: Int, density: Float): Float {
        val dp = px / density
        val s = AppTheme.cornerScale()
        return when {
            dp >= 13 -> 16f * density * s
            dp >= 9 -> 12f * density * s
            dp >= 5 -> 8f * density * s
            else -> px.toFloat()
        }
    }
}
