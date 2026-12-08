package com.jellyarr.app.services

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Guesses what a video file is from its name: a movie (title, year) or an episode (series title, season, episode).
 * Ported from the old Fishbowl importer (MovieFilenameParser); it only reads names, it never touches files.
 * Used when Radarr / Sonarr could not match a downloaded file themselves, and by the organizer.
 */
object MediaNameParser {

    class Parsed internal constructor(
        @JvmField val episode: Boolean,
        @JvmField val title: String,
        /** 0 when unknown. */
        @JvmField val year: Int,
        /** -1 for movies. */
        @JvmField val season: Int,
        /** -1 for movies, -1 for a whole season without an episode number. */
        @JvmField val episodeNum: Int,
        /** -1 unless a multi-episode file (S01E01-E02). */
        @JvmField val endEpisode: Int,
    ) {
        /** "Title (2014)" or "Title S01E05". */
        fun label(): String {
            if (episode) {
                if (episodeNum < 0) return title + String.format(Locale.ROOT, " S%02d", maxOf(season, 0))
                return title + String.format(Locale.ROOT, " S%02dE%02d", maxOf(season, 0), episodeNum) +
                    if (endEpisode > episodeNum) String.format(Locale.ROOT, "-E%02d", endEpisode) else ""
            }
            return if (year > 0) "$title ($year)" else title
        }

        fun hasTitle(): Boolean = title.isNotEmpty()

        companion object {
            /** A match chosen by hand (title, year, and season / episode for a series). */
            @JvmStatic
            fun of(episode: Boolean, title: String?, year: Int, season: Int, episodeNum: Int): Parsed =
                Parsed(episode, title?.trim() ?: "", year, if (episode) season else -1, if (episode) episodeNum else -1, -1)
        }
    }

    private const val VIDEO_EXT = "mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|flv|iso|mpg|mpeg|3gp|vob|ogv"

