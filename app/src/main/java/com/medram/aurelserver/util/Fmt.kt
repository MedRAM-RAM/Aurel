package com.medram.aurelserver.util

import java.util.Locale

/** Number formatting shared by every screen (one place instead of a private copy per class). */
object Fmt {
    private val UNITS = arrayOf("KB", "MB", "GB", "TB")

    /** 0 B, 512 B, 1.50 KB, 12.3 MB, 123 GB. */
    @JvmStatic
    fun bytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < UNITS.size - 1) {
            v /= 1024
            i++
        }
        val fmt = if (v >= 100) "%.0f %s" else if (v >= 10) "%.1f %s" else "%.2f %s"
        return String.format(Locale.US, fmt, v, UNITS[i])
    }
}
