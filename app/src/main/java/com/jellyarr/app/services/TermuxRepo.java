package com.jellyarr.app.services;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** The Termux package index (aarch64) and the list of packages a package needs, in install order. */
public final class TermuxRepo {

    public static final String[] MIRRORS = {
            "https://packages-cf.termux.dev/apt/termux-main/",
            "https://packages.termux.dev/apt/termux-main/",
            "https://grimler.se/termux/termux-main/"
    };

    public static final class Pkg {
        public final String name;
        public final String filename;
        public final String depends;
        public final long size;

        Pkg(String name, String filename, String depends, long size) {
            this.name = name;
            this.filename = filename;
            this.depends = depends;
            this.size = size;
        }
    }

    private TermuxRepo() {}

    /** Downloads and parses the index. Blocking. Throws when no mirror answers. */
    public static Map<String, Pkg> load() throws Exception {
        Exception last = null;
        for (String mirror : MIRRORS) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(mirror + "dists/stable/main/binary-aarch64/Packages.gz").openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "Jellyarr");
                if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
                try (InputStream in = new GZIPInputStream(new BufferedInputStream(c.getInputStream(), 65536))) {
                    return parse(in);
                }
            } catch (Exception e) {
                last = e;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        throw last != null ? last : new java.io.IOException("Termux package index not reachable");
    }

    static Map<String, Pkg> parse(InputStream in) throws java.io.IOException {
        Map<String, Pkg> out = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 65536)) {
            String line, name = null, file = null, dep = "";
            long size = 0;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) {
                    if (name != null && file != null) out.put(name, new Pkg(name, file, dep, size));
                    name = null; file = null; dep = ""; size = 0;
                } else if (line.startsWith("Package: ")) {
                    name = line.substring(9).trim().toLowerCase(Locale.ROOT);
                } else if (line.startsWith("Filename: ")) {
                    file = line.substring(10).trim();
                } else if (line.startsWith("Depends: ")) {
                    dep = line.substring(9).trim();
                } else if (line.startsWith("Size: ")) {
                    try { size = Long.parseLong(line.substring(6).trim()); } catch (NumberFormatException ignored) { }
                }
            }
            if (name != null && file != null) out.put(name, new Pkg(name, file, dep, size));
        }
        return out;
    }

    /**
     * The roots and everything they need, dependencies first. Names in {@code skip} are never taken (and an
     * alternative "a | b" falls to the next choice), so heavy optional choices can be avoided.
     */
    public static List<Pkg> closure(Map<String, Pkg> index, Set<String> skip, String... roots) {
        LinkedHashMap<String, Pkg> order = new LinkedHashMap<>();
        Set<String> visiting = new HashSet<>();
        for (String r : roots) visit(index, skip, r.toLowerCase(Locale.ROOT), order, visiting);
        return new ArrayList<>(order.values());
    }

    private static void visit(Map<String, Pkg> index, Set<String> skip, String name,
                              LinkedHashMap<String, Pkg> order, Set<String> visiting) {
        if (order.containsKey(name) || !visiting.add(name)) return;
        Pkg p = index.get(name);
        if (p == null) return;
        if (!p.depends.isEmpty()) {
            for (String dep : p.depends.split(",")) {
                for (String alt : dep.split("\\|")) {
                    String n = alt.replaceAll("\\(.*?\\)", "").trim().toLowerCase(Locale.ROOT);
                    if (n.isEmpty() || skip.contains(n) || !index.containsKey(n)) continue;
                    visit(index, skip, n, order, visiting);
                    break;   // the first usable alternative is enough
                }
            }
        }
        order.put(name, p);
    }
}
