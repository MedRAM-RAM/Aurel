package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import java.util.Locale

/**
 * Deletes watched movies / episodes once the configured time has passed since they were last
 * watched. Movies and series have independent switches and periods.
 */
object LibraryAutoDelete {

    private const val TAG = "LibraryAutoDelete"
    private const val MIN_SANE_CLOCK_MS = 1_700_000_000_000L

    @Synchronized
    @JvmStatic
    fun run(ctx: Context, dryRun: Boolean): String {
        val app = ctx.applicationContext
        val movies = LibraryPrefs.isMoviesEnabled(app)
        val series = LibraryPrefs.isSeriesEnabled(app)
        if (!dryRun && !movies && !series) return "Auto-delete is off."
        if (System.currentTimeMillis() < MIN_SANE_CLOCK_MS) return "Skipped: device clock looks wrong"

        val now = System.currentTimeMillis()
        val movieCutoff = now - LibraryPrefs.getMoviesHours(app) * 3600_000L
        val seriesCutoff = now - LibraryPrefs.getSeriesHours(app) * 3600_000L

        var deletedMovies = 0
        var deletedEpisodes = 0
        var failed = 0
        var eligibleMovies = 0
        var eligibleEpisodes = 0
        try {
            val watched = JellyfinLibraryClient.recentlyWatched(app, 500)
            for (item in watched) {
                val isMovie = "Movie" == item.type
                val isEpisode = "Episode" == item.type
                if (isMovie && (dryRun || movies) && item.lastPlayedMs <= movieCutoff) {
                    eligibleMovies++
                    if (dryRun) continue
                    if (JellyfinLibraryClient.deleteItem(app, item.id)) {
                        deletedMovies++
                        log("Deleted watched movie: " + item.displayTitle())
                    } else {
                        failed++
                    }
                } else if (isEpisode && (dryRun || series) && item.lastPlayedMs <= seriesCutoff) {
                    eligibleEpisodes++
                    if (dryRun) continue
                    if (JellyfinLibraryClient.deleteItem(app, item.id)) {
                        deletedEpisodes++
                        log("Deleted watched episode: " + item.displayTitle())
                    } else {
                        failed++
                    }
                }
            }
        } catch (t: Throwable) {
            val msg = "Skipped: " + t.message
            if (!dryRun) LibraryPrefs.recordRun(app, msg)
            return msg
        }

        // Files were deleted through Jellyfin: let Radarr / Sonarr notice, so they unmonitor them instead of
        // downloading them again.
        if (!dryRun && (deletedMovies > 0 || deletedEpisodes > 0)) {
            StackFolderSync.rescanAfterDelete(app, deletedMovies > 0, deletedEpisodes > 0)
        }

        val summary: String
        if (dryRun) {
            summary = String.format(
                Locale.US, "Would delete %d movie(s) and %d episode(s) with the current periods.",
                eligibleMovies, eligibleEpisodes
            )
        } else {
            summary = String.format(
                Locale.US, "Deleted %d movie(s) and %d episode(s)%s.",
                deletedMovies, deletedEpisodes, if (failed > 0) ", $failed failed" else ""
            )
            LibraryPrefs.recordRun(app, summary)
        }
        return summary
    }

    private fun log(msg: String) {
        Log.i(TAG, msg)
        try {
            val mgr = MediaServiceManager.getInstance()
            val jf = mgr?.getService("jellyfin")
            jf?.appendLog("[Library auto-delete] $msg")
        } catch (ignored: Throwable) {}
    }
}
