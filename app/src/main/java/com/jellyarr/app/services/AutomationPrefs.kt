package com.jellyarr.app.services

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * Persistent settings for the built-in automations that replace the old Tasker/Termux jobs: what happens to a
 * download after import, Transmission auto-recheck, Sonarr's missing-episode search and the per-service "Wi-Fi only"
 * network policy.
 */
object AutomationPrefs {

    private const val PREFS_NAME = "fishbowl_automation"
    private const val KEY_CLEANUP_ENABLED = "transmission_cleanup_enabled"
    private const val KEY_CLEANUP_HOURS = "transmission_cleanup_hours"
    private const val KEY_CLEANUP_LAST_RUN = "transmission_cleanup_last_run"
    private const val KEY_CLEANUP_LAST_SUMMARY = "transmission_cleanup_last_summary"
    private const val KEY_WIFI_ONLY_PREFIX = "wifi_only_"
    private const val KEY_AUTO_RECHECK = "transmission_auto_recheck"
    private const val KEY_WIFI_PAUSED = "wifi_paused_ids"
    private const val KEY_AFTER_IMPORT = "downloads_after_import"
    private const val KEY_SONARR_ENABLED = "sonarr_missing_enabled"
    private const val KEY_SONARR_MINUTES = "sonarr_missing_minutes"
    private const val KEY_SONARR_LAST_RUN = "sonarr_missing_last_run"
    private const val KEY_SONARR_LAST_SUMMARY = "sonarr_missing_last_summary"

    const val DEFAULT_CLEANUP_HOURS = 48
    const val MIN_CLEANUP_HOURS = 1
    const val MAX_CLEANUP_HOURS = 24 * 365

    /** Deleted as soon as Radarr / Sonarr (or the app) put it in the library. */
    const val AFTER_IMPORT_NOW = "now"
    const val AFTER_IMPORT_24H = "24h"
    const val AFTER_IMPORT_3D = "3d"
    const val AFTER_IMPORT_7D = "7d"

    /** Never deleted by the app. */
    const val AFTER_IMPORT_KEEP = "keep"

    const val DEFAULT_SONARR_MINUTES = 360
    const val MIN_SONARR_MINUTES = 15
    const val MAX_SONARR_MINUTES = 60 * 24 * 30

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun storagePrefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("fishbowl_storage", Context.MODE_PRIVATE)

    private fun normalize(id: String?): String = id?.trim()?.lowercase(Locale.ROOT) ?: ""

    // ---- old cleanup period (read once to derive "after import") ----

    @JvmStatic fun isCleanupEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_CLEANUP_ENABLED, false)

    @JvmStatic fun setCleanupEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_CLEANUP_ENABLED, enabled).apply()
    }

    @JvmStatic fun getCleanupHours(ctx: Context): Int =
        prefs(ctx).getInt(KEY_CLEANUP_HOURS, DEFAULT_CLEANUP_HOURS).coerceIn(MIN_CLEANUP_HOURS, MAX_CLEANUP_HOURS)

    @JvmStatic fun setCleanupHours(ctx: Context, hours: Int) {
        prefs(ctx).edit().putInt(KEY_CLEANUP_HOURS, hours.coerceIn(MIN_CLEANUP_HOURS, MAX_CLEANUP_HOURS)).apply()
    }

    @JvmStatic fun getCleanupLastRun(ctx: Context): Long = prefs(ctx).getLong(KEY_CLEANUP_LAST_RUN, 0L)

    @JvmStatic fun getCleanupLastSummary(ctx: Context): String = prefs(ctx).getString(KEY_CLEANUP_LAST_SUMMARY, "") ?: ""

    @JvmStatic fun recordCleanupRun(ctx: Context, summary: String?) {
        prefs(ctx).edit()
            .putLong(KEY_CLEANUP_LAST_RUN, System.currentTimeMillis())
            .putString(KEY_CLEANUP_LAST_SUMMARY, summary ?: "")
            .apply()
    }

    // ---- finished downloads after import (one setting) ----

    /**
     * What happens to a download (torrent + files in Downloads) once its files are in the library. The first time,
     * it is derived from the two old settings: "manual" copy retention keeps everything, otherwise the old cleanup
     * period (or the old retention period) is used, else "now".
     */
    @JvmStatic
    fun getAfterImport(ctx: Context): String {
        val p = prefs(ctx)
        p.getString(KEY_AFTER_IMPORT, null)?.let { return it }
        val v = when (storagePrefs(ctx).getString("staging_retention_policy", "immediate")) {
            "manual", "torrent_removed" -> AFTER_IMPORT_KEEP
            "24h" -> AFTER_IMPORT_24H
            "3d" -> AFTER_IMPORT_3D
            "7d" -> AFTER_IMPORT_7D
            else -> if (p.getBoolean(KEY_CLEANUP_ENABLED, false)) {
                val h = getCleanupHours(ctx)
                if (h <= 24) AFTER_IMPORT_24H else if (h <= 72) AFTER_IMPORT_3D else AFTER_IMPORT_7D
            } else AFTER_IMPORT_NOW
        }
        setAfterImport(ctx, v)
        return v
    }

    @JvmStatic
    fun setAfterImport(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_AFTER_IMPORT, v).apply()
        // the duplicate purge of MediaStorageManager follows the same choice
        val retention = when (v) {
            AFTER_IMPORT_NOW -> "immediate"
            AFTER_IMPORT_KEEP -> "manual"
            else -> v
        }
        storagePrefs(ctx).edit().putString("staging_retention_policy", retention).apply()
    }

    /** Milliseconds a download is kept after import, or -1 for never deleted. */
    @JvmStatic
    fun afterImportDelayMs(v: String?): Long = when (v ?: AFTER_IMPORT_NOW) {
        AFTER_IMPORT_KEEP -> -1
        AFTER_IMPORT_24H -> 24 * 3600_000L
        AFTER_IMPORT_3D -> 3 * 24 * 3600_000L
        AFTER_IMPORT_7D -> 7 * 24 * 3600_000L
        else -> 0
    }

    @JvmStatic
    fun afterImportLabel(v: String?): String = when (v ?: AFTER_IMPORT_NOW) {
        AFTER_IMPORT_KEEP -> "Keep (delete by hand)"
        AFTER_IMPORT_24H -> "Keep seeding 24 hours, then delete"
        AFTER_IMPORT_3D -> "Keep seeding 3 days, then delete"
        AFTER_IMPORT_7D -> "Keep seeding 7 days, then delete"
        else -> "Delete as soon as it is in the library"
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