    private val YEAR = Pattern.compile("(?<=^|[^0-9])(19\\d\\d|20\\d\\d)(?=[^0-9]|$)")
    private val TV_S_E = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])s(\\d{1,3})\\s*e(\\d{1,3})(?:[-_ ]*e(\\d{1,3}))?(?:[^a-z0-9]|$)",
    )
    private val TV_X = Pattern.compile("(?i)(?:^|[^a-z0-9])(\\d{1,2})x(\\d{1,3})(?:[^a-z0-9]|$)")
    private val TV_WORDS = Pattern.compile("(?i)\\b(?:season|s)\\s*(\\d{1,3})[.\\s_-]*(?:episode|ep|e)\\s*(\\d{1,3})\\b")
    private val TV_EP_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:ep|episode)\\s*(\\d{1,3})(?:[^a-z0-9]|$)")

    /** A bare "E05" (the season comes from the folder). */
    private val TV_E_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])e(\\d{2,3})(?:[^a-z0-9]|$)")
    private val PIXELS = Pattern.compile("(?i)(?<![0-9])\\d{3,4}x\\d{3,4}(?![0-9])")

    /** A whole season without episode numbers ("Show.S02.1080p"): only used for the series title. */
    private val TV_SEASON_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:s|season[ ._-]?)(\\d{1,2})(?:[^a-z0-9e]|$)")

    private val TECH_BOUNDARY = Pattern.compile(
        "(?i)\\b(2160p|4k|1080p|1080i|720p|576p|480p|bluray|blu-ray|web-?dl|web-?rip|hdtv|remux|bdrip|brrip|dvdrip|hdrip)\\b",
    )
    private val RESOLUTION = Pattern.compile("(?i)\\b(2160p|4k|uhd|1080p|1080i|720p|576p|480p|360p)\\b")
    private val CODEC = Pattern.compile("(?i)\\b(x264|x265|h264|h265|h 264|h 265|hevc|avc|xvid|divx|av1|vp9)\\b")
    private val SOURCE = Pattern.compile(
        "(?i)\\b(bluray|blu ray|bdrip|brrip|web dl|webdl|web rip|webrip|web|hdtv|hdrip|dvdrip|dvd|remux|screener|scr|amzn|nf|dsnp|hmax|atvp)\\b",
    )
    private val AUDIO = Pattern.compile(
        "(?i)\\b(aac|ac3|eac3|ddp|ddp5|dd5|dts|dts hd|truehd|atmos|flac|mp3|5 1|7 1|2 0)\\b",
    )
    private val NOISE = Pattern.compile(
        "(?i)\\b(hdr|hdr10|hdr10plus|dv|dovi|10bit|8bit|sdr|proper|repack|rerip|multi|dual audio|complete|internal|" +
            "extended|remastered|unrated|imax|yts|yify|rarbg|ettv|eztv|fgt|sparks|evo|etrg|psa|tgx|galaxyrg)\\b",
    )
    private val WEBSITE = Pattern.compile(
        "(?i)^(?:https?://)?(?:www\\.)[a-z0-9_-]+\\.[a-z]{2,6}\\s*[-_.]*\\s*" +
            "|^[a-z0-9_-]+\\.(?:solar|wf|nl|org|com|net|vip|cc|biz|info|site|live|xyz|link|to|mx|lol)\\s*[-_]+\\s*",
    )
    private val BRACKET_PREFIX = Pattern.compile("^[\\[({][^\\])}]+[\\])}]\\s*[-_.]*\\s*")
    private val TRACK_PREFIX = Pattern.compile("(?i)^(?:track|cd|disc|disk|part|pt)[.\\s_-]*\\d{1,3}[.\\s_-]+")
    private val ZERO_INDEX = Pattern.compile("^0\\d{1,3}(?:[.\\s_#-]+)")
    private val BRACKETED_INDEX = Pattern.compile("^[\\[({]#?\\d{1,3}[\\])}]\\s*[-_.]*\\s*")
    private val VIDEO_SUFFIX = Pattern.compile("(?i)\\.($VIDEO_EXT)$")

    /** File names that say nothing about the content. */
    private val GENERIC = Pattern.compile("(?i)(movie|film|video|sample|main|feature|title ?\\d*|vts \\d+ \\d+|\\d{1,3})")

    /** Strips site names, release-group brackets and track numbers from the front, until nothing changes. */
    @JvmStatic
    fun cleanPrefixes(text: String?): String {
        var s = text?.trim() ?: ""
        var prev: String
        do {
            prev = s
            s = WEBSITE.matcher(s).replaceFirst("")
            s = TRACK_PREFIX.matcher(s).replaceFirst("")
            s = BRACKET_PREFIX.matcher(s).replaceFirst("")
            s = BRACKETED_INDEX.matcher(s).replaceFirst("")
            s = ZERO_INDEX.matcher(s).replaceFirst("")
            s = s.trim()
        } while (s != prev && s.isNotEmpty())
        return s
    }

    /** Parses a file name (with or without its extension). */
    @JvmStatic
    fun parse(rawName: String?): Parsed {
        var clean = cleanPrefixes(rawName?.trim() ?: "")
        clean = VIDEO_SUFFIX.matcher(clean).replaceFirst("")
        clean = PIXELS.matcher(clean).replaceAll(" ") // "1920x1080" is neither a year nor 19x20

        var episode = false
        var season = -1
        var ep = -1
        var endEp = -1
        var tvStart = -1
        val se = TV_S_E.matcher(clean)
        val x = TV_X.matcher(clean)
        val words = TV_WORDS.matcher(clean)
        val epOnly = TV_EP_ONLY.matcher(clean)
        val eOnly = TV_E_ONLY.matcher(clean)
        when {
            se.find() -> {
                episode = true
                season = se.group(1)!!.toInt()
                ep = se.group(2)!!.toInt()
                se.group(3)?.let { endEp = it.toInt() }
                tvStart = se.start()
            }
            x.find() && !looksLikeResolution(clean, x) -> {
                episode = true
                season = x.group(1)!!.toInt()
                ep = x.group(2)!!.toInt()
                tvStart = x.start()
            }
            words.find() -> {
                episode = true
                season = words.group(1)!!.toInt()
                ep = words.group(2)!!.toInt()
                tvStart = words.start()
            }
            epOnly.find() -> {
                episode = true
                season = 1
                ep = epOnly.group(1)!!.toInt()
                tvStart = epOnly.start()
            }
            eOnly.find() -> {
                episode = true
                ep = eOnly.group(1)!!.toInt()
                tvStart = eOnly.start()
            }
        }

        var techBoundary = clean.length
        val b = TECH_BOUNDARY.matcher(clean)
        if (b.find()) techBoundary = b.start()
        if (!episode) {
            // a whole season ("Show.S02.1080p"): a series without an episode number
            val so = TV_SEASON_ONLY.matcher(clean)
            if (so.find() && so.start() > 0 && so.start() < techBoundary) {
                episode = true
                season = so.group(1)!!.toInt()
                tvStart = so.start()
            }
        }
        val yearLimit = if (episode && tvStart > 0) tvStart else techBoundary

        // The last plausible year before the season marker / technical tags ("Blade Runner 2049 2017" -> 2017).
        // A number at the very start belongs to the title ("1917", "2001 A Space Odyssey").
        var year = 0
        var yearStart = -1
        val maxYear = Calendar.getInstance().get(Calendar.YEAR) + 2
        val y = YEAR.matcher(clean)
        while (y.find()) {
            val v = y.group(1)!!.toInt()
            if (v < 1888 || v > maxYear || y.start() == 0) continue
            if (y.start() <= yearLimit || year == 0) {
                year = v
                yearStart = y.start()
            }
        }

        val titlePart = when {
            episode && tvStart > 0 -> {
                val pre = clean.substring(0, tvStart)
                if (yearStart in 1 until tvStart) pre.substring(0, yearStart) else pre
            }
            yearStart > 0 -> clean.substring(0, yearStart)
            techBoundary < clean.length -> clean.substring(0, techBoundary)
            else -> clean
        }
        return Parsed(episode, sanitizeTitle(titlePart), year, season, ep, endEp)
    }

    /**
     * Parses the file name, and fills what it lacks from the folder it is in (a release folder often has the
     * year or the series title when the file inside is just "E05.mkv").
     */
    @JvmStatic
    fun parse(fileName: String, parentFolderName: String?): Parsed {
        val f = parse(fileName)
        if (parentFolderName.isNullOrBlank()) return f
        val d = parse(parentFolderName)
        if (!d.hasTitle()) return f
        val weakTitle = !f.hasTitle() || f.title.length <= 2 || GENERIC.matcher(f.title).matches() ||
            (f.episode && TV_E_ONLY.matcher(fileName).lookingAt())
        val season = if (f.season > 0) f.season else d.season
        if (f.episode) {
            val title = if (weakTitle) d.title else f.title
            val year = if (f.year > 0) f.year else if (normalize(d.title) == normalize(title)) d.year else 0
            return Parsed(true, title, year, if (season > 0) season else 1, f.episodeNum, f.endEpisode)
        }
        if (d.episode) {
            // a file in a season folder whose own name has no episode number
            return Parsed(true, d.title, d.year, d.season, d.episodeNum, d.endEpisode)
        }
        if (weakTitle || (f.year == 0 && d.year > 0)) {
            // "movie.mkv" in "The.Matrix.1999.1080p", or a file name without the year its release folder has
            val title = if (weakTitle) d.title else f.title
            val year = if (d.year > 0 && normalize(title) == normalize(d.title)) d.year else f.year
            return Parsed(false, title, year, -1, -1, -1)
        }
        return f
    }

    private fun looksLikeResolution(s: String, m: Matcher): Boolean {
        // "1920x1080" is not season 19 episode 20
        val st = m.start(1)
        return st > 0 && Character.isDigit(s[st - 1])
    }

    private fun sanitizeTitle(text: String): String {
        var s = cleanPrefixes(text)
        s = s.replace(Regex("[\\[\\](){}]"), " ")
        s = s.replace('.', ' ').replace('_', ' ').replace('+', ' ')
        s = s.replace(Regex("\\s+-\\s+|-\\s*$|^\\s*-"), " ")
        s = s.replace('-', ' ')
        s = NOISE.matcher(s).replaceAll(" ")
        s = AUDIO.matcher(s).replaceAll(" ")
        s = SOURCE.matcher(s).replaceAll(" ")
        s = RESOLUTION.matcher(s).replaceAll(" ")
        s = CODEC.matcher(s).replaceAll(" ")
        s = s.replace(Regex("\\s+"), " ").trim()
        s = cleanPrefixes(s)
        return properCase(s)
    }

    private fun properCase(s: String): String =
        s.split(Regex("\\s+")).filter { it.isNotEmpty() }
            .joinToString(" ") { Character.toUpperCase(it[0]) + it.substring(1) }
            .let { if (s.isEmpty()) "" else it }

    /** Lower case, accents and punctuation removed, "&" as "and", a leading "the" dropped: for comparing titles. */
    @JvmStatic
    fun normalize(title: String?): String {
        if (title == null) return ""
        var s = Normalizer.normalize(title, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        s = s.lowercase(Locale.ROOT).replace("&", " and ")
        s = s.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        if (s.startsWith("the ")) s = s.substring(4)
        return s.replace(Regex("\\s+"), " ")
    }
}
