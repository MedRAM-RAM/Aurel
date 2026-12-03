package com.jellyarr.app.services;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Works out where each downloaded video file should go in the library, and shows the result before anything is
 * moved. The logic of the old "organize" shell script, in Java:
 * <ol>
 *   <li>read every name (title, year, season, episode) with {@link MediaNameParser};</li>
 *   <li>count the seasons of each series across the whole batch and the seasons already in the library;</li>
 *   <li>a series with more than one season goes to "Series/Season 02/", a series with a single one to "Series/".</li>
 * </ol>
 * Movies go to "Title (Year)/Title (Year).ext". Pure Java: no Android, no network (the identification against
 * TMDb / TVDB is done by the caller, which can replace the title with the matched one).
 */
public final class OrganizePlanner {

    private OrganizePlanner() {}

    /** One file to place. */
    public static final class Input {
        public final File file;
        /** Name of the folder the file is in when it is not the download root ("Show.S02.1080p"), else null. */
        public final String parentName;
        /** What the user chose by hand; replaces what is read from the name. */
        public final MediaNameParser.Parsed override;

        public Input(File file, String parentName) {
            this(file, parentName, null);
        }

        public Input(File file, String parentName, MediaNameParser.Parsed override) {
            this.file = file;
            this.parentName = parentName;
            this.override = override;
        }
    }

    /** What the planner decided for one file. */
    public static final class Plan {
        public final File source;
        public final File destination;
        public final boolean episode;
        public final String title;
        public final int year;
        public final int season;
        public final int episodeNum;
        /** True when the destination already exists. */
        public final boolean exists;
        /** True when the destination exists with the same size (the same file is already there). */
        public final boolean sameFile;

        Plan(File source, File destination, boolean episode, String title, int year, int season, int episodeNum,
             boolean exists, boolean sameFile) {
            this.source = source;
            this.destination = destination;
            this.episode = episode;
            this.title = title;
            this.year = year;
            this.season = season;
            this.episodeNum = episodeNum;
            this.exists = exists;
            this.sameFile = sameFile;
        }

        /** "TV/Breaking Bad/Season 02/Breaking Bad - S02E05.mkv" relative to the library root. */
        public String relativeTo(File root) {
            String d = destination.getAbsolutePath();
            String r = root.getAbsolutePath();
            return d.startsWith(r + "/") ? d.substring(r.length() + 1) : d;
        }
    }

    /** Plans every input. {@code moviesRoot} and {@code tvRoot} are the library folders. */
    public static List<Plan> plan(List<Input> inputs, File moviesRoot, File tvRoot) {
        List<MediaNameParser.Parsed> parsed = new ArrayList<>(inputs.size());
        // series key -> seasons seen in this batch
        Map<String, Set<Integer>> batchSeasons = new LinkedHashMap<>();
        for (Input in : inputs) {
            MediaNameParser.Parsed p = in.override != null ? in.override : MediaNameParser.parse(in.file.getName(), in.parentName);
            parsed.add(p);
            if (p.episode) {
                batchSeasons.computeIfAbsent(MediaNameParser.normalize(p.title), k -> new HashSet<>())
                        .add(Math.max(p.season, 1));
            }
        }
        List<Plan> out = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            File f = inputs.get(i).file;
            MediaNameParser.Parsed p = parsed.get(i);
            String ext = extension(f.getName());
            File dest;
            if (p.episode) {
                String series = fileSafe(p.title) + (p.year > 0 ? " (" + p.year + ")" : "");
                File seriesDir = existingSeriesDir(tvRoot, p.title, series);
                int season = Math.max(p.season, 1);
                Set<Integer> seasons = new HashSet<>(batchSeasons.get(MediaNameParser.normalize(p.title)));
                seasons.addAll(existingSeasons(seriesDir));
                boolean seasonFolders = seasons.size() > 1 || hasSeasonFolders(seriesDir);
                File dir = seasonFolders ? new File(seriesDir, String.format(Locale.ROOT, "Season %02d", season)) : seriesDir;
                String name = fileSafe(p.title) + String.format(Locale.ROOT, " - S%02dE%02d", season, Math.max(p.episodeNum, 0))
                        + (p.endEpisode > p.episodeNum && p.episodeNum > 0 ? String.format(Locale.ROOT, "-E%02d", p.endEpisode) : "");
                dest = new File(dir, name + ext);
            } else {
                String base = fileSafe(p.title) + (p.year > 0 ? " (" + p.year + ")" : "");
                dest = new File(new File(moviesRoot, base), base + ext);
            }
            boolean exists = dest.exists();
            out.add(new Plan(f, dest, p.episode, p.title, p.year, Math.max(p.season, p.episode ? 1 : -1), p.episodeNum,
                    exists, exists && dest.length() == f.length()));
        }
        return out;
    }

    /** The series folder in the library: an existing one with the same title (ignoring year / case), else "Series". */
    static File existingSeriesDir(File tvRoot, String title, String wanted) {
        File exact = new File(tvRoot, wanted);
        if (exact.isDirectory()) return exact;
        File[] dirs = tvRoot.listFiles(File::isDirectory);
        String want = MediaNameParser.normalize(title);
        if (dirs != null) {
            for (File d : dirs) {
                String n = d.getName().replaceAll("\\s*\\((?:19|20)\\d\\d\\)\\s*$", "");
                if (MediaNameParser.normalize(n).equals(want)) return d;
            }
        }
        return exact;
    }

    private static Set<Integer> existingSeasons(File seriesDir) {
        Set<Integer> out = new HashSet<>();
        File[] dirs = seriesDir == null ? null : seriesDir.listFiles(File::isDirectory);
        if (dirs == null) return out;
        for (File d : dirs) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^season[ ._-]*(\\d{1,2})$").matcher(d.getName());
            if (m.matches()) out.add(Integer.parseInt(m.group(1)));
        }
        return out;
    }

    private static boolean hasSeasonFolders(File seriesDir) {
        return !existingSeasons(seriesDir).isEmpty();
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : "";
    }

    /** Characters a FAT / exFAT / Windows path cannot hold are replaced; trailing dots and spaces are dropped. */
    static String fileSafe(String s) {
        String t = s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|\\x00]", " ").replaceAll("\\s+", " ").trim();
        while (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
        return t.isEmpty() ? "Unknown" : t;
    }
}
