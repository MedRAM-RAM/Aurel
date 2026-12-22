package com.medram.aurelserver.diagnostics

import android.app.ActivityManager
import android.content.Context

/** How much of the phone's memory is in use, as Android reports it. */
object DiagnosticsOptimizer {

    data class RamHealthInfo(val totalBytes: Long, val availBytes: Long, val usedBytes: Long, val isLowMemory: Boolean) {
        val usedPercent: Int get() = if (totalBytes > 0) ((usedBytes * 100) / totalBytes).toInt() else 0
    }

    fun getRamHealth(context: Context): RamHealthInfo {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return RamHealthInfo(0L, 0L, 0L, false)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return RamHealthInfo(mi.totalMem, mi.availMem, mi.totalMem - mi.availMem, mi.lowMemory)
    }
}
