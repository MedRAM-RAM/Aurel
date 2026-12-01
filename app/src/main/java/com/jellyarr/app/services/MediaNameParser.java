package com.jellyarr.app.services;

import java.text.Normalizer;
import java.util.Calendar;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guesses what a video file is from its name: a movie (title, year) or an episode (series title, season, episode).
 * Ported from the old Fishbowl importer (MovieFilenameParser); it only reads names, it never touches files.
 * Used when Radarr / Sonarr could not match a downloaded file themselves.
 */
public final class MediaNameParser {

    private MediaNameParser() {}

    public static final class Parsed {
        public final boolean episode;
        public final String title;
        public final int year;        // 0 when unknown
        public final int season;      // -1 for movies
        public final int episodeNum;  // -1 for movies
        public final int endEpisode;  // -1 unless a multi-episode file (S01E01-E02)

        /** A match chosen by hand (title, year, and season / episode for a series). */
        public static Parsed of(boolean episode, String title, int year, int season, int episodeNum) {
            return new Parsed(episode, title == null ? "" : title.trim(), year, episode ? season : -1, episode ? episodeNum : -1, -1);
        }

        Parsed(boolean episode, String title, int year, int season, int episodeNum, int endEpisode) {
            this.episode = episode;
            this.title = title;
            this.year = year;
            this.season = season;
            this.episodeNum = episodeNum;
            this.endEpisode = endEpisode;
        }

        /** "Title (2014)" or "Title S01E05". */
        public String label() {
            if (episode) {
                if (episodeNum < 0) return title + String.format(Locale.ROOT, " S%02d", Math.max(season, 0));
                return title + String.format(Locale.ROOT, " S%02dE%02d", Math.max(season, 0), episodeNum)
                        + (endEpisode > episodeNum ? String.format(Locale.ROOT, "-E%02d", endEpisode) : "");
            }
            return year > 0 ? title + " (" + year + ")" : title;
        }

        public boolean hasTitle() {
            return !title.isEmpty();
        }
    }

    private static final String VIDEO_EXT = "mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|flv|iso|mpg|mpeg|3gp|vob|ogv";

