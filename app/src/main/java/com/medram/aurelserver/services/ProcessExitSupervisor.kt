package com.medram.aurelserver.services

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated process-exit supervision engine providing guaranteed process termination observation
 * with non-blocking fallback mechanisms.
 *
 * Prevents main-thread blocking by never executing blocking process.waitFor() on caller threads,
 * and maintains continuous termination observation even when the primary worker pool is saturated.
 */
class ProcessExitSupervisor @JvmOverloads constructor(corePoolSize: Int = 4, maxPoolSize: Int = 16) {

    fun interface ExitCallback {
        fun onProcessExit(exitCode: Int)
    }

    private class MonitoredTarget(val process: Process, val callback: ExitCallback)

    private val primaryExecutor = ThreadPoolExecutor(
        corePoolSize,
        maxPoolSize,
        60L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        object : ThreadFactory {
            private val count = AtomicInteger(1)
            override fun newThread(r: Runnable): Thread {
                val t = Thread(r, "Aurel Server-ExitMonitor-" + count.getAndIncrement())
                t.isDaemon = true
                return t
            }
        },
        ThreadPoolExecutor.AbortPolicy()
    )
    private val fallbackTargets = ConcurrentHashMap<String, MonitoredTarget>()
    private val fallbackSignal = Object()

    @Volatile
    private var isRunning = true
    private val fallbackDaemonThread = Thread({ runFallbackSupervisionLoop() }, "Aurel Server-FallbackExitSupervisor")

    init {
        fallbackDaemonThread.isDaemon = true
        fallbackDaemonThread.start()
    }

    /**
     * Supervise process termination. Submits to primary bounded pool; if saturated,
     * immediately enrolls in the non-blocking fallback supervisor daemon.
     * Guaranteed to never block the calling thread or Android main thread.
     */
    fun supervise(serviceId: String, process: Process?, callback: ExitCallback?) {
        if (!isRunning || process == null || callback == null) return

        try {
            primaryExecutor.execute {
                try {
                    val exitCode = process.waitFor()
                    fallbackTargets.remove(serviceId)
                    callback.onProcessExit(exitCode)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        } catch (rex: RejectedExecutionException) {
            // Primary pool is saturated: enroll in fallback supervisor without blocking caller
            Log.w(TAG, "[Supervision] Primary exit executor saturated. Enrolling $serviceId in fallback daemon.")
            enrollInFallback(serviceId, process, callback)
        }
    }

    /** Directly enrolls a process in the non-blocking fallback supervisor. */
    fun enrollInFallback(serviceId: String, process: Process?, callback: ExitCallback?) {
        if (!isRunning || process == null || callback == null) return
        fallbackTargets[serviceId] = MonitoredTarget(process, callback)
        synchronized(fallbackSignal) { fallbackSignal.notifyAll() }
    }

    fun unregister(serviceId: String): Boolean = fallbackTargets.remove(serviceId) != null

    val fallbackCount: Int get() = fallbackTargets.size

    val activePrimaryThreadCount: Int get() = primaryExecutor.activeCount

    fun getPrimaryExecutor(): ExecutorService = primaryExecutor

    private fun runFallbackSupervisionLoop() {
        while (isRunning && !Thread.currentThread().isInterrupted) {
            try {
                if (fallbackTargets.isEmpty()) {
                    synchronized(fallbackSignal) {
                        while (fallbackTargets.isEmpty() && isRunning) {
                            fallbackSignal.wait(5000)
                        }
                    }
                }
                if (!isRunning) break

                for ((id, target) in fallbackTargets) {
                    try {
                        // exitValue() throws IllegalThreadStateException if the process is still running
                        val exitCode = target.process.exitValue()
                        fallbackTargets.remove(id)
                        target.callback.onProcessExit(exitCode)
                    } catch (alive: IllegalThreadStateException) {
                        // Process is still active, continue monitoring
                    } catch (t: Throwable) {
                        Log.e(TAG, "[Fallback] Error inspecting exit value for $id", t)
                    }
                }

                Thread.sleep(200)
            } catch (ie: InterruptedException) {
                break
            }
        }
    }

    fun shutdown() {
        isRunning = false
        primaryExecutor.shutdown()
        synchronized(fallbackSignal) { fallbackSignal.notifyAll() }
        fallbackDaemonThread.interrupt()
        fallbackTargets.clear()
    }

    private companion object {
        const val TAG = "ProcessExitSupervisor"
    }
}
