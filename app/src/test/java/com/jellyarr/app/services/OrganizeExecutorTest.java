package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Move / copy with the three conflict policies, the journal and undo. */
public class OrganizeExecutorTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File downloads;
    private File movies;
    private File tv;
    private OrganizeJournal journal;

    @Before
    public void setUp() throws Exception {
        downloads = tmp.newFolder("Downloads");
        movies = tmp.newFolder("Movies");
        tv = tmp.newFolder("TV");
        journal = new OrganizeJournal(new File(tmp.getRoot(), "journal.json"));
    }

    private File file(String name, int bytes, int fill) throws Exception {
        File f = new File(downloads, name);
        try (FileOutputStream o = new FileOutputStream(f)) {
            byte[] b = new byte[bytes];
            java.util.Arrays.fill(b, (byte) fill);
            o.write(b);
        }
        return f;
    }

    private List<OrganizePlanner.Plan> plan(File... files) {
        List<OrganizePlanner.Input> in = new ArrayList<>();
        for (File f : files) in.add(new OrganizePlanner.Input(f, null));
        return OrganizePlanner.plan(in, movies, tv);
    }

    @Test
    public void moveCreatesTheFoldersAndJournalsIt() throws Exception {
        File src = file("Inception.2010.1080p.mkv", 1000, 1);
        List<OrganizeExecutor.Result> r = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null);
        assertEquals("done", r.get(0).status);
        File dst = new File(movies, "Inception (2010)/Inception (2010).mkv");
        assertTrue(dst.isFile());
        assertFalse(src.exists());
        assertEquals(1, journal.list().size());
    }

    @Test
    public void copyKeepsTheOriginal() throws Exception {
        File src = file("Dark.S01E01.mkv", 500, 2);
        OrganizeExecutor.run(plan(src), false, OrganizeExecutor.Conflict.SKIP, journal, null, null);
        assertTrue(src.exists());
        assertTrue(new File(tv, "Dark/Dark - S01E01.mkv").isFile());
        assertFalse("no temporary file left", new File(tv, "Dark/.Dark - S01E01.mkv.partial").exists());
    }

    @Test
    public void conflictSkipReplaceKeepBoth() throws Exception {
        File dst = new File(movies, "Heat (1995)/Heat (1995).mkv");
        assertTrue(dst.getParentFile().mkdirs());
        try (FileOutputStream o = new FileOutputStream(dst)) {
            o.write(new byte[]{9, 9});
        }
        File src = file("Heat.1995.1080p.mkv", 100, 5);

        OrganizeExecutor.Result skip = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null).get(0);
        assertEquals("skipped", skip.status);
        assertTrue(src.exists());
        assertEquals(2, dst.length());

        OrganizeExecutor.Result both = OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.KEEP_BOTH, journal, null, null).get(0);
        assertEquals("done", both.status);
        assertTrue(both.finalDestination.getName().equals("Heat (1995) (2).mkv"));
        assertEquals(2, dst.length());

        File src2 = file("Heat.1995.1080p.mkv", 100, 6);
        OrganizeExecutor.Result rep = OrganizeExecutor.run(plan(src2), true, OrganizeExecutor.Conflict.REPLACE, journal, null, null).get(0);
        assertEquals("done", rep.status);
        assertEquals(100, dst.length());
    }

    @Test
    public void undoMoveRestoresTheFileAndRemovesTheFoldersItMade() throws Exception {
        File src = file("Se7en.1995.mkv", 300, 3);
        OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null);
        File movieDir = new File(movies, "Se7en (1995)");
        assertTrue(movieDir.isDirectory());

        assertNull(journal.undo(journal.list().get(0)));
        assertTrue(src.isFile());
        assertEquals(300, src.length());
        assertFalse("the folder the move created is gone", movieDir.exists());
        assertTrue(journal.list().get(0).undone);
        assertNotNull("a second undo is refused", journal.undo(journal.list().get(0)));
    }

    @Test
    public void undoCopyDeletesOnlyAnUnchangedCopy() throws Exception {
        File src = file("Up.2009.mkv", 200, 4);
        OrganizeExecutor.run(plan(src), false, OrganizeExecutor.Conflict.SKIP, journal, null, null);
        File dst = new File(movies, "Up (2009)/Up (2009).mkv");
        try (FileOutputStream o = new FileOutputStream(dst, true)) {
            o.write(1);   // changed since
        }
        assertNotNull(journal.undo(journal.list().get(0)));
        assertTrue(dst.exists());
        assertTrue(src.exists());
    }

    @Test
    public void undoRefusesWhenTheOriginalPlaceIsTaken() throws Exception {
        File src = file("Alien.1979.mkv", 100, 7);
        OrganizeExecutor.run(plan(src), true, OrganizeExecutor.Conflict.SKIP, journal, null, null);
        file("Alien.1979.mkv", 10, 8);   // something else now lives at the old path
        assertNotNull(journal.undo(journal.list().get(0)));
        assertTrue(new File(movies, "Alien (1979)/Alien (1979).mkv").exists());
    }

    @Test
    public void cancelStopsBeforeTheNextFile() throws Exception {
        File a = file("A.Movie.2001.mkv", 10, 1);
        File b = file("B.Movie.2002.mkv", 10, 1);
        int[] calls = {0};
        List<OrganizeExecutor.Result> r = OrganizeExecutor.run(plan(a, b), true, OrganizeExecutor.Conflict.SKIP, journal,
                (i, t, f) -> calls[0]++, () -> calls[0] >= 1);
        assertEquals(1, r.size());
        assertTrue(b.exists());
    }

    @Test
    public void missingSourceIsReportedNotThrown() throws Exception {
        File src = file("Gone.2000.mkv", 10, 1);
        List<OrganizePlanner.Plan> p = plan(src);
        assertTrue(src.delete());
        assertEquals("failed", OrganizeExecutor.run(p, true, OrganizeExecutor.Conflict.SKIP, journal, null, null).get(0).status);
    }
}
