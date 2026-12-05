package com.jellyarr.app.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class TermuxRepoTest {

    private static final String INDEX =
            "Package: app\nFilename: pool/a/app.deb\nDepends: runtime | other, libz (>= 1.2), ffmpeg\nSize: 10\n\n"
                    + "Package: deno\nFilename: pool/d/deno.deb\nSize: 500\n\n"
                    + "Package: nodejs-lts\nFilename: pool/n/node.deb\nDepends: libz\nSize: 40\n\n"
                    + "Package: ejs\nFilename: pool/e/ejs.deb\nDepends: deno | nodejs-lts, app\nSize: 1\n\n"
                    + "Package: runtime\nFilename: pool/r/runtime.deb\nDepends: libz\nSize: 5\n\n"
                    + "Package: libz\nFilename: pool/l/libz.deb\nSize: 1\n";

    private static List<TermuxRepo.Pkg> run(String... roots) throws Exception {
        Map<String, TermuxRepo.Pkg> idx = TermuxRepo.parse(new ByteArrayInputStream(INDEX.getBytes(StandardCharsets.UTF_8)));
        return TermuxRepo.closure(idx, new HashSet<>(Arrays.asList("ffmpeg", "deno")), roots);
    }

    private static String names(List<TermuxRepo.Pkg> l) {
        StringBuilder sb = new StringBuilder();
        for (TermuxRepo.Pkg p : l) sb.append(p.name).append(' ');
        return sb.toString().trim();
    }

    @Test
    public void dependenciesComeFirstAndEachOnce() throws Exception {
        assertEquals("libz runtime app", names(run("app")));
    }

    @Test
    public void skippedAlternativeFallsToTheNextChoice() throws Exception {
        String n = names(run("ejs"));
        assertTrue(n, n.contains("nodejs-lts"));
        assertTrue(n, !n.contains("deno"));
        assertTrue(n, n.endsWith("ejs"));
    }

    @Test
    public void skippedAndUnknownNamesAreNotInstalled() throws Exception {
        assertTrue(!names(run("app")).contains("ffmpeg"));
    }
}
