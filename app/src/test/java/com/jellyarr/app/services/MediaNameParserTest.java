package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Release names -> title / year / season / episode, and the "same title and year" rule used before adding. */
public class MediaNameParserTest {

    private static MediaNameParser.Parsed p(String name) {
        return MediaNameParser.parse(name);
    }

    @Test
    public void moviesWithYearAndTags() {
        MediaNameParser.Parsed m = p("Interstellar.2014.1080p.BluRay.x265.mkv");
        assertFalse(m.episode);
        assertEquals("Interstellar", m.title);
        assertEquals(2014, m.year);

        m = p("[YTS.MX] Dune Part Two (2024) [1080p] [WEBRip] [5.1].mp4");
        assertEquals("Dune Part Two", m.title);
        assertEquals(2024, m.year);

        m = p("Spider-Man (2002) [1080p].mp4");
        assertEquals("Spider Man", m.title);
        assertEquals(2002, m.year);

        m = p("www.TamilBlasters.vip - Jailer 2 (2026) Tamil HQ HDRip - 1080p.mkv");
        assertEquals("Jailer 2", m.title);
        assertEquals(2026, m.year);
    }

    @Test
    public void titlesThatStartWithANumber() {
        MediaNameParser.Parsed m = p("1917.2019.1080p.mkv");
        assertEquals("1917", m.title);
        assertEquals(2019, m.year);

        m = p("2001.A.Space.Odyssey.1968.720p.BluRay.x264.mkv");
        assertEquals("2001 A Space Odyssey", m.title);
        assertEquals(1968, m.year);

        m = p("Blade.Runner.2049.2017.2160p.mkv");
        assertEquals("Blade Runner 2049", m.title);
        assertEquals(2017, m.year);

        m = p("1917.1080p.mkv");
        assertEquals("1917", m.title);
        assertEquals(0, m.year);
    }

    @Test
    public void resolutionIsNotAYear() {
        MediaNameParser.Parsed m = p("Oppenheimer 2023 1920x1080 WEB.mkv");
        assertFalse(m.episode);
        assertEquals("Oppenheimer", m.title);
        assertEquals(2023, m.year);
    }

    @Test
    public void episodes() {
        MediaNameParser.Parsed e = p("Stranger.Things.2016.S01E01-E02.1080p.WEB-DL.mkv");
        assertTrue(e.episode);
        assertEquals("Stranger Things", e.title);
        assertEquals(2016, e.year);
        assertEquals(1, e.season);
        assertEquals(1, e.episodeNum);
        assertEquals(2, e.endEpisode);

        e = p("Game.of.Thrones.3x07.720p.mkv");
        assertTrue(e.episode);
        assertEquals("Game Of Thrones", e.title);
        assertEquals(3, e.season);
        assertEquals(7, e.episodeNum);

        e = p("The.Office.US.S02.COMPLETE.720p");
        assertTrue(e.episode);
        assertEquals("The Office US", e.title);
        assertEquals(2, e.season);
        assertEquals(-1, e.episodeNum);
    }

    @Test
    public void folderFillsWhatTheFileLacks() {
        MediaNameParser.Parsed e = MediaNameParser.parse("E05.mkv", "Breaking.Bad.S02.1080p.BluRay");
        assertTrue(e.episode);
        assertEquals("Breaking Bad", e.title);
        assertEquals(2, e.season);
        assertEquals(5, e.episodeNum);

        MediaNameParser.Parsed m = MediaNameParser.parse("movie.mkv", "The.Matrix.1999.1080p");
        assertFalse(m.episode);
        assertEquals("The Matrix", m.title);
        assertEquals(1999, m.year);

        m = MediaNameParser.parse("Inception.1080p.mkv", "Inception.2010.1080p.BluRay");
        assertEquals("Inception", m.title);
        assertEquals(2010, m.year);
    }

    @Test
    public void normalizeForComparing() {
        assertEquals("matrix", MediaNameParser.normalize("The Matrix"));
        assertEquals("amelie", MediaNameParser.normalize("Amélie"));
        assertEquals("fast and furious", MediaNameParser.normalize("Fast & Furious"));
        assertEquals(MediaNameParser.normalize("Spider-Man"), MediaNameParser.normalize("Spider Man"));
    }

    private static JSONObject result(String title, int year) throws Exception {
        return new JSONObject().put("title", title).put("year", year).put("tmdbId", title.hashCode() & 0xffff);
    }

    @Test
    public void addedOnlyWithTheSameTitleAndYear() throws Exception {
        JSONArray res = new JSONArray()
                .put(result("Dune", 1984))
                .put(result("Dune", 2021))
                .put(result("Dune: Part Two", 2024));
        JSONObject best = AutoImport.bestMatch(res, p("Dune.2021.2160p.mkv"), false);
        assertNotNull(best);
        assertEquals(2021, best.getInt("year"));

        // a year that matches nothing: not added
        assertNull(AutoImport.bestMatch(res, p("Dune.1999.mkv"), false));
        // no year and two movies with that title: ambiguous, not added
        assertNull(AutoImport.bestMatch(res, p("Dune.1080p.mkv"), false));
        // a different title: not added
        assertNull(AutoImport.bestMatch(res, p("Dunes.2021.mkv"), false));
    }

    @Test
    public void withoutAYearOnlyAnUnambiguousTitle() throws Exception {
        JSONArray res = new JSONArray().put(result("Inception", 2010)).put(result("Inception: The Cobol Job", 2010));
        JSONObject best = AutoImport.bestMatch(res, p("Inception.1080p.mkv"), false);
        assertNotNull(best);
        assertEquals("Inception", best.getString("title"));
    }
}
