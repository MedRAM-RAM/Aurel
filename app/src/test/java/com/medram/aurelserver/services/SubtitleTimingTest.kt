package com.medram.aurelserver.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.Random

class SubtitleTimingTest {
    private val runtime = 40 * 60_000L

    /** Cues of a fake 40-minute episode: random speech and pauses from [seed]. */
    private fun cues(seed: Long, untilMs: Long = runtime - 60_000): List<LongArray> {
        val r = Random(seed)
        val out = ArrayList<LongArray>()
        var t = 5_000L
        while (t < untilMs) {
            val len = 800L + r.nextInt(3500)
            out.add(longArrayOf(t, t + len))
            t += len + 300 + r.nextInt(6000)
        }
        return out
    }

    private fun srt(cues: List<LongArray>, offset: Long = 0, jitter: Long = 0, seed: Long = 1): String {
        val r = Random(seed)
        fun f(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            val j = if (jitter > 0) r.nextInt((2 * jitter).toInt()) - jitter else 0
            sb.append(i + 1).append('\n')
                .append(f(maxOf(0, c[0] + offset + j))).append(" --> ").append(f(c[1] + offset + j)).append('\n')
                .append("line ").append(i).append(' ').append(seed).append("\n\n")
        }
        return sb.toString()
    }

    private val speech = cues(42)

    @Test fun keepsSyncedShiftsOffsetAndDropsUnrelatedAndPartial() {
        val ref = srt(speech, seed = 99)
        val picks = SubtitleTiming.choose(
            listOf(
                SubtitleTiming.Candidate("synced", "ara", 0, srt(speech, jitter = 150, seed = 2)),
                SubtitleTiming.Candidate("late", "ara", 1, srt(speech, offset = 5_000, seed = 3)),
                SubtitleTiming.Candidate("other", "ara", 2, srt(cues(7), seed = 4)),
                SubtitleTiming.Candidate("partial", "ara", 3, srt(speech.filter { it[1] < runtime / 3 }, seed = 5)),
            ),
            listOf(ref), runtime, mapOf("ara" to 5),
        )
        val ids = picks.map { it.candidate.id }
        assertTrue(ids.contains("synced"))
        assertTrue(ids.contains("late"))
        assertFalse(ids.contains("other"))
        assertFalse(ids.contains("partial"))
        assertEquals(0L, picks.first { it.candidate.id == "synced" }.offsetMs)
        val late = picks.first { it.candidate.id == "late" }
        assertTrue("offset ${late.offsetMs}", kotlin.math.abs(late.offsetMs + 5_000) <= 200)
        // the shifted text now starts where the reference does
        assertTrue(kotlin.math.abs(speech[0][0] - SubtitleTiming.parseCues(late.text())[0][0]) <= 200)
    }

    @Test fun withoutReferenceTheAgreeingFilesWin() {
        val picks = SubtitleTiming.choose(
            listOf(
                SubtitleTiming.Candidate("odd", "eng", 0, srt(cues(8), seed = 1)),
                SubtitleTiming.Candidate("a", "eng", 1, srt(speech, jitter = 100, seed = 2)),
                SubtitleTiming.Candidate("b", "ara", 2, srt(speech, jitter = 100, seed = 3)),
                SubtitleTiming.Candidate("c", "ara", 3, srt(speech, jitter = 100, seed = 4)),
            ),
            emptyList(), runtime, mapOf("eng" to 5, "ara" to 5),
        )
        val ids = picks.map { it.candidate.id }.toSet()
        assertEquals(setOf("a", "b", "c"), ids)
    }

    @Test fun respectsSlotsAndDropsDuplicates() {
        val same = srt(speech, seed = 2)
        val picks = SubtitleTiming.choose(
            listOf(
                SubtitleTiming.Candidate("1", "ara", 0, same),
                SubtitleTiming.Candidate("dup", "ara", 1, same),
                SubtitleTiming.Candidate("2", "ara", 2, srt(speech, jitter = 100, seed = 3)),
                SubtitleTiming.Candidate("3", "ara", 3, srt(speech, jitter = 100, seed = 4)),
                SubtitleTiming.Candidate("fre", "fre", 4, srt(speech, jitter = 100, seed = 5)),
            ),
            listOf(srt(speech, seed = 9)), runtime, mapOf("ara" to 2, "fre" to 0),
        )
        assertEquals(2, picks.size)
        assertTrue(picks.none { it.candidate.id == "dup" || it.candidate.lang == "fre" })
    }

    @Test fun singleCandidateIsKept() {
        val picks = SubtitleTiming.choose(
            listOf(SubtitleTiming.Candidate("only", "ara", 0, srt(speech))), emptyList(), runtime, mapOf("ara" to 5),
        )
        assertEquals(listOf("only"), picks.map { it.candidate.id })
    }

    @Test fun shiftKeepsFormat() {
        assertEquals("1\n00:00:02,500 --> 00:00:04,000\nHi",
            SubtitleTiming.shift("1\n00:00:01,000 --> 00:00:02,500\nHi", 1_500))
        assertEquals("00:00.000 --> 00:01.000 line",
            SubtitleTiming.shift("00:01.000 --> 00:03.000 line", -2_000))
        assertEquals(listOf(61_500L, 62_000L), SubtitleTiming.parseCues("00:01:01.5 --> 00:01:02.000").first().toList())
    }

    @Test fun languages() {
        assertEquals("fre", MediaLanguages.normalize("fra"))
        assertEquals("fre", MediaLanguages.normalize("fr"))
        assertEquals("ger", MediaLanguages.normalize("de-DE"))
        assertEquals("ara", MediaLanguages.normalize("ARA"))
        assertEquals(null, MediaLanguages.normalize("xx"))
        assertEquals("ar", MediaLanguages.fileCode("ara"))
        assertEquals("fil", MediaLanguages.fileCode("fil"))
        assertEquals(listOf("ara", "eng"), MediaLanguages.parseList("ar, eng ,ara,zz"))
        val en = MediaLanguages.sorted(Locale.ENGLISH).map { it.name(Locale.ENGLISH) }
        assertEquals("Afrikaans", en.first())
        assertEquals(en.sortedWith(java.text.Collator.getInstance(Locale.ENGLISH)), en)
        assertEquals("pt-BR", MediaLanguages.metadataByTag("pt-br")?.tag)
        assertEquals("ar", MediaLanguages.metadataByTag("ar")?.tag)
    }
}
