package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** The old shell script's rules, and where it went wrong. */
public class OrganizePlannerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File movies() throws Exception {
        return tmp.newFolder("Movies");
    }

    private File tv() throws Exception {
        return tmp.newFolder("TV");
    }

    private static List<OrganizePlanner.Input> in(String... names) {
        List<OrganizePlanner.Input> l = new ArrayList<>();
        for (String n : names) l.add(new OrganizePlanner.Input(new File("/dl/" + n), null));
        return l;
    }

    private static String rel(OrganizePlanner.Plan p, File root) {
        return p.relativeTo(root);
    }

    @Test
    public void oneSeasonGoesStraightIntoTheSeriesFolder() throws Exception {
        File tv = tv();
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(
                in("The.Boys.S03E01.1080p.mkv", "The.Boys.S03E02.1080p.mkv"), movies(), tv);
        assertEquals("The Boys/The Boys - S03E01.mkv", rel(r.get(0), tv));
        assertEquals("The Boys/The Boys - S03E02.mkv", rel(r.get(1), tv));
    }

    @Test
    public void severalSeasonsGetSeasonFolders() throws Exception {
        File tv = tv();
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(
                in("Dark.S01E01.mkv", "Dark.S02E03.mkv", "Dark.S02E04.mkv"), movies(), tv);
        assertEquals("Dark/Season 01/Dark - S01E01.mkv", rel(r.get(0), tv));
        assertEquals("Dark/Season 02/Dark - S02E03.mkv", rel(r.get(1), tv));
        assertEquals("Dark/Season 02/Dark - S02E04.mkv", rel(r.get(2), tv));
    }

    @Test
    public void aSeasonAlreadyInTheLibraryCountsAsAnotherSeason() throws Exception {
        File tv = tv();
        File s1 = new File(tv, "Dark/Season 01");
        assertTrue(s1.mkdirs());
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(in("Dark.S02E01.mkv"), movies(), tv);
        assertEquals("Dark/Season 02/Dark - S02E01.mkv", rel(r.get(0), tv));
    }

    @Test
    public void anExistingSeriesFolderWithAYearIsReused() throws Exception {
        File tv = tv();
        assertTrue(new File(tv, "Stranger Things (2016)/Season 01").mkdirs());
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(in("stranger.things.s01e09.mkv"), movies(), tv);
        assertEquals("Stranger Things (2016)/Season 01/Stranger Things - S01E09.mkv", rel(r.get(0), tv));
    }

    @Test
    public void differentSeriesAreCountedSeparately() throws Exception {
        File tv = tv();
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(
                in("Dark.S01E01.mkv", "Dark.S02E01.mkv", "Lupin.S01E01.mkv"), movies(), tv);
        assertTrue(rel(r.get(1), tv).startsWith("Dark/Season 02/"));
        assertEquals("Lupin/Lupin - S01E01.mkv", rel(r.get(2), tv));
    }

    @Test
    public void numberOnlyEpisodeInASeasonFolderTakesTheSeriesFromTheFolder() throws Exception {
        File tv = tv();
        List<OrganizePlanner.Input> l = new ArrayList<>();
        l.add(new OrganizePlanner.Input(new File("/dl/Breaking.Bad.S02.1080p/E05.mkv"), "Breaking.Bad.S02.1080p"));
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(l, movies(), tv);
        assertEquals("Breaking Bad/Breaking Bad - S02E05.mkv", rel(r.get(0), tv));
    }

    @Test
    public void moviesGoToTheirOwnFolder() throws Exception {
        File mv = movies();
        List<OrganizePlanner.Plan> r = OrganizePlanner.plan(in("Dune.Part.Two.2024.2160p.WEB-DL.mkv"), mv, tv());
        assertFalse(r.get(0).episode);
        assertEquals("Dune Part Two (2024)/Dune Part Two (2024).mkv", rel(r.get(0), mv));
    }

    @Test
    public void illegalCharactersAreRemoved() {
        assertEquals("Mission Impossible", OrganizePlanner.fileSafe("Mission: Impossible?"));
        assertEquals("Unknown", OrganizePlanner.fileSafe(" ... "));
    }

    @Test
    public void reportsWhenTheSameFileIsAlreadyThere() throws Exception {
        File mv = movies();
        File src = tmp.newFile("Inception.2010.1080p.mkv");
        try (FileOutputStream o = new FileOutputStream(src)) {
            o.write(new byte[]{1, 2, 3});
        }
        File dst = new File(mv, "Inception (2010)/Inception (2010).mkv");
        assertTrue(dst.getParentFile().mkdirs());
        try (FileOutputStream o = new FileOutputStream(dst)) {
            o.write(new byte[]{9, 9, 9});
        }
        List<OrganizePlanner.Input> l = new ArrayList<>();
        l.add(new OrganizePlanner.Input(src, null));
        OrganizePlanner.Plan p = OrganizePlanner.plan(l, mv, tv()).get(0);
        assertTrue(p.exists);
        assertTrue(p.sameFile);
    }
}
