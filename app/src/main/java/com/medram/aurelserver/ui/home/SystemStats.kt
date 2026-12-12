package com.medram.aurelserver.ui.home

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/** One reading of the phone's load for the Home performance card. */
class PerfSample(
    /** CPU used by the app and its services, 0..100, or -1 before the second reading. */
    val cpuPercent: Int = -1,
    val memUsed: Long = 0,
    val memTotal: Long = 0,
    /** Battery temperature in °C, or null when unknown. */
    val tempC: Float? = null,
    /** Bytes per second over the whole device, or -1 before the second reading. */
    val rxRate: Long = -1,
    val txRate: Long = -1,
    /** The last CPU readings, oldest first. */
    val cpuHistory: List<Int> = emptyList(),
)

/** The incomplete torrents summed into one bar. */
class DownloadTotals(val count: Int, val size: Long, val done: Long, val rate: Long) {
    val fraction: Float get() = if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else 0f
    /** Seconds until everything is done at the current rate, or -1 when nothing moves. */
    val etaSeconds: Long get() = if (rate > 0 && size > done) (size - done) / rate else -1

    companion object {
        /** [items]: (sizeWhenDone, leftUntilDone, rateDownload) of each torrent still downloading. */
        fun of(items: List<Triple<Long, Long, Long>>): DownloadTotals {
            var size = 0L
            var left = 0L
            var rate = 0L
            for ((s, l, r) in items) {
                if (s <= 0) continue
                size += s
                left += l.coerceIn(0, s)
                rate += r.coerceAtLeast(0)
            }
            return DownloadTotals(items.size, size, size - left, rate)
        }
    }
}

/**
 * Reads CPU, memory, temperature and network for the Home performance card. Call [sample] from a background
 * thread every few seconds; rates and CPU come from the difference with the previous call.
 */
class SystemStats(context: Context) {
    private val app = context.applicationContext
    private val clkTck: Long = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1)
    private val cores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private var lastAt = 0L
    private var lastTicks = HashMap<Int, Long>()
    private var lastRx = -1L
    private var lastTx = -1L
    private val history = ArrayDeque<Int>()

    @Synchronized
    fun sample(): PerfSample {
        val now = SystemClock.elapsedRealtime()
        val ticks = processTicks()
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val elapsedMs = now - lastAt

        var cpu = -1
        var rxRate = -1L
        var txRate = -1L
        if (lastAt > 0 && elapsedMs > 0) {
            cpu = cpuPercent(lastTicks, ticks, elapsedMs, clkTck, cores)
            if (rx >= 0 && lastRx >= 0) rxRate = ((rx - lastRx).coerceAtLeast(0) * 1000) / elapsedMs
            if (tx >= 0 && lastTx >= 0) txRate = ((tx - lastTx).coerceAtLeast(0) * 1000) / elapsedMs
        }
        lastAt = now
        lastTicks = ticks
        lastRx = rx
        lastTx = tx
        if (cpu >= 0) {
            history.addLast(cpu)
            while (history.size > HISTORY) history.removeFirst()
        }

        var memUsed = 0L
        var memTotal = 0L
        runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            memTotal = mi.totalMem
            memUsed = mi.totalMem - mi.availMem
        }
        val temp = runCatching {
            val b: Intent? = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val t = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (t == Int.MIN_VALUE) null else t / 10f
        }.getOrNull()

        return PerfSample(cpu, memUsed, memTotal, temp, rxRate, txRate, history.toList())
    }

    /** CPU ticks (user + system) of every process this app can see: the app itself and the services it runs. */
    private fun processTicks(): HashMap<Int, Long> {
        val out = HashMap<Int, Long>()
        val dirs = File("/proc").listFiles() ?: return out
        for (d in dirs) {
            val pid = d.name.toIntOrNull() ?: continue
            val line = runCatching { File(d, "stat").readText() }.getOrNull() ?: continue
            val t = parseStatTicks(line)
            if (t >= 0) out[pid] = t
        }
        return out
    }

    companion object {
        private const val HISTORY = 40

        /** utime + stime from a /proc/<pid>/stat line, or -1. The name (field 2) may hold spaces and parentheses. */
        fun parseStatTicks(line: String): Long {
            val close = line.lastIndexOf(')')
            if (close < 0) return -1
            val f = line.substring(close + 1).trim().split(' ')
            // f[0] is field 3 (state); utime and stime are fields 14 and 15.
            if (f.size < 13) return -1
            val u = f[11].toLongOrNull() ?: return -1
            val s = f[12].toLongOrNull() ?: return -1
            return u + s
        }

        /** Share of all cores used between two readings; processes that ended or started in between are skipped. */
        fun cpuPercent(before: Map<Int, Long>, after: Map<Int, Long>, elapsedMs: Long, clkTck: Long, cores: Int): Int {
            if (elapsedMs <= 0) return 0
            var delta = 0L
            for ((pid, t) in after) {
                val b = before[pid] ?: continue
                if (t > b) delta += t - b
            }
            val busyMs = delta * 1000.0 / clkTck
            return (busyMs * 100.0 / (elapsedMs * cores)).toInt().coerceIn(0, 100)
        }
    }
}
