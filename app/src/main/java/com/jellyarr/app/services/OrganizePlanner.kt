package com.jellyarr.app.services

import java.io.File
import java.util.Locale

/**
 * Works out where each downloaded video file should go in the library, and shows the result before anything is
 * moved. The rules of the old "organize" shell script, plus what the library already holds:
 *  1. every name (title, year, season, episode) is read with [MediaNameParser];
 *  2. the seasons of each series are counted across the whole batch and in the library;
 *  3. a series with more than one season goes to "Series/Season 02/", a series with a single one to "Series/";
 *  4. an existing series or movie folder with the same title (year or not) is reused;
 *  5. subtitles next to the video ("Name.ar.srt", a "Subs" folder) travel with it.
 *
 * Movies go to "Title (Year)/Title (Year).ext". Pure Kotlin: no Android, no network.
 */
object OrganizePlanner {

    /** One file to place. */
    class Input @JvmOverloads constructor(
        @JvmField val file: File,
        /** Name of the folder the file is in when it is not the download root ("Show.S02.1080p"), else null. */
        @JvmField val parentName: String?,
        /** What the user chose by hand; replaces what is read from the name. */
        @JvmField val override: MediaNameParser.Parsed? = null,
        /** The download folder the file was found under: empty folders up to it are removed after a move. */
        @JvmField val sourceRoot: File? = null,
    )

    /** A file that goes along with the video (subtitle). */
    class Sidecar(@JvmField val source: File, @JvmField val destination: File)

    /** What the planner decided for one file. */
    class Plan internal constructor(
        @JvmField val source: File,
        @JvmField val destination: File,
        @JvmField val episode: Boolean,
        @JvmField val title: String,
        @JvmField val year: Int,
        @JvmField val season: Int,
        @JvmField val episodeNum: Int,
        /** True when the destination already exists. */
        @JvmField val exists: Boolean,
        /** True when the destination exists with the same size (the same file is already there). */
        @JvmField val sameFile: Boolean,
        /** The library folder (Movies or TV) the destination is in. */
        @JvmField val libraryRoot: File?,
        @JvmField val sourceRoot: File?,
        @JvmField val sidecars: List<Sidecar>,
        /** Why the plan should be checked by hand before it runs (no title, no episode number), else null. */
        @JvmField val doubt: String?,
    ) {
        fun needsReview(): Boolean = doubt != null

        /** "TV/Breaking Bad/Season 02/Breaking Bad - S02E05.mkv" relative to the library root. */
        fun relativeTo(root: File): String {
            val d = destination.absolutePath
            val r = root.absolutePath
            return if (d.startsWith("$r/")) d.substring(r.length + 1) else d
        }
    }

    private val SEASON_DIR = Regex("(?i)^season[ ._-]*(\\d{1,2})$")
    private val YEAR_SUFFIX = Regex("\\s*\\((?:19|20)\\d\\d\\)\\s*$")
    private val YEAR_IN_NAME = Regex("\\((19|20)\\d\\d\\)\\s*$")
    private val SUB_EXT = setOf(".srt", ".ass", ".ssa", ".sub", ".idx", ".vtt", ".sup")
    private val SUB_DIRS = setOf("subs", "subtitles", "sub")

    /** Plans every input. [moviesRoot] and [tvRoot] are the library folders. */
    @JvmStatic
    fun plan(inputs: List<Input>, moviesRoot: File, tvRoot: File): List<Plan> {
        val parsed = inputs.map { it.override ?: MediaNameParser.parse(it.file.name, it.parentName) }
        // series key -> seasons seen in this batch
        val batchSeasons = LinkedHashMap<String, MutableSet<Int>>()
        for (p in parsed) {
            if (p.episode) batchSeasons.getOrPut(MediaNameParser.normalize(p.title)) { HashSet() }.add(seasonOf(p))
        }
        // how many videos share a folder: a "Subs" folder is only attached when the video is alone in its folder
        val perDir = inputs.groupingBy { it.file.parentFile?.absolutePath ?: "" }.eachCount()

        return inputs.mapIndexed { i, input ->
            val f = input.file
            val p = parsed[i]
            val ext = extension(f.name)
            val dest: File
            val root: File
            var doubt: String? = null
            if (!p.hasTitle()) doubt = "The name could not be read."
            if (p.episode) {
                root = tvRoot
                val series = fileSafe(p.title) + if (p.year > 0) " (${p.year})" else ""
                val seriesDir = existingSeriesDir(tvRoot, p.title, series)
                val season = seasonOf(p)
                val seasons = HashSet(batchSeasons[MediaNameParser.normalize(p.title)] ?: emptySet<Int>())
                val inLibrary = existingSeasonDirs(seriesDir)
                seasons.addAll(inLibrary.keys)
                val seasonFolders = seasons.size > 1 || inLibrary.isNotEmpty()
                val dir = if (seasonFolders) inLibrary[season] ?: File(seriesDir, seasonFolderName(season)) else seriesDir
                if (p.episodeNum <= 0 && doubt == null) doubt = "No episode number in the name."
                val name = fileSafe(p.title) + String.format(Locale.ROOT, " - S%02dE%02d", season, maxOf(p.episodeNum, 0)) +
                    if (p.endEpisode > p.episodeNum && p.episodeNum > 0) String.format(Locale.ROOT, "-E%02d", p.endEpisode) else ""
                dest = File(dir, name + ext)
            } else {
                root = moviesRoot
                val base = fileSafe(p.title) + if (p.year > 0) " (${p.year})" else ""
                val dir = existingMovieDir(moviesRoot, p.title, p.year, base)
                dest = File(dir, dir.name + ext)
            }
            val exists = dest.exists()
            Plan(
                source = f,
                destination = dest,
                episode = p.episode,
                title = p.title,
                year = p.year,
                season = if (p.episode) seasonOf(p) else -1,
                episodeNum = p.episodeNum,
                exists = exists,
                sameFile = exists && dest.length() == f.length(),
                libraryRoot = root,
                sourceRoot = input.sourceRoot,
                sidecars = sidecarsFor(f, dest, (perDir[f.parentFile?.absolutePath ?: ""] ?: 1) == 1),
                doubt = doubt,
            )
        }
    }

