package com.medram.aurelserver.services

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * Persistent settings for the built-in automations that replace the old Tasker/Termux jobs: Transmission auto-recheck, Sonarr's missing-episode search and the per-service "Wi-Fi only"
 * network policy.
 */
object AutomationPrefs {

    private const val PREFS_NAME = "fishbowl_automation"
    private const val KEY_WIFI_ONLY_PREFIX = "wifi_only_"
    private const val KEY_AUTO_RECHECK = "transmission_auto_recheck"
    private const val KEY_WIFI_PAUSED = "wifi_paused_ids"
    private const val KEY_SONARR_ENABLED = "sonarr_missing_enabled"
    private const val KEY_SONARR_MINUTES = "sonarr_missing_minutes"
    private const val KEY_SONARR_LAST_RUN = "sonarr_missing_last_run"
    private const val KEY_SONARR_LAST_SUMMARY = "sonarr_missing_last_summary"

    const val DEFAULT_SONARR_MINUTES = 360
    const val MIN_SONARR_MINUTES = 15
    const val MAX_SONARR_MINUTES = 60 * 24 * 30

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun normalize(id: String?): String = id?.trim()?.lowercase(Locale.ROOT) ?: ""

    // ---- Automatic sync (Settings > Sync, both default on) ----

    private const val KEY_STACK_AUTO_SYNC = "stack_auto_sync"
    private const val KEY_ACCOUNT_AUTO_SYNC = "account_auto_sync"

    /** Re-run the stack sync by itself when a service starts or stops. */
    @JvmStatic fun isStackAutoSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_STACK_AUTO_SYNC, true)

    @JvmStatic fun setStackAutoSync(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_STACK_AUTO_SYNC, on).apply()
    }

    /** Sign a service in with the unified account by itself when it is not signed in yet. */
    @JvmStatic fun isAccountAutoSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ACCOUNT_AUTO_SYNC, true)

    @JvmStatic fun setAccountAutoSync(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ACCOUNT_AUTO_SYNC, on).apply()
    }

    // ---- Transmission auto-recheck on error (default on) ----

    @JvmStatic fun isAutoRecheckEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_RECHECK, true)

    @JvmStatic fun setAutoRecheckEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_RECHECK, enabled).apply()
    }

    // ---- Sonarr automatic missing-episode search ----

    @JvmStatic fun isSonarrMissingEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SONARR_ENABLED, false)

    @JvmStatic fun setSonarrMissingEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_SONARR_ENABLED, enabled).apply()
    }

    @JvmStatic fun getSonarrMissingMinutes(ctx: Context): Int =
        prefs(ctx).getInt(KEY_SONARR_MINUTES, DEFAULT_SONARR_MINUTES).coerceIn(MIN_SONARR_MINUTES, MAX_SONARR_MINUTES)

    @JvmStatic fun setSonarrMissingMinutes(ctx: Context, minutes: Int) {
        prefs(ctx).edit().putInt(KEY_SONARR_MINUTES, minutes.coerceIn(MIN_SONARR_MINUTES, MAX_SONARR_MINUTES)).apply()
    }

    @JvmStatic fun getSonarrMissingLastRun(ctx: Context): Long = prefs(ctx).getLong(KEY_SONARR_LAST_RUN, 0L)

    @JvmStatic fun getSonarrMissingLastSummary(ctx: Context): String = prefs(ctx).getString(KEY_SONARR_LAST_SUMMARY, "") ?: ""

    @JvmStatic fun recordSonarrMissingRun(ctx: Context, summary: String?) {
        prefs(ctx).edit()
            .putLong(KEY_SONARR_LAST_RUN, System.currentTimeMillis())
            .putString(KEY_SONARR_LAST_SUMMARY, summary ?: "")
            .apply()
    }

    // ---- per-service Wi-Fi only ----

    @JvmStatic
    fun isWifiOnly(ctx: Context, serviceId: String?): Boolean {
        val id = normalize(serviceId)
        return id.isNotEmpty() && prefs(ctx).getBoolean(KEY_WIFI_ONLY_PREFIX + id, false)
    }

    @JvmStatic
    fun setWifiOnly(ctx: Context, serviceId: String?, enabled: Boolean) {
        val id = normalize(serviceId)
        if (id.isNotEmpty()) prefs(ctx).edit().putBoolean(KEY_WIFI_ONLY_PREFIX + id, enabled).apply()
    }

    /** Services that were stopped (or whose start was deferred) by the Wi-Fi only policy. */
    @JvmStatic
    @Synchronized
    fun getWifiPaused(ctx: Context): MutableSet<String> = HashSet(prefs(ctx).getStringSet(KEY_WIFI_PAUSED, null) ?: emptySet())

    @JvmStatic
    @Synchronized
    fun isWifiPaused(ctx: Context, serviceId: String?): Boolean = normalize(serviceId) in getWifiPaused(ctx)

    @JvmStatic
    @Synchronized
    fun addWifiPaused(ctx: Context, serviceId: String?) {
        val id = normalize(serviceId)
        if (id.isEmpty()) return
        val set = getWifiPaused(ctx)
        if (set.add(id)) prefs(ctx).edit().putStringSet(KEY_WIFI_PAUSED, set).apply()
    }

    @JvmStatic
    @Synchronized
    fun removeWifiPaused(ctx: Context, serviceId: String?) {
        val id = normalize(serviceId)
        if (id.isEmpty()) return
        val set = getWifiPaused(ctx)
        if (set.remove(id)) prefs(ctx).edit().putStringSet(KEY_WIFI_PAUSED, set).apply()
    }
}
