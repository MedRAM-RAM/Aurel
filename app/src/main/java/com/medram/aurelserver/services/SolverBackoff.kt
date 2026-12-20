package com.medram.aurelserver.services

/**
 * Sites the Cloudflare solver could not open are refused for [pauseMs], so one blocked site does not hold every
 * search behind the solver's single WebView. A success clears the site at once.
 */
internal class SolverBackoff(private val pauseMs: Long = 5 * 60_000L, private val now: () -> Long = System::currentTimeMillis) {
    private val until = HashMap<String, Long>()

    /** Milliseconds left before [host] is tried again; 0 when it may be tried now. */
    @Synchronized fun remaining(host: String): Long {
        val end = until[host] ?: return 0
        val left = end - now()
        if (left <= 0) until.remove(host)
        return left.coerceAtLeast(0)
    }

    @Synchronized fun failed(host: String) { until[host] = now() + pauseMs }

    @Synchronized fun solved(host: String) { until.remove(host) }
}
