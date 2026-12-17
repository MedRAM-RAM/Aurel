package com.medram.aurelserver.services

import java.util.BitSet
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Picks the best-timed subtitles among several candidates for one video, language independent: it compares
 * when each file has text on screen (speech) at 200 ms steps. The reference is the video's own text subtitles
 * when it has any, otherwise the candidates that agree with each other. A candidate that matches the reference
 * clearly better at a constant offset is shifted onto it; one that matches nothing is left out.
 */
object SubtitleTiming {
    const val BIN_MS = 200L
    private const val MAX_LAG_BINS = 300 // 60 s either way
    private const val MIN_CUES = 20
    /** Agreement above chance (0 = random, 1 = identical) a subtitle needs to be kept. */
    const val MIN_SCORE = 0.3

    class Candidate(val id: String, val lang: String, val rank: Int, val text: String)

    class Pick(val candidate: Candidate, val offsetMs: Long, val score: Double) {
        /** The subtitle text with [offsetMs] applied. */
        fun text(): String = if (offsetMs == 0L) candidate.text else shift(candidate.text, offsetMs)
    }

    private class Parsed(val c: Candidate, val cues: List<LongArray>, val bits: BitSet, val count: Int, val hash: Int)

    private val TIME = Pattern.compile("(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})")

    /** Start and end (ms) of every cue of an SRT or WebVTT text. */
    @JvmStatic
    fun parseCues(text: String): List<LongArray> {
        val out = ArrayList<LongArray>()
        for (line in text.lineSequence()) {
            val arrow = line.indexOf("-->")
            if (arrow < 0) continue
            val a = parseTime(line.substring(0, arrow)) ?: continue
            val b = parseTime(line.substring(arrow + 3)) ?: continue
            if (b > a) out.add(longArrayOf(a, b))
        }
        return out
    }

    private fun parseTime(s: String): Long? {
        val m = TIME.matcher(s)
        if (!m.find()) return null
        val h = m.group(1)?.toLong() ?: 0L
        val frac = m.group(4)!!
        val ms = frac.toLong() * when (frac.length) { 1 -> 100; 2 -> 10; else -> 1 }
        return ((h * 60 + m.group(2)!!.toLong()) * 60 + m.group(3)!!.toLong()) * 1000 + ms
    }

    private fun fmt(ms: Long, hours: Boolean, sep: Char): String {
        val t = maxOf(0L, ms)
        val h = t / 3_600_000
        val m = t / 60_000 % 60
        val s = t / 1000 % 60
        val f = t % 1000
        val body = String.format(java.util.Locale.ROOT, "%02d:%02d%c%03d", m, s, sep, f)
        return if (hours || h > 0) String.format(java.util.Locale.ROOT, "%02d:", h) + body else body
    }

    /** Moves every cue time of an SRT / WebVTT text by [offsetMs] (times below zero become zero). */
    @JvmStatic
    fun shift(text: String, offsetMs: Long): String {
        val sb = StringBuilder(text.length + 64)
        var first = true
        for (line in text.split('\n')) {
            if (!first) sb.append('\n')
            first = false
            if (!line.contains("-->")) {
                sb.append(line)
                continue
            }
            val m = TIME.matcher(line)
            var last = 0
            while (m.find()) {
                sb.append(line, last, m.start())
                val v = parseTime(m.group())!! + offsetMs
                val sep = line[m.start(4) - 1]
                sb.append(fmt(v, m.group(1) != null, sep))
                last = m.end()
            }
            sb.append(line, last, line.length)
        }
        return sb.toString()
    }

    private fun bits(cues: List<LongArray>): BitSet {
        val b = BitSet()
        for (c in cues) {
            val from = (c[0] / BIN_MS).toInt()
            val to = ((c[1] + BIN_MS - 1) / BIN_MS).toInt()
            if (to > from) b.set(from, to)
        }
        return b
    }

    private fun overlap(a: BitSet, b: BitSet, lag: Int): Int {
        // lag > 0: b is moved earlier by lag bins; lag < 0: later
        val x: BitSet
        val y: BitSet
        if (lag >= 0) {
            x = a
            y = b.get(lag, maxOf(lag, b.length()))
        } else {
            x = a.get(-lag, maxOf(-lag, a.length()))
            y = b
        }
        val r = x.clone() as BitSet
        r.and(y)
        return r.cardinality()
    }

