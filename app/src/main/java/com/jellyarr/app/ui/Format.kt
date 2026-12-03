package com.jellyarr.app.ui

import com.jellyarr.app.I18n
import com.jellyarr.app.util.Fmt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Text and number formatting shared by every service screen (one copy instead of one per tab). */
object F {

    fun tr(s: String?): String = I18n.tr(s ?: "") ?: ""

    /** Translates the template, then fills {0}, {1}... (the Arabic dictionary holds the same template). */
    fun tf(template: String, vararg args: Any?): String {
        var s = tr(template)
        args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
        return s
    }

    fun joinDot(vararg parts: String?): String =
        parts.mapNotNull { it?.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")

    fun orDash(s: String?): String = if (s.isNullOrBlank()) "—" else s

    fun capitalize(s: String?): String =
        if (s.isNullOrEmpty()) "" else s.substring(0, 1).uppercase(Locale.ROOT) + s.substring(1)

    fun size(bytes: Long): String = Fmt.bytes(bytes)

    fun speed(bytesPerSec: Long): String = if (bytesPerSec <= 0) "0 B/s" else Fmt.bytes(bytesPerSec) + "/s"

    /** Release age from minutes: 45m, 6h, 12d. */
    fun ageMinutes(minutes: Double): String = when {
        minutes < 0 || minutes.isNaN() -> ""
        minutes < 60 -> "${minutes.toInt()}m"
        minutes < 2880 -> "${(minutes / 60).toInt()}h"
        else -> "${(minutes / 1440).toInt()}d"
    }

    /** Remaining time from seconds: 45s, 12m, 3h 5m, 2d 4h. */
    fun duration(seconds: Long): String {
        if (seconds < 0) return ""
        if (seconds < 60) return "${seconds}s"
        val m = seconds / 60
        if (m < 60) return "${m}m"
        val h = m / 60
        if (h < 24) return if (m % 60 > 0) "${h}h ${m % 60}m" else "${h}h"
        val d = h / 24
        return if (h % 24 > 0) "${d}d ${h % 24}h" else "${d}d"
    }

    fun runtime(minutes: Int): String = when {
        minutes <= 0 -> ""
        minutes < 60 -> tf("{0} min", minutes)
        else -> "${minutes / 60}h ${minutes % 60}m"
    }

    /** Parses the *arr UTC timestamps ("2026-11-24T21:00:00Z", optional fraction); 0 when absent. */
    fun parseIso(iso: String?): Long {
        if (iso == null || iso.length < 10) return 0L
        return try {
            if (iso.length < 19) {
                utc("yyyy-MM-dd").parse(iso.substring(0, 10))?.time ?: 0L
            } else {
                utc("yyyy-MM-dd'T'HH:mm:ss").parse(iso.substring(0, 19))?.time ?: 0L
            }
        } catch (t: Throwable) {
            0L
        }
    }

    private fun utc(p: String) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    fun dateTime(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))
    fun date(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    fun time(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
    fun dateTime(iso: String?): String = dateTime(parseIso(iso))
    fun date(iso: String?): String = date(parseIso(iso))

    /** "just now", "5 min ago", "3 h ago", "2 d ago", then a date. Future times read "in 3 h". */
    fun relTime(ms: Long): String {
        if (ms <= 0) return ""
        val diff = System.currentTimeMillis() - ms
        val future = diff < 0
        val min = Math.abs(diff) / 60000
        if (min < 1) return tr("just now")
        val v: String = when {
            min < 60 -> tf("{0} min", min)
            min < 60 * 24 -> tf("{0} h", min / 60)
            min < 60 * 24 * 7 -> tf("{0} d", min / 1440)
            else -> return SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(ms))
        }
        return if (future) tf("in {0}", v) else tf("{0} ago", v)
    }

    fun relTime(iso: String?): String = relTime(parseIso(iso))

    /** First line of an error (clients append diagnostics after a newline). */
    fun firstLine(t: Throwable?): String {
        val m = t?.message
        if (m.isNullOrBlank()) return tr(t?.javaClass?.simpleName ?: "Unknown error")
        val nl = m.indexOf('\n')
        return tr(if (nl > 0) m.substring(0, nl) else m)
    }

    fun details(t: Throwable?): String {
        val m = t?.message ?: return ""
        val nl = m.indexOf('\n')
        return if (nl > 0) m.substring(nl + 1).trim() else ""
    }
}