    private static final Pattern YEAR = Pattern.compile("(?<=^|[^0-9])(19\\d\\d|20\\d\\d)(?=[^0-9]|$)");
    private static final Pattern TV_S_E = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])s(\\d{1,3})\\s*e(\\d{1,3})(?:[-_ ]*e(\\d{1,3}))?(?:[^a-z0-9]|$)");
    private static final Pattern TV_X = Pattern.compile("(?i)(?:^|[^a-z0-9])(\\d{1,2})x(\\d{1,3})(?:[^a-z0-9]|$)");
    private static final Pattern TV_WORDS = Pattern.compile(
            "(?i)\\b(?:season|s)\\s*(\\d{1,3})[.\\s_-]*(?:episode|ep|e)\\s*(\\d{1,3})\\b");
    private static final Pattern TV_EP_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:ep|episode)\\s*(\\d{1,3})(?:[^a-z0-9]|$)");
    /** A bare "E05" (the season comes from the folder). */
    private static final Pattern TV_E_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])e(\\d{2,3})(?:[^a-z0-9]|$)");
    private static final Pattern PIXELS = Pattern.compile("(?i)(?<![0-9])\\d{3,4}x\\d{3,4}(?![0-9])");
    /** A whole season without episode numbers ("Show.S02.1080p"): only used for the series title. */
    private static final Pattern TV_SEASON_ONLY = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:s|season[ ._-]?)(\\d{1,2})(?:[^a-z0-9e]|$)");

    private static final Pattern TECH_BOUNDARY = Pattern.compile(
            "(?i)\\b(2160p|4k|1080p|1080i|720p|576p|480p|bluray|blu-ray|web-?dl|web-?rip|hdtv|remux|bdrip|brrip|dvdrip|hdrip)\\b");
    private static final Pattern RESOLUTION = Pattern.compile("(?i)\\b(2160p|4k|uhd|1080p|1080i|720p|576p|480p|360p)\\b");
    private static final Pattern CODEC = Pattern.compile("(?i)\\b(x264|x265|h264|h265|h 264|h 265|hevc|avc|xvid|divx|av1|vp9)\\b");
    private static final Pattern SOURCE = Pattern.compile(
            "(?i)\\b(bluray|blu ray|bdrip|brrip|web dl|webdl|web rip|webrip|web|hdtv|hdrip|dvdrip|dvd|remux|screener|scr|amzn|nf|dsnp|hmax|atvp)\\b");
    private static final Pattern AUDIO = Pattern.compile(
            "(?i)\\b(aac|ac3|eac3|ddp|ddp5|dd5|dts|dts hd|truehd|atmos|flac|mp3|5 1|7 1|2 0)\\b");
    private static final Pattern NOISE = Pattern.compile(
            "(?i)\\b(hdr|hdr10|hdr10plus|dv|dovi|10bit|8bit|sdr|proper|repack|rerip|multi|dual audio|complete|internal|"
                    + "extended|remastered|unrated|imax|yts|yify|rarbg|ettv|eztv|fgt|sparks|evo|etrg|psa|tgx|galaxyrg)\\b");
    private static final Pattern WEBSITE = Pattern.compile(
            "(?i)^(?:https?://)?(?:www\\.)[a-z0-9_-]+\\.[a-z]{2,6}\\s*[-_.]*\\s*"
                    + "|^[a-z0-9_-]+\\.(?:solar|wf|nl|org|com|net|vip|cc|biz|info|site|live|xyz|link|to|mx|lol)\\s*[-_]+\\s*");
    private static final Pattern BRACKET_PREFIX = Pattern.compile("^[\\[({][^\\])}]+[\\])}]\\s*[-_.]*\\s*");
    private static final Pattern TRACK_PREFIX = Pattern.compile("(?i)^(?:track|cd|disc|disk|part|pt)[.\\s_-]*\\d{1,3}[.\\s_-]+");
    private static final Pattern ZERO_INDEX = Pattern.compile("^0\\d{1,3}(?:[.\\s_#-]+)");
    private static final Pattern BRACKETED_INDEX = Pattern.compile("^[\\[({]#?\\d{1,3}[\\])}]\\s*[-_.]*\\s*");

    /** Strips site names, release-group brackets and track numbers from the front, until nothing changes. */
    static String cleanPrefixes(String text) {
        String s = text == null ? "" : text.trim();
        String prev;
        do {
            prev = s;
            s = WEBSITE.matcher(s).replaceFirst("");
            s = TRACK_PREFIX.matcher(s).replaceFirst("");
            s = BRACKET_PREFIX.matcher(s).replaceFirst("");
            s = BRACKETED_INDEX.matcher(s).replaceFirst("");
            s = ZERO_INDEX.matcher(s).replaceFirst("");
            s = s.trim();
        } while (!s.equals(prev) && !s.isEmpty());
        return s;
    }

    /** Parses a file name (with or without its extension). */
    public static Parsed parse(String rawName) {
        String clean = cleanPrefixes(rawName == null ? "" : rawName.trim());
        clean = clean.replaceFirst("(?i)\\.(" + VIDEO_EXT + ")$", "");
        clean = PIXELS.matcher(clean).replaceAll(" "); // "1920x1080" is neither a year nor 19x20

        boolean episode = false;
        int season = -1;
        int ep = -1;
        int endEp = -1;
        int tvStart = -1;
        Matcher m = TV_S_E.matcher(clean);
        if (m.find()) {
            episode = true;
            season = Integer.parseInt(m.group(1));
            ep = Integer.parseInt(m.group(2));
            if (m.group(3) != null) endEp = Integer.parseInt(m.group(3));
            tvStart = m.start();
        } else if ((m = TV_X.matcher(clean)).find() && !looksLikeResolution(clean, m)) {
            episode = true;
            season = Integer.parseInt(m.group(1));
            ep = Integer.parseInt(m.group(2));
            tvStart = m.start();
        } else if ((m = TV_WORDS.matcher(clean)).find()) {
            episode = true;
            season = Integer.parseInt(m.group(1));
            ep = Integer.parseInt(m.group(2));
            tvStart = m.start();
        } else if ((m = TV_EP_ONLY.matcher(clean)).find()) {
            episode = true;
            season = 1;
            ep = Integer.parseInt(m.group(1));
            tvStart = m.start();
        } else if ((m = TV_E_ONLY.matcher(clean)).find()) {
            episode = true;
            ep = Integer.parseInt(m.group(1));
            tvStart = m.start();
        }

        int techBoundary = clean.length();
        Matcher b = TECH_BOUNDARY.matcher(clean);
        if (b.find()) techBoundary = b.start();
        if (!episode) {
            // a whole season ("Show.S02.1080p"): a series without an episode number
            Matcher so = TV_SEASON_ONLY.matcher(clean);
            if (so.find() && so.start() > 0 && so.start() < techBoundary) {
                episode = true;
                season = Integer.parseInt(so.group(1));
                tvStart = so.start();
            }
        }
        int yearLimit = episode && tvStart > 0 ? tvStart : techBoundary;

        // The last plausible year before the season marker / technical tags ("Blade Runner 2049 2017" -> 2017).
        // A number at the very start belongs to the title ("1917", "2001 A Space Odyssey").
        int year = 0;
        int yearStart = -1;
        int maxYear = Calendar.getInstance().get(Calendar.YEAR) + 2;
        Matcher y = YEAR.matcher(clean);
        while (y.find()) {
            int v = Integer.parseInt(y.group(1));
            if (v < 1888 || v > maxYear || y.start() == 0) continue;
            if (y.start() <= yearLimit || year == 0) {
                year = v;
                yearStart = y.start();
            }
        }

        String titlePart;
        if (episode && tvStart > 0) {
            String pre = clean.substring(0, tvStart);
            titlePart = yearStart > 0 && yearStart < tvStart ? pre.substring(0, yearStart) : pre;
        } else if (yearStart > 0) {
            titlePart = clean.substring(0, yearStart);
        } else if (techBoundary < clean.length()) {
            titlePart = clean.substring(0, techBoundary);
        } else {
            titlePart = clean;
        }
        return new Parsed(episode, sanitizeTitle(titlePart), year, season, ep, endEp);
    }

    /**
     * Parses the file name, and fills what it lacks from the folder it is in (a release folder often has the
     * year or the series title when the file inside is just "E05.mkv").
     */
    public static Parsed parse(String fileName, String parentFolderName) {
        Parsed f = parse(fileName);
        if (parentFolderName == null || parentFolderName.trim().isEmpty()) return f;
        Parsed d = parse(parentFolderName);
        if (!d.hasTitle()) return f;
        boolean weakTitle = !f.hasTitle() || f.title.length() <= 2 || GENERIC.matcher(f.title).matches()
                || (f.episode && TV_E_ONLY.matcher(fileName).lookingAt());
        int season = f.season > 0 ? f.season : d.season;
        if (f.episode) {
            String title = weakTitle ? d.title : f.title;
            int year = f.year > 0 ? f.year : (normalize(d.title).equals(normalize(title)) ? d.year : 0);
            return new Parsed(true, title, year, season > 0 ? season : 1, f.episodeNum, f.endEpisode);
        }
        if (d.episode) {
            // a file in a season folder whose own name has no episode number
            return new Parsed(true, d.title, d.year, d.season, d.episodeNum, d.endEpisode);
        }
        if (weakTitle || (f.year == 0 && d.year > 0)) {
            // "movie.mkv" in "The.Matrix.1999.1080p", or a file name without the year its release folder has
            String title = weakTitle ? d.title : f.title;
            return new Parsed(false, title, d.year > 0 && normalize(title).equals(normalize(d.title)) ? d.year : f.year, -1, -1, -1);
        }
        return f;
    }

    /** File names that say nothing about the content. */
    private static final Pattern GENERIC = Pattern.compile("(?i)(movie|film|video|sample|main|feature|title ?\\d*|vts \\d+ \\d+|\\d{1,3})");

    private static boolean looksLikeResolution(String s, Matcher m) {
        // "1920x1080" is not season 19 episode 20
        int st = m.start(1);
        return st > 0 && Character.isDigit(s.charAt(st - 1));
    }

    private static String sanitizeTitle(String text) {
        String s = cleanPrefixes(text);
        s = s.replaceAll("[\\[\\](){}]", " ");
        s = s.replace('.', ' ').replace('_', ' ').replace('+', ' ');
        s = s.replaceAll("\\s+-\\s+|-\\s*$|^\\s*-", " ");
        s = s.replace('-', ' ');
        s = NOISE.matcher(s).replaceAll(" ");
        s = AUDIO.matcher(s).replaceAll(" ");
        s = SOURCE.matcher(s).replaceAll(" ");
        s = RESOLUTION.matcher(s).replaceAll(" ");
        s = CODEC.matcher(s).replaceAll(" ");
        s = s.replaceAll("\\s+", " ").trim();
        s = cleanPrefixes(s);
        return properCase(s);
    }

    private static String properCase(String s) {
        if (s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String w : s.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    /** Lower case, accents and punctuation removed, "&" as "and", a leading "the" dropped: for comparing titles. */
    public static String normalize(String title) {
        if (title == null) return "";
        String s = Normalizer.normalize(title, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        s = s.toLowerCase(Locale.ROOT).replace("&", " and ");
        s = s.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (s.startsWith("the ")) s = s.substring(4);
        return s.replaceAll("\\s+", " ");
    }
}
