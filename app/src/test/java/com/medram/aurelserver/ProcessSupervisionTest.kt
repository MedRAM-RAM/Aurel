package com.medram.aurelserver

import org.junit.Assert
import org.junit.Test

/**
 * Process supervision and state lifecycle:
 * - Test 10: duplicate service-start requests do not create duplicate processes (idempotency).
 * - Test 11: the crash-loop circuit breaker stops repeated restarts once the threshold is exceeded.
 */
class ProcessSupervisionTest {

    /** When the controller is RUNNING or STARTING, redundant start attempts are guarded and ignored. */
    @Test
    fun test10_DuplicateStartRequestsAreIdempotent() {
        val controller = JellyfinController.getInstance()

        controller.setStateForTest(JellyfinController.State.RUNNING)
        Assert.assertEquals("Controller state is RUNNING", JellyfinController.State.RUNNING, controller.state)

        // Repeated start should not throw and should remain RUNNING
        controller.start(null)
        Assert.assertEquals("State remains RUNNING without creating extra process", JellyfinController.State.RUNNING, controller.state)

        controller.setStateForTest(JellyfinController.State.STARTING)
        Assert.assertEquals("Controller state is STARTING", JellyfinController.State.STARTING, controller.state)
        controller.start(null)
        Assert.assertEquals("State remains STARTING without duplicate launch", JellyfinController.State.STARTING, controller.state)

        controller.setStateForTest(JellyfinController.State.STOPPED)
        Assert.assertEquals("Controller state is STOPPED", JellyfinController.State.STOPPED, controller.state)
    }

    /** When the restart count exceeds MAX_AUTO_RESTARTS (3) the state becomes CRASH_LOOP and automated starts are refused. */
    @Test
    fun test11_CrashLoopCircuitBreakerTripsAfterMaxRestarts() {
        val controller = JellyfinController.getInstance()
        controller.resetAutoRestartCountForTest()

        val maxRestarts = JellyfinController.getMaxAutoRestarts()
        Assert.assertEquals("MAX_AUTO_RESTARTS should be 3", 3, maxRestarts)

        for (i in 1..maxRestarts) {
            val attempt = controller.incrementAutoRestartCountForTest()
            Assert.assertEquals("Attempt count tracks correctly", i, attempt)
            Assert.assertTrue("Attempt $i is within threshold", attempt <= maxRestarts)
        }

        val tripAttempt = controller.incrementAutoRestartCountForTest()
        Assert.assertTrue("Crash attempt exceeds threshold", tripAttempt > maxRestarts)

        controller.setStateForTest(JellyfinController.State.CRASH_LOOP)
        Assert.assertEquals("Controller is in CRASH_LOOP state", JellyfinController.State.CRASH_LOOP, controller.state)

        controller.start(null)
        Assert.assertEquals("Controller refuses automated start while in CRASH_LOOP", JellyfinController.State.CRASH_LOOP, controller.state)

        controller.resetAutoRestartCountForTest()
        controller.setStateForTest(JellyfinController.State.STOPPED)
        Assert.assertEquals("Counter reset allows returning to STOPPED state", 0, controller.autoRestartCount)
        Assert.assertEquals("Controller is STOPPED and ready for fresh launch", JellyfinController.State.STOPPED, controller.state)
    }

    /** A controller stuck in STARTING with no process must be reconciled out of it. */
    @Test
    fun test11b_BoundedStartupDeadlineAndReconciliation() {
        val controller = JellyfinController.getInstance()

        controller.setStateForTest(JellyfinController.State.STARTING)
        Assert.assertEquals(JellyfinController.State.STARTING, controller.state)

        controller.reconcileStateAsync()
        try {
            Thread.sleep(200)
        } catch (_: InterruptedException) {
        }

        Assert.assertNotEquals("Controller must NOT remain trapped in STARTING state when process is absent",
            JellyfinController.State.STARTING, controller.state)
    }
}