    /** Agreement of [a] and [b] (b moved by [lag] bins) above chance: 0 random, 1 identical. */
    private fun score(a: Parsed, b: Parsed, lag: Int, bins: Int): Double {
        val ca = a.bits.cardinality().toDouble()
        val cb = b.bits.cardinality().toDouble()
        if (ca == 0.0 || cb == 0.0 || bins <= 0) return 0.0
        val cos = overlap(a.bits, b.bits, lag) / sqrt(ca * cb)
        val chance = sqrt((ca / bins) * (cb / bins)).coerceAtMost(0.99)
        return ((cos - chance) / (1 - chance)).coerceIn(-1.0, 1.0)
    }

    /** Best lag of [b] onto [a] within a minute and its score. */
    private fun bestLag(a: Parsed, b: Parsed, bins: Int): Pair<Int, Double> {
        var best = 0
        var bestScore = score(a, b, 0, bins)
        for (lag in -MAX_LAG_BINS..MAX_LAG_BINS) {
            if (lag == 0) continue
            val s = score(a, b, lag, bins)
            if (s > bestScore + 1e-9 || (abs(s - bestScore) < 1e-9 && abs(lag) < abs(best))) {
                best = lag
                bestScore = s
            }
        }
        return best to bestScore
    }

    private fun parse(c: Candidate): Parsed? {
        val cues = parseCues(c.text)
        if (cues.size < MIN_CUES) return null
        val norm = c.text.replace(Regex("\\s+"), " ").trim()
        return Parsed(c, cues, bits(cues), cues.size, norm.hashCode())
    }

    /**
     * Chooses up to `slots[lang]` subtitles per language. [references] are the video's own text subtitles (any
     * language); [runtimeMs] (0 = unknown) drops files that end far after the video or stop before its middle.
     */
    @JvmStatic
    fun choose(candidates: List<Candidate>, references: List<String>, runtimeMs: Long, slots: Map<String, Int>): List<Pick> {
        val parsed = ArrayList<Parsed>()
        val seen = HashSet<Int>()
        for (c in candidates.sortedBy { it.rank }) {
            if ((slots[c.lang] ?: 0) <= 0) continue
            val p = parse(c) ?: continue
            val end = p.cues.maxOf { it[1] }
            if (runtimeMs > 0 && (end > runtimeMs + 120_000 || end < runtimeMs / 2)) continue
            if (!seen.add(p.hash)) continue // the same file from another source
            parsed.add(p)
        }
        if (parsed.isEmpty()) return emptyList()
        val refs = references.mapNotNull { parse(Candidate("ref", "", 0, it)) }
        val lastBin = (maxOf(
            if (runtimeMs > 0) runtimeMs else 0L,
            parsed.maxOf { p -> p.cues.maxOf { it[1] } },
        ) / BIN_MS).toInt() + 1
        val bonus = { p: Parsed -> 0.02 * (1.0 - p.c.rank.toDouble() / (candidates.size + 1)) }

        val anchor: Parsed
        val scored = HashMap<Parsed, Pair<Int, Double>>()
        if (refs.isNotEmpty()) {
            anchor = refs.maxByOrNull { it.count }!!
        } else if (parsed.size == 1) {
            return listOf(Pick(parsed[0].c, 0, 1.0))
        } else {
            // the candidate the others agree with most
            val consensus = parsed.associateWith { p ->
                parsed.filter { it !== p }.map { score(p, it, 0, lastBin) }.sortedDescending().take(2).average()
            }
            anchor = parsed.maxByOrNull { consensus[it]!! + bonus(it) }!!
            if (consensus[anchor]!! < MIN_SCORE) {
                // nothing agrees: timing cannot be checked, keep only the addon's first choice per language
                return parsed.groupBy { it.c.lang }.values.map { Pick(it.minByOrNull { p -> p.c.rank }!!.c, 0, 0.0) }
            }
            scored[anchor] = 0 to consensus[anchor]!!
        }
        for (p in parsed) {
            if (p === anchor) continue
            val zero = score(anchor, p, 0, lastBin)
            val (lag, at) = bestLag(anchor, p, lastBin)
            scored[p] = if (lag != 0 && at >= 0.45 && at >= zero + 0.15) lag to at else 0 to zero
        }
        val out = ArrayList<Pick>()
        for ((lang, list) in parsed.groupBy { it.c.lang }) {
            val n = slots[lang] ?: 0
            list.filter { (scored[it]?.second ?: 0.0) >= MIN_SCORE }
                .sortedByDescending { scored[it]!!.second + bonus(it) }
                .take(n)
                .forEach { out.add(Pick(it.c, -scored[it]!!.first * BIN_MS, scored[it]!!.second)) }
        }
        return out
    }
}
