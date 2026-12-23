package com.medram.aurelserver.services

import org.json.JSONObject
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

/**
 * Which title of the library a release or a file is named after. Radarr and Sonarr want the exact name and the exact year,
 * so they miss about one film in eight (measured on YTS): a working title, another spelling, a year that is one off. This
 * looks at every name the service knows for a title, and says how close it is instead of only yes or no.
 */
object TitleMatch {

    /** A title of the library: the name that is shown, and all the names it is known by. */
    class Title(@JvmField val id: Int, @JvmField val title: String, @JvmField val year: Int, @JvmField val names: List<String>) {
        /** The name in Latin letters when [title] has none (Radarr answers in the library's language): releases use that one. */
        val latin: String get() = if (LATIN.containsMatchIn(title)) "" else names.firstOrNull { LATIN.containsMatchIn(it) }.orEmpty()
    }

    /**
     * One way to read a release name: the title's words, and the year behind them (0 = none). With [number] the year was read
     * as a part of the name, so it fits only titles that have it in theirs.
     */
    class Reading(@JvmField val words: List<String>, @JvmField val year: Int, @JvmField val number: String? = null)

    /** A movie or series as Radarr / Sonarr describe it. The folder carries the English name when the rest is translated. */
    fun title(o: JSONObject): Title {
        val year = o.optInt("year", 0)
        val folder = o.optString("path", "").trimEnd('/').substringAfterLast('/')
        val names = listOf(o.optString("title", ""), o.optString("originalTitle", ""), folder.replace(BRACES, "")) +
            o.optJSONArray("alternateTitles").rows().map { it.optString("title", "") }
        return Title(o.optInt("id", 0), o.optString("title", ""), year, names.map { undated(it, year) }.filter { key(it).isNotEmpty() }.distinctBy { key(it) })
    }

    /** "Name (2024)" without its own year; a year that belongs to the name ("Blade Runner 2049") stays. */
    private fun undated(name: String, year: Int): String =
        LAST_YEAR.find(name.trim())?.takeIf { it.groupValues[2].toInt() == year && it.groupValues[1].isNotBlank() }?.groupValues?.get(1)?.trim() ?: name.trim()

    // ---- reading a release name

    private val LATIN = Regex("[A-Za-z]")
    private val BRACES = Regex("""[\[{][^\]}]*[\]}]""")
    private val LAST_YEAR = Regex("""^(.*?)[\s(]*\b((?:19|20)\d{2})\)?$""")
    private val YEAR = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")

    /** Names of sites and groups in front of the title: "[ www.Site.org ] - ", "[Group] ". */
    private val SITE = Regex("""^\s*(?:\[[^\]]*\]|www\.\S+)[\s\-_.]*""", RegexOption.IGNORE_CASE)

    /** Where the title surely ends: the episode ("S01E02", "1x02", " - 05"), the resolution, the source or the codec. */
    private val END = Regex(
        """(?<=\s-\s)(?:\d{2,3}|1[0-8]\d\d)(?:v\d)?(?!\S)|(?<![\p{L}\d])(?:s\d{1,2}(?:[\s._-]?e\d{1,4})*|\d{1,2}x\d{2,3}|season[\s._]\d+|\d{4}[\s.]\d{2}[\s.]\d{2}|(?:2160|1080|720|576|540|480)[pi]|4k|uhd|""" +
            """web(?:[\s._-]?(?:dl|rip))?|blu[\s._-]?ray|bd[\s._-]?rip|br[\s._-]?rip|hd[\s._-]?rip|dvd(?:[\s._-]?rip)?|hdtv|hdcam|camrip|telesync|hdts|""" +
            """[xh][\s._]?26[45]|hevc|av1|xvid|divx|\d{8,}p?)(?![\p{L}\d])""", RegexOption.IGNORE_CASE)

    private val VIDEO = Regex("""\.(?:mkv|mp4|avi|m4v|mov|wmv|ts|m2ts|webm|mpg|mpeg)$""", RegexOption.IGNORE_CASE)

    /**
     * The ways to read [release], the likeliest first: with its last year as the year, then with it as a part of the name
     * ("Wonder Woman 1984"), each once more for every name around "AKA".
     */
    fun read(release: String): List<Reading> {
        var s = VIDEO.replace(release.substringAfterLast('/'), "")
        while (true) s = SITE.replaceFirst(s, "").takeIf { it.isNotBlank() && it != s } ?: break
        val end = END.findAll(s).firstOrNull { it.range.first > 0 }?.range?.first ?: s.length
        val head = s.substring(0, end)
        val newest = Calendar.getInstance().get(Calendar.YEAR) + 1
        val year = YEAR.findAll(head).lastOrNull { it.range.first > 0 && it.value.toInt() <= newest && words(head.substring(0, it.range.first)).isNotEmpty() }
        fun all(text: String, y: Int, number: String?) = (text.split(AKA) + text).map { Reading(words(it), y, number) }
        val dated = year?.let { all(head.substring(0, it.range.first), it.value.toInt(), null) }.orEmpty()
        return (dated + all(BRACES.replace(head, " "), 0, year?.value)).filter { it.words.isNotEmpty() }.distinctBy { it.words to it.year }
    }

