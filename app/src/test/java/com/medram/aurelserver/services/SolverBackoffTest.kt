package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SolverBackoffTest {
    private var t = 1_000L
    private val b = SolverBackoff(pauseMs = 60_000L) { t }

    @Test fun unknownHostIsTriedAtOnce() = assertEquals(0, b.remaining("1337x.to"))

    @Test fun failedHostWaitsUntilThePauseEnds() {
        b.failed("1337x.to")
        assertEquals(60_000L, b.remaining("1337x.to"))
        assertEquals(0, b.remaining("uindex.org"))
        t += 59_999L
        assertTrue(b.remaining("1337x.to") > 0)
        t += 1L
        assertEquals(0, b.remaining("1337x.to"))
    }

    @Test fun successClearsThePause() {
        b.failed("1337x.to")
        b.solved("1337x.to")
        assertEquals(0, b.remaining("1337x.to"))
    }
}
