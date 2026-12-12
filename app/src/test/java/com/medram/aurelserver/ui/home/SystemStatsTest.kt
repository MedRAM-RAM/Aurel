package com.medram.aurelserver.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemStatsTest {

    @Test
    fun parsesTicksFromStatLineWithSpacesInName() {
        val line = "1234 (jelly fin) S 1 1234 1234 0 -1 4194560 100 0 0 0 250 50 0 0 20 0 12 0 5000 100000 2000"
        assertEquals(300L, SystemStats.parseStatTicks(line))
    }

    @Test
    fun parsesNameWithParentheses() {
        val line = "7 (a) b) R 1 7 7 0 -1 0 0 0 0 0 10 5 0 0 20 0 1 0 1 1 1"
        assertEquals(15L, SystemStats.parseStatTicks(line))
    }

    @Test
    fun rejectsBrokenLines() {
        assertEquals(-1L, SystemStats.parseStatTicks("garbage"))
        assertEquals(-1L, SystemStats.parseStatTicks("1 (x) S 1 2"))
    }

    @Test
    fun cpuPercentUsesOnlyProcessesSeenTwice() {
        // 100 ticks at 100 Hz = 1 s of CPU in 1 s on 4 cores = 25%. Pid 3 is new, pid 2 ended.
        val before = mapOf(1 to 1000L, 2 to 500L)
        val after = mapOf(1 to 1100L, 3 to 9000L)
        assertEquals(25, SystemStats.cpuPercent(before, after, 1000, 100, 4))
    }

    @Test
    fun cpuPercentIsClamped() {
        assertEquals(100, SystemStats.cpuPercent(mapOf(1 to 0L), mapOf(1 to 10_000L), 1000, 100, 1))
        assertEquals(0, SystemStats.cpuPercent(mapOf(1 to 50L), mapOf(1 to 10L), 1000, 100, 1))
        assertEquals(0, SystemStats.cpuPercent(emptyMap(), emptyMap(), 0, 100, 1))
    }

    @Test
    fun downloadTotalsSumEveryTorrent() {
        val t = DownloadTotals.of(listOf(Triple(1000L, 250L, 100L), Triple(3000L, 3000L, 0L)))
        assertEquals(2, t.count)
        assertEquals(4000L, t.size)
        assertEquals(750L, t.done)
        assertEquals(0.1875f, t.fraction, 0.0001f)
        assertEquals(32L, t.etaSeconds)
    }

    @Test
    fun downloadTotalsIgnoreUnknownSizesAndStalls() {
        val t = DownloadTotals.of(listOf(Triple(0L, 0L, 500L), Triple(100L, 200L, -5L)))
        assertEquals(100L, t.size)
        assertEquals(0L, t.done)
        assertEquals(-1L, t.etaSeconds)
        assertEquals(0f, DownloadTotals.of(emptyList()).fraction, 0f)
    }
}
