package com.medram.aurelserver.services

import java.util.Locale

/**
 * The audio (dubs) and subtitle languages of a release, read from its title, its file names and the text of its page
 * on the site. Languages are ISO 639-1 codes; [multiAudio] / [multiSubs] mark releases that only say "multi".
 */
internal data class ReleaseLanguages(
    val audio: Set<String> = emptySet(),
    val subs: Set<String> = emptySet(),
    val multiAudio: Boolean = false,
    val multiSubs: Boolean = false,
    val hardSubs: Boolean = false,
) {
    val isEmpty: Boolean get() = audio.isEmpty() && subs.isEmpty() && !multiAudio && !multiSubs && !hardSubs

    operator fun plus(o: ReleaseLanguages) = ReleaseLanguages(audio + o.audio, subs + o.subs,
        multiAudio || o.multiAudio, multiSubs || o.multiSubs, hardSubs || o.hardSubs)

    /** Every language it has, spoken or written. */
    val all: Set<String> get() = audio + subs

    companion object {
        private val WORDS: Map<String, String> = mapOf(
            "arabic" to "ar", "ara" to "ar", "arab" to "ar", "english" to "en", "eng" to "en",
            "french" to "fr", "fre" to "fr", "fra" to "fr", "truefrench" to "fr", "japanese" to "ja", "jap" to "ja", "jpn" to "ja",
            "spanish" to "es", "spa" to "es", "esp" to "es", "castellano" to "es", "latino" to "es",
            "german" to "de", "ger" to "de", "deu" to "de", "italian" to "it", "ita" to "it",
            "portuguese" to "pt", "por" to "pt", "brazilian" to "pt", "russian" to "ru", "rus" to "ru",
            "hindi" to "hi", "hin" to "hi", "turkish" to "tr", "tur" to "tr", "korean" to "ko", "kor" to "ko",
            "chinese" to "zh", "chi" to "zh", "chs" to "zh", "cht" to "zh", "mandarin" to "zh", "cantonese" to "zh",
            "persian" to "fa", "farsi" to "fa", "urdu" to "ur", "indonesian" to "id", "malay" to "ms", "thai" to "th",
            "vietnamese" to "vi", "polish" to "pl", "pol" to "pl", "dutch" to "nl", "swedish" to "sv", "greek" to "el",
            "hebrew" to "he", "tamil" to "ta", "telugu" to "te", "bengali" to "bn", "ukrainian" to "uk", "ukr" to "uk",
            "czech" to "cs", "hungarian" to "hu", "romanian" to "ro", "danish" to "da", "norwegian" to "no", "finnish" to "fi",
        )
        private val SUB_WORDS = setOf("sub", "subs", "subbed", "subtitle", "subtitles", "subtitled", "srt", "softsub", "softsubs")
        private val DUB_WORDS = setOf("dub", "dubs", "dubbed", "dubbing", "audio")
        private val SUB_EXT = setOf("srt", "ass", "ssa", "vtt", "sub", "sup", "idx")
        private val AUDIO_EXT = setOf("mka", "ac3", "eac3", "dts", "aac", "flac", "opus", "m4a")
        private val ISO2 = Locale.getISOLanguages().toSet()

        private fun tokens(s: String) = s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

        /** From a release name: "Show S01 1080p Dual Audio Eng Subs", "[Group] Show - 05 [Multi-Sub]", "ESub", "VOSTFR". */
        fun fromTitle(title: String?): ReleaseLanguages {
            val t = tokens(title ?: return ReleaseLanguages())
            val audio = LinkedHashSet<String>()
            val subs = LinkedHashSet<String>()
            var multiAudio = false
            var multiSubs = false
            var hard = false
            var inSubs = false // after "Subs:" the next languages are subtitles
            for ((i, w) in t.withIndex()) {
                val next = t.getOrNull(i + 1)
                when {
                    w in SUB_WORDS -> { inSubs = true; continue }
                    w == "esub" || w == "esubs" -> subs.add("en")
                    w == "multisub" || w == "multisubs" || (w == "multi" && next != null && next in SUB_WORDS) -> multiSubs = true
                    w == "multi" || w == "dual" || w == "multiaudio" || w == "dualaudio" -> multiAudio = true
                    w == "vostfr" -> subs.add("fr")
                    w == "hardsub" || w == "hardsubs" || w == "hardcoded" || w == "hc" -> hard = true
                    w in WORDS -> {
                        val code = WORDS.getValue(w)
                        if (inSubs || (next != null && next in SUB_WORDS)) subs.add(code) else audio.add(code)
                        continue // a list of languages keeps the subtitle context
                    }
                }
                if (w !in DUB_WORDS) inSubs = false
            }
            return ReleaseLanguages(audio, subs, multiAudio, multiSubs, hard)
        }

        /** Language of one file name: the last token that names a language ("Show.05.ara.srt", "3_English.srt", "x.ar.srt"). */
        private fun fileLanguage(name: String): String? {
            val tk = tokens(name.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.'))
            return tk.asReversed().firstNotNullOfOrNull { w -> WORDS[w] ?: w.takeIf { it.length == 2 && it in ISO2 && it != "hd" } }
        }

        /** From the file names inside the torrent: subtitle files and separate audio tracks. */
        fun fromFiles(names: Collection<String>): ReleaseLanguages {
            val audio = LinkedHashSet<String>()
            val subs = LinkedHashSet<String>()
            var unnamedSubs = false
            for (n in names) {
                val ext = n.substringAfterLast('.', "").lowercase(Locale.ROOT)
                when (ext) {
                    in SUB_EXT -> fileLanguage(n)?.let { subs.add(it) } ?: run { unnamedSubs = true }
                    in AUDIO_EXT -> fileLanguage(n)?.let { audio.add(it) }
                }
            }
            return ReleaseLanguages(audio, subs, multiSubs = unnamedSubs && subs.isEmpty())
        }

        private val FILE = Regex("[\\p{L}\\p{N} ._\\-\\[\\]()]{1,200}\\.(srt|ass|ssa|vtt|sup|mka)\\b", RegexOption.IGNORE_CASE)

        /** From the release's page: its file list and lines such as "Subtitles: Arabic, English" or "Audio: Japanese". */
        fun fromPage(text: String?): ReleaseLanguages {
            if (text.isNullOrBlank()) return ReleaseLanguages()
            var out = fromFiles(FILE.findAll(text).map { it.value.trim() }.toList())
            for (line in text.lines()) {
                val l = line.trim()
                if (l.isEmpty() || l.length > 300) continue
                val tk = tokens(l)
                val sub = tk.any { it in SUB_WORDS }
                val spoken = !sub && tk.any { it == "audio" || it == "language" || it == "languages" || it == "dub" || it == "dubbed" }
                if (!sub && !spoken) continue
                val langs = tk.mapNotNull { WORDS[it] }.toSet()
                if (langs.isEmpty()) continue
                out += if (sub) ReleaseLanguages(subs = langs) else ReleaseLanguages(audio = langs)
            }
            return out
        }
    }
}
