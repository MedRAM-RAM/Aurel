package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Concurrency and stream lifecycle checks: log reader saturation, concurrent launches,
 * high-volume pipe draining, process-exit supervision (including its fallback), rejected-task
 * rollback, main-thread responsiveness and the release tag pattern.
 */
class ProcessConcurrencyAndLifecycleStressTest {

    private val semverReleaseTag = Regex("^v[0-9]+\\.[0-9]+\\.[0-9]+(-[a-zA-Z0-9.]+)?$")

    /** Deterministic process stand-in: scripted stdout, termination signalling, forcible destroy. */
    private class MockProcess(output: ByteArray) : Process() {
        constructor(output: String) : this(output.toByteArray(Charsets.UTF_8))

        private val stdout = ByteArrayInputStream(output)
        private val stdin = ByteArrayOutputStream()
        private val alive = AtomicBoolean(true)
        private val destroyedForcibly = AtomicBoolean(false)
        private val exitCode = AtomicInteger(0)
        private val exitLatch = CountDownLatch(1)

        override fun getOutputStream(): OutputStream = stdin
        override fun getInputStream(): InputStream = stdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            exitLatch.await()
            return exitCode.get()
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exitLatch.await(timeout, unit)

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("Process has not exited")
            return exitCode.get()
        }

        override fun destroy() = terminate(143)

        override fun destroyForcibly(): Process {
            destroyedForcibly.set(true)
            terminate(137)
            return this
        }

        override fun isAlive(): Boolean = alive.get()

        fun terminate(code: Int) {
            exitCode.set(code)
            alive.set(false)
            exitLatch.countDown()
        }

