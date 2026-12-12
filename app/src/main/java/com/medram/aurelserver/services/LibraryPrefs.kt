package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences

/** Settings for the Jellyfin library auto-delete (movies and series configured separately). */
object LibraryPrefs {

    private const val PREFS = "fishbowl_library"
    private const val K_MOVIES_ON = "auto_delete_movies_on"
    private const val K_MOVIES_HOURS = "auto_delete_movies_hours"
    private const val K_SERIES_ON = "auto_delete_series_on"
    private const val K_SERIES_HOURS = "auto_delete_series_hours"
    private const val K_LAST_RUN = "auto_delete_last_run"
    private const val K_LAST_SUMMARY = "auto_delete_last_summary"
    private const val K_TOKEN = "api_token"

    const val DEFAULT_HOURS = 72
    const val MIN_HOURS = 1
    const val MAX_HOURS = 24 * 365

    private fun p(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun clamp(h: Int): Int = maxOf(MIN_HOURS, minOf(MAX_HOURS, h))

    @JvmStatic fun isMoviesEnabled(c: Context): Boolean = p(c).getBoolean(K_MOVIES_ON, false)
    @JvmStatic fun setMoviesEnabled(c: Context, v: Boolean) { p(c).edit().putBoolean(K_MOVIES_ON, v).apply() }
    @JvmStatic fun getMoviesHours(c: Context): Int = clamp(p(c).getInt(K_MOVIES_HOURS, DEFAULT_HOURS))
    @JvmStatic fun setMoviesHours(c: Context, h: Int) { p(c).edit().putInt(K_MOVIES_HOURS, clamp(h)).apply() }

    @JvmStatic fun isSeriesEnabled(c: Context): Boolean = p(c).getBoolean(K_SERIES_ON, false)
    @JvmStatic fun setSeriesEnabled(c: Context, v: Boolean) { p(c).edit().putBoolean(K_SERIES_ON, v).apply() }
    @JvmStatic fun getSeriesHours(c: Context): Int = clamp(p(c).getInt(K_SERIES_HOURS, DEFAULT_HOURS))
    @JvmStatic fun setSeriesHours(c: Context, h: Int) { p(c).edit().putInt(K_SERIES_HOURS, clamp(h)).apply() }

    @JvmStatic fun getLastRun(c: Context): Long = p(c).getLong(K_LAST_RUN, 0L)
    @JvmStatic fun getLastSummary(c: Context): String = p(c).getString(K_LAST_SUMMARY, "") ?: ""
    @JvmStatic
    fun recordRun(c: Context, summary: String?) {
        p(c).edit().putLong(K_LAST_RUN, System.currentTimeMillis()).putString(K_LAST_SUMMARY, summary ?: "").apply()
    }

    @JvmStatic fun getToken(c: Context): String? = p(c).getString(K_TOKEN, null)
    @JvmStatic
    fun setToken(c: Context, t: String?) {
        val e = p(c).edit()
        if (t == null) e.remove(K_TOKEN) else e.putString(K_TOKEN, t)
        e.apply()
    }
}