    private val AKA = Regex("""[\s._]+a\.?k\.?a\.?[\s._]+""", RegexOption.IGNORE_CASE)

    // ---- words

    /** Lower-case words without accents or marks: "Don't" is one word, "&" is "and". */
    internal fun words(s: String): List<String> {
        val plain = Normalizer.normalize(s.lowercase(Locale.ROOT).replace("&", " and "), Normalizer.Form.NFD).replace(MARKS, "")
            .map { LETTERS[it] ?: it.toString() }.joinToString("")
        return plain.split(NO_WORD).filter { it.isNotEmpty() }
    }

    private val MARKS = Regex("""\p{M}+|['’`´]""")
    private val NO_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val LETTERS = mapOf('ı' to "i", 'ß' to "ss", 'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'đ' to "d", 'ð' to "d", 'ł' to "l", 'þ' to "th")

    /** Words that names have or lack at random; the services ignore them too. */
    private val SMALL = setOf("a", "an", "the", "and", "or", "of")

    /** Words too common to tell one title from another. */
    private val COMMON = SMALL + setOf("in", "on", "to", "for", "with", "from", "at", "by", "is", "movie", "film", "untitled", "season", "episode",
        "part", "vol", "volume", "chapter", "series", "show", "der", "die", "das", "le", "la", "les", "el", "los", "las", "un", "une", "una", "de", "del", "du", "des")

    private fun key(words: List<String>): String = words.filterNot { it in SMALL }.ifEmpty { words }.joinToString("")
    internal fun key(name: String): String = key(words(name))

    private fun telling(words: List<String>): Set<String> = words.filterTo(LinkedHashSet()) { it !in COMMON && (it.length > 1 || it[0].isDigit() || it[0] > '\u2E7F') }

    // ---- comparing

    /** Years are taken from the first showing, the festival or the shop: one apart is the same film. */
    private fun sameTime(reading: Reading, title: Title) =
        if (reading.number != null) title.names.any { reading.number in words(it) }
        else reading.year == 0 || title.year == 0 || Math.abs(reading.year - title.year) <= 1

    /** True when the year in [release] does not speak against [title]. */
    fun sameTime(release: String, title: Title): Boolean = read(release).let { all -> all.isEmpty() || all.any { sameTime(it, title) } }

    /** The one title [release] is named after, word for word; null when there is none, or more than one that fits. */
    fun exact(release: String, titles: List<Title>): Title? {
        for (r in read(release)) {
            val key = key(r.words)
            val fits = titles.filter { t -> sameTime(r, t) && t.names.any { key(it) == key } }
            (fits.singleOrNull() ?: fits.singleOrNull { r.year > 0 && it.year == r.year })?.let { return it }
            if (fits.isNotEmpty()) return null
        }
        return null
    }

    /** True when nothing speaks against [release] being [title]: the year fits and they share a word that tells titles apart. */
    fun akin(release: String, title: Title): Boolean = read(release).any { r -> sameTime(r, title) && title.names.any { alike(r.words, words(it)) > 0 } }

    /** How much two names have in common: 1 for the same name, 0 when they share nothing but common words and numbers. */
    private fun alike(a: List<String>, b: List<String>): Double {
        if (key(a) == key(b)) return 1.0
        val mine = telling(a)
        val theirs = telling(b)
        val both = mine.filter { it in theirs }
        return if (both.none { it.any(Char::isLetter) }) 0.0 else 2.0 * both.size / (mine.size + theirs.size)
    }

    /** How likely [release] is [title]: 0 for nothing in common, 1 for the same name, and the year for or against it. */
    fun likeness(release: String, title: Title): Double = read(release).maxOfOrNull { r ->
        val name = title.names.maxOfOrNull { alike(r.words, words(it)) } ?: 0.0
        if (name == 0.0) 0.0 else name + when {
            !sameTime(r, title) -> -0.4
            r.year == 0 || title.year == 0 -> 0.0
            r.year == title.year -> 0.2
            else -> 0.1
        }
    } ?: 0.0

    /** The title [release] most likely is, when one stands out; only a proposal for the user, never for an import by itself. */
    fun likely(release: String, titles: List<Title>): Title? {
        val best = titles.map { it to likeness(release, it) }.sortedByDescending { it.second }.take(2)
        val (title, score) = best.firstOrNull() ?: return null
        return title.takeIf { score >= 0.75 && score - (best.getOrNull(1)?.second ?: 0.0) >= 0.15 }
    }
}