    /** Season 0 is kept (specials, "S00E01"); an unknown season counts as 1. */
    private fun seasonOf(p: MediaNameParser.Parsed): Int = if (p.season < 0) 1 else p.season

    /** "Season 01"; season 0 is "Specials" (Jellyfin and Sonarr both read it). */
    @JvmStatic
    fun seasonFolderName(season: Int): String =
        if (season == 0) "Specials" else String.format(Locale.ROOT, "Season %02d", season)

    /** The series folder in the library: an existing one with the same title (ignoring year / case), else "Series". */
    @JvmStatic
    fun existingSeriesDir(tvRoot: File, title: String, wanted: String): File {
        val exact = File(tvRoot, wanted)
        if (exact.isDirectory) return exact
        val want = MediaNameParser.normalize(title)
        tvRoot.listFiles { d -> d.isDirectory }?.forEach { d ->
            if (MediaNameParser.normalize(d.name.replace(YEAR_SUFFIX, "")) == want) return d
        }
        return exact
    }

    /**
     * The movie folder: an existing one with the same title and the same year (or no year on one side), so a file
     * without a year in its name still joins "Heat (1995)", and a second "Heat" folder is not made.
     */
    @JvmStatic
    fun existingMovieDir(moviesRoot: File, title: String, year: Int, wanted: String): File {
        val exact = File(moviesRoot, wanted)
        if (exact.isDirectory) return exact
        val want = MediaNameParser.normalize(title)
        if (want.isEmpty()) return exact
        val same = moviesRoot.listFiles { d -> d.isDirectory }?.filter {
            MediaNameParser.normalize(it.name.replace(YEAR_SUFFIX, "")) == want
        }.orEmpty()
        if (same.isEmpty()) return exact
        if (year > 0) {
            // only a folder of that year, or one without any year
            return same.firstOrNull { it.name.contains("($year)") }
                ?: same.firstOrNull { !YEAR_IN_NAME.containsMatchIn(it.name) }
                ?: exact
        }
        return if (same.size == 1) same[0] else exact
    }

    /** Season number -> folder for the season folders a series already has ("Season 1", "Season 01", "Specials"). */
    private fun existingSeasonDirs(seriesDir: File?): Map<Int, File> {
        val out = HashMap<Int, File>()
        seriesDir?.listFiles { d -> d.isDirectory }?.forEach { d ->
            val m = SEASON_DIR.matchEntire(d.name)
            if (m != null) out[m.groupValues[1].toInt()] = d
            else if (d.name.equals("specials", ignoreCase = true)) out[0] = d
        }
        return out
    }

    /**
     * Subtitles of a video: files in its folder whose name starts with the video's name ("Movie.ar.srt",
     * "Movie.en.forced.srt"), and when the video is alone in its folder, the files of a "Subs" folder next to it.
     * Each is renamed after the destination ("Movie (2001).ar.srt") so Jellyfin pairs it with the video.
     */
    @JvmStatic
    fun sidecarsFor(video: File, dest: File, aloneInFolder: Boolean): List<Sidecar> {
        val dir = video.parentFile ?: return emptyList()
        val videoBase = video.name.substringBeforeLast('.')
        val destBase = dest.name.substringBeforeLast('.')
        val destDir = dest.parentFile ?: return emptyList()
        val out = ArrayList<Sidecar>()
        val used = HashSet<String>()
        fun add(src: File, suffix: String) {
            val clean = suffix.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim()
            var name = destBase + clean
            var n = 2
            while (!used.add(name.lowercase(Locale.ROOT))) {
                name = destBase + ".$n" + clean
                n++
            }
            out.add(Sidecar(src, File(destDir, name)))
        }
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (!f.isFile || f == video || extension(f.name) !in SUB_EXT) return@forEach
            if (f.name.startsWith("$videoBase.", ignoreCase = true)) add(f, f.name.substring(videoBase.length))
        }
        if (aloneInFolder) {
            dir.listFiles { d -> d.isDirectory && d.name.lowercase(Locale.ROOT) in SUB_DIRS }?.forEach { subs ->
                subs.listFiles()?.sortedBy { it.name }?.forEach { f ->
                    if (f.isFile && extension(f.name) in SUB_EXT) {
                        // "2_English.srt" -> ".English.srt"
                        val label = f.name.substringBeforeLast('.').replace(Regex("^\\d+[_. -]*"), "").ifBlank { "sub" }
                        add(f, ".$label" + extension(f.name))
                    }
                }
            }
        }
        return out
    }

    private fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(dot).lowercase(Locale.ROOT) else ""
    }

    /** Characters a FAT / exFAT / Windows path cannot hold are replaced; trailing dots and spaces are dropped. */
    @JvmStatic
    fun fileSafe(s: String?): String {
        var t = (s ?: "").replace(Regex("[\\\\/:*?\"<>|\\x00]"), " ").replace(Regex("\\s+"), " ").trim()
        while (t.endsWith(".")) t = t.substring(0, t.length - 1).trim()
        return t.ifEmpty { "Unknown" }
    }
}