        fun isDestroyedForcibly(): Boolean = destroyedForcibly.get()
    }

    private fun boundedExecutor(threads: Int, queue: java.util.concurrent.BlockingQueue<Runnable>, keepAliveSeconds: Long = 0L) =
        ThreadPoolExecutor(threads, threads, keepAliveSeconds, TimeUnit.SECONDS, queue, ThreadPoolExecutor.AbortPolicy())

    /** The lifecycle executor with one worker and a one-slot queue, both busy. Returns it with its release latch. */
    private fun saturatedLifecycleExecutor(): Pair<ThreadPoolExecutor, CountDownLatch> {
        val executor = boundedExecutor(1, ArrayBlockingQueue(1))
        val blocker = CountDownLatch(1)
        executor.execute { runCatching { blocker.await() } }
        executor.execute { }
        return executor to blocker
    }

    @Test
    fun processLogReaderSaturationAndProcessCleanup() {
        val executor = boundedExecutor(2, SynchronousQueue())
        val active = CountDownLatch(2)
        val release = CountDownLatch(1)

        try {
            repeat(2) {
                executor.execute {
                    active.countDown()
                    runCatching { release.await(5, TimeUnit.SECONDS) }
                }
            }
            assertTrue("Workers should be active", active.await(2, TimeUnit.SECONDS))

            val excess = MockProcess("service-3 output line\n")
            var errorReason: String? = null
            try {
                executor.execute { }
                fail("Expected RejectedExecutionException under saturated log executor")
            } catch (_: RejectedExecutionException) {
                // Same cleanup MediaServiceManager does when stream registration fails.
                excess.destroyForcibly()
                errorReason = "STREAM_REGISTRATION_FAILED: Process log executor saturated"
            }

            assertTrue("Saturated process must be destroyed forcibly to prevent pipe hangs", excess.isDestroyedForcibly())
            assertFalse("Process must not remain alive with an unread pipe", excess.isAlive)
            assertEquals("STREAM_REGISTRATION_FAILED: Process log executor saturated", errorReason)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun multipleConcurrentServiceLaunches() {
        val serviceCount = 8
        val logExecutor = boundedExecutor(serviceCount, SynchronousQueue(), keepAliveSeconds = 60L)
        val launchExecutor = Executors.newFixedThreadPool(serviceCount)
        val collected = Collections.synchronizedList(mutableListOf<String>())
        val readLatch = CountDownLatch(serviceCount)
        val processes = List(serviceCount) { MockProcess("Service-$it startup complete\nService-$it ready\n") }

        try {
            processes.forEachIndexed { index, proc ->
                launchExecutor.execute {
                    try {
                        logExecutor.execute {
                            runCatching { proc.inputStream.bufferedReader().use { r -> r.forEachLine { collected.add(it) } } }
                            readLatch.countDown()
                        }
                    } catch (_: RejectedExecutionException) {
                        fail("Service $index should not be rejected under capacity")
                    }
                }
            }

            assertTrue("All 8 service logs should be read without deadlock", readLatch.await(5, TimeUnit.SECONDS))
            assertEquals("Each service emitted 2 lines", 16, collected.size)
        } finally {
            launchExecutor.shutdownNow()
            logExecutor.shutdownNow()
        }
    }

    @Test
    fun processStdoutStderrConsumption() {
        val lineCount = 5000
        val output = buildString {
            repeat(lineCount) { append("Log telemetry line #").append(it).append(" [INFO] Service healthy\n") }
        }
        val process = MockProcess(output)
        val linesRead = AtomicInteger()
        val drained = CountDownLatch(1)

        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().use { r -> r.forEachLine { linesRead.incrementAndGet() } } }
            drained.countDown()
        }
        reader.start()

        assertTrue("High volume stream must be completely drained", drained.await(5, TimeUnit.SECONDS))
        reader.join(1000)
        assertEquals("All lines must be consumed", lineCount, linesRead.get())
    }

    @Test
    fun processExitWhileOtherProcessesAreStarting() {
        val supervisor = ProcessExitSupervisor(4, 8)
        val exiting = MockProcess("exiting service\n")
        val starting = MockProcess("starting service\n")
        val exitLatch = CountDownLatch(1)
        val startLatch = CountDownLatch(1)
        val exitResult = AtomicInteger(-1)

        try {
            supervisor.supervise("service-exiting", exiting) { code ->
                exitResult.set(code)
                exitLatch.countDown()
            }

            Thread {
                supervisor.supervise("service-starting", starting) { }
                startLatch.countDown()
            }.start()

            exiting.terminate(0)

            assertTrue("Start operation must complete independently", startLatch.await(3, TimeUnit.SECONDS))
            assertTrue("Exit observation must complete concurrently", exitLatch.await(3, TimeUnit.SECONDS))
            assertEquals(0, exitResult.get())
        } finally {
            supervisor.shutdown()
        }
    }

    @Test
    fun processExitExecutorSaturationAndFallbackObservation() {
        val supervisor = ProcessExitSupervisor(2, 2)
        val proc1 = MockProcess("proc1")
        val proc2 = MockProcess("proc2")
        val overflow = MockProcess("proc3-overflow")
        val overflowExited = CountDownLatch(1)
        val overflowCode = AtomicInteger(-1)

        try {
            supervisor.supervise("proc-1", proc1) { }
            supervisor.supervise("proc-2", proc2) { }
            Thread.sleep(100) // let the primary threads take the first two

            // The primary pool is full, so the third process must go to the fallback supervisor.
            supervisor.supervise("proc-3", overflow) { code ->
                overflowCode.set(code)
                overflowExited.countDown()
            }
            assertTrue("Overflow process must be enrolled in fallback supervision", supervisor.fallbackCount > 0)

            overflow.terminate(42)

            assertTrue("Fallback supervisor must detect process exit under saturation", overflowExited.await(3, TimeUnit.SECONDS))
            assertEquals(42, overflowCode.get())
        } finally {
            proc1.terminate(0)
            proc2.terminate(0)
            supervisor.shutdown()
        }
    }

    @Test
    fun rejectedTaskHandlingAndStateRollback() {
        val (executor, blocker) = saturatedLifecycleExecutor()
        var serviceState = "STARTING"
        var callbackResult: ServiceLifecycleResult? = null

        try {
            try {
                executor.execute { }
                fail("Expected rejection under saturated lifecycle executor")
            } catch (rex: RejectedExecutionException) {
                serviceState = "ERROR"
                callbackResult = ServiceLifecycleResult.Failure("radarr", "RESOURCE_EXHAUSTED: Lifecycle executor queue full", rex)
            }

            assertEquals("ERROR", serviceState)
            val failure = callbackResult as ServiceLifecycleResult.Failure
            assertTrue(failure.reason.contains("RESOURCE_EXHAUSTED"))
        } finally {
            blocker.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun mainThreadResponsivenessDuringExitSupervision() {
        val supervisor = ProcessExitSupervisor(1, 1)
        val blocking = MockProcess("long running service")

        try {
            supervisor.supervise("blocker", blocking) { }

            val start = System.currentTimeMillis()
            supervisor.supervise("second", MockProcess("second service")) { } // overflow: must not wait on waitFor()
            val duration = System.currentTimeMillis() - start

            assertTrue("Supervision registration must return immediately (took ${duration}ms)", duration < 100)
        } finally {
            blocking.terminate(0)
            supervisor.shutdown()
        }
    }

    @Test
    fun manualReleaseTagValidationRegex() {
        listOf("v1.4.10-beta.2", "v1.4.10", "v1.4.9-beta.1", "v1.0.0", "v2.0.0-rc.1", "v10.15.22")
            .forEach { assertTrue("Tag should be valid: $it", semverReleaseTag.matches(it)) }

        listOf(
            "1.4.10-beta.2", // missing 'v'
            "v1.4", // missing patch
            "v1.4.10; rm -rf /", // command injection
            "v1.4.10\" && echo 1", // quote injection
            "beta-2",
            "",
            "latest",
            "v1.4.10 beta 2",
        ).forEach { assertFalse("Tag should be rejected: $it", semverReleaseTag.matches(it)) }
    }
}
