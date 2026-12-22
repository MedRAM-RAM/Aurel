package com.medram.aurelserver.ui

import com.medram.aurelserver.I18n
import com.medram.aurelserver.util.Fmt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Text and number formatting shared by every service screen (one copy instead of one per tab). */
object F {

    fun tr(s: String?): String = I18n.displayText(I18n.tr(s))

    /** Translates the template, then fills {0}, {1}... (the Arabic dictionary holds the same template). */
    fun tf(template: String, vararg args: Any?): String {
        var s = I18n.tr(template)
        args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
        return I18n.displayText(if (I18n.isArabic()) com.medram.aurelserver.ArabicCounts.fix(SPLIT.replace(s, "$1")) else s)
    }

    /** "11" and "23" of "11/23" isolated one by one would swap sides. */
    private val SPLIT = Regex("""\u2069( ?[/:–-] ?)\u2066""")

    /**
     * "Radarr · running · 2 GB". In Arabic the Latin parts are isolated, so a name at the start does not turn the order
     * of the whole line around. The Arabic parts are not: isolates inside a right-to-left line give nested levels, whose
     * runs Android up to 14 puts in the wrong order.
     */
    fun joinDot(vararg parts: String?): String {
        val list = parts.mapNotNull { it?.trim() }.filter { it.isNotEmpty() }
        return if (list.size < 2 || !I18n.isArabic()) list.joinToString(" · ") else list.joinToString(" · ") { I18n.isolate(it) }
    }

    fun orDash(s: String?): String = if (s.isNullOrBlank()) "—" else s

    fun capitalize(s: String?): String =
        if (s.isNullOrEmpty()) "" else s.substring(0, 1).uppercase(Locale.ROOT) + s.substring(1)

    fun size(bytes: Long): String = Fmt.bytes(bytes)

    fun speed(bytesPerSec: Long): String = if (bytesPerSec <= 0) "0 B/s" else Fmt.bytes(bytesPerSec) + "/s"

    /** Release age from minutes: 45m, 6h, 12d. */
    fun ageMinutes(minutes: Double): String = when {
        minutes < 0 || minutes.isNaN() -> ""
        minutes < 60 -> I18n.tr("${minutes.toInt()}m")
        minutes < 2880 -> I18n.tr("${(minutes / 60).toInt()}h")
        else -> I18n.tr("${(minutes / 1440).toInt()}d")
    }

    /** Remaining time from seconds: 45s, 12m, 3h 5m, 2d 4h. */
    fun duration(seconds: Long): String = I18n.tr(span(seconds))

    private fun span(seconds: Long): String {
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
        else -> duration(minutes * 60L)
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

    /**
     * A date the way the app's language writes it (not the phone's, when they differ), in the digits every other number
     * of the app has: "6 ديسمبر 2025", not "٦ ديسمبر ٢٠٢٥" beside "2.4 MB".
     */
    private fun written(skeleton: String, d: Date): String {
        val app = I18n.currentLanguage()
        val locale = Locale.getDefault().takeIf { it.language == app } ?: Locale(app)
        val pattern = try { android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton) } catch (_: Throwable) { null }
        return SimpleDateFormat(pattern ?: "d MMM yyyy", locale).format(d)
            .map { if (it.isDigit()) '0' + Character.getNumericValue(it) else it }.joinToString("")
    }

    fun dateTime(ms: Long): String = if (ms <= 0) "" else joinDot(written("dMMMyyyy", Date(ms)), time(ms))
    fun date(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    fun time(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
    fun dateTime(iso: String?): String = dateTime(parseIso(iso))
    fun date(iso: String?): String = date(parseIso(iso))

    /** A typed number, also with Arabic, Persian or Hindi digits and a decimal comma; null when it is none. */
    fun decimal(text: String): Double? = text.trim().map { c ->
        val digit = Character.digit(c, 10)
        if (digit >= 0) '0' + digit else if (c == ',' || c == '٫') '.' else c
    }.joinToString("").toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Release dates are calendar days: the yyyy-MM-dd part is written without shifting time zones. "Sat, 6 Dec 2025". */
    fun day(iso: String?): String = calendarDay(iso, "EEEdMMMyyyy")

    /** "6 Dec", for a recent or a near day. */
    fun shortDay(iso: String?): String = calendarDay(iso, "dMMM")

    private fun calendarDay(iso: String?, skeleton: String): String {
        if (iso == null || iso.length < 10) return ""
        return try {
            written(skeleton, SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso.substring(0, 10)) ?: return "")
        } catch (t: Throwable) {
            ""
        }
    }

    /** .NET TimeSpan ("1.02:03:04" / "00:12:34") to "1d 2h" / "12m". */
    fun timeSpan(ts: String?): String {
        if (ts.isNullOrEmpty()) return ""
        return try {
            var days = 0
            var rest: String = ts
            val dot = ts.indexOf('.')
            val colon = ts.indexOf(':')
            if (dot > 0 && (colon < 0 || dot < colon)) {
                days = ts.substring(0, dot).toInt()
                rest = ts.substring(dot + 1)
            }
            val p = rest.split(":")
            val h = p.getOrNull(0)?.toIntOrNull() ?: 0
            val m = p.getOrNull(1)?.toIntOrNull() ?: 0
            when {
                days > 0 -> I18n.tr("${days}d ${h}h")
                h > 0 -> I18n.tr("${h}h ${m}m")
                else -> I18n.tr("${maxOf(1, m)}m")
            }
        } catch (t: Throwable) {
            ""
        }
    }

    /** "just now", "5 min ago", "3 h ago", "2 d ago", then a date. Future times read "in 5 min", "in 3 h"... */
    fun relTime(ms: Long): String {
        if (ms <= 0) return ""
        val diff = System.currentTimeMillis() - ms
        val future = diff < 0
        val min = Math.abs(diff) / 60000
        if (min < 1) return tr("just now")
        return when {
            min < 60 -> tf(if (future) "in {0} min" else "{0} min ago", min)
            min < 60 * 24 -> tf(if (future) "in {0} h" else "{0} h ago", min / 60)
            min < 60 * 24 * 7 -> tf(if (future) "in {0} d" else "{0} d ago", min / 1440)
            else -> written("dMMMyyyy", Date(ms))
        }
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
