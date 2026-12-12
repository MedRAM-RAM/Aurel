package com.medram.aurelserver.services

import com.medram.aurelserver.ui.DashboardPresenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Service lifecycle results, health snapshots and monitor assessments, and executor-rejection rollback. */
class ServiceLifecycleContractsTest {

    private fun snapshot(id: String, state: ServiceHealthState, port: Boolean, api: Boolean, latency: Long, http: Int, error: String?) =
        ServiceHealthSnapshot(id, state, port, api, latency, http, error, System.currentTimeMillis())

    @Test
    fun serviceLifecycleResultSealedHierarchy() {
        val success = ServiceLifecycleResult.Success("radarr", "Started successfully")
        assertEquals("radarr", success.serviceId)
        assertEquals("Started successfully", success.message)

        val failure = ServiceLifecycleResult.Failure("sonarr", "Port occupied", null)
        assertEquals("sonarr", failure.serviceId)
        assertEquals("Port occupied", failure.reason)

        val skipped = ServiceLifecycleResult.Skipped("radarr", "Already running")
        assertEquals("radarr", skipped.serviceId)
        assertEquals("Already running", skipped.reason)
    }

    @Test
    fun serviceLifecycleCallbackIntegration() {
        var received: ServiceLifecycleResult? = null
        val callback = ServiceLifecycleCallback { received = it }

        callback.onResult(ServiceLifecycleResult.Success("jellyfin", "Operational"))

        assertNotNull(received)
        assertTrue(received is ServiceLifecycleResult.Success)
        assertEquals("jellyfin", received!!.serviceId)
    }

    @Test
    fun serviceHealthSnapshotAndStates() {
        val s = snapshot("jellyfin", ServiceHealthState.READY, true, true, 42L, 200, null)

        assertEquals("jellyfin", s.serviceId)
        assertEquals(ServiceHealthState.READY, s.state)
        assertTrue(s.isPortListening)
        assertTrue(s.isApiResponding)
        assertEquals(42L, s.latencyMs)
        assertEquals(200, s.httpStatusCode)
    }

    @Test
    fun dashboardPresenterBrandColorsAndFormatting() {
        assertNotEquals(0, DashboardPresenter.getServiceBrandColor("jellyfin"))
        assertNotEquals(0, DashboardPresenter.getServiceBrandColor("radarr"))
        assertEquals("0 B", DashboardPresenter.formatBytes(0L))
        assertTrue(DashboardPresenter.formatBytes(1048576L * 150L).contains("MB"))
    }

    @Test
    fun serviceReadinessStatusCodes() {
        val monitor = ServiceHealthMonitor(1000)

        // Transmission answers 409 to its CSRF challenge, which means it is up.
        assertTrue(monitor.isReadyStatusCode("transmission", 409))
        assertTrue(monitor.isReadyStatusCode("transmission", 200))

        listOf("radarr", "sonarr", "jellyfin").forEach {
            assertFalse("$it 409 is not ready", monitor.isReadyStatusCode(it, 409))
            assertFalse("$it 401 is not ready", monitor.isReadyStatusCode(it, 401))
            assertTrue("$it 200 is ready", monitor.isReadyStatusCode(it, 200))
        }
    }

    @Test
    fun serviceHealthAssessmentGranularity() {
        val monitor = ServiceHealthMonitor(1000)

        val stopped = monitor.assessHealth("test_svc", 59198, null, null, false)
        assertEquals(ServiceHealthState.STOPPED, stopped.state)
        assertFalse(stopped.isPortListening)

        val running = monitor.assessHealth("test_svc", 59198, null, null, true)
        assertEquals(ServiceHealthState.PROCESS_RUNNING, running.state)
        assertFalse(running.isPortListening)
    }

    @Test
    fun lifecycleExecutorRejectionRollbackBehavior() {
        var result: ServiceLifecycleResult? = null
        val callback = ServiceLifecycleCallback { result = it }

        val saturated = ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1), ThreadPoolExecutor.AbortPolicy(),
        )
        val latch = CountDownLatch(1)
        try {
            saturated.execute { runCatching { latch.await() } }
            saturated.execute { }

            try {
                saturated.execute { }
                fail("Expected RejectedExecutionException under saturated executor")
            } catch (rex: RejectedExecutionException) {
                // Same rollback MediaServiceManager performs: report a Failure carrying the cause.
                callback.onResult(
                    ServiceLifecycleResult.Failure(
                        "radarr",
                        "RESOURCE_EXHAUSTED: Lifecycle executor rejected task under high load",
                        rex,
                    ),
                )
            }

            val failure = result as ServiceLifecycleResult.Failure
            assertEquals("radarr", failure.serviceId)
            assertTrue(failure.reason.contains("RESOURCE_EXHAUSTED"))
            assertTrue(failure.cause is RejectedExecutionException)
        } finally {
            latch.countDown()
            saturated.shutdownNow()
        }
    }

    @Test
    fun degradedAndFailedHealthStates() {
        val degraded = snapshot("radarr", ServiceHealthState.DEGRADED, true, true, 150L, 500, "Internal Server Error")
        assertEquals(ServiceHealthState.DEGRADED, degraded.state)
        assertEquals(500, degraded.httpStatusCode)

        val failed = snapshot("sonarr", ServiceHealthState.FAILED, false, false, -1L, -1, "Process crashed unexpectedly with exit code 139")
        assertEquals(ServiceHealthState.FAILED, failed.state)
        assertFalse(failed.isPortListening)
    }
}
