package com.jellyarr.app.services;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Carries out an {@link OrganizePlanner} plan: moves or copies each file to its place, checks the size of what it
 * wrote, records every operation in the {@link OrganizeJournal} (so it can be undone) and reports file by file.
 * Plain Java (no Android).
 */
public final class OrganizeExecutor {

    private OrganizeExecutor() {}

    /** What to do when the destination already exists. */
    public enum Conflict {
        SKIP, REPLACE, KEEP_BOTH
    }

    public static final class Result {
        public final OrganizePlanner.Plan plan;
        public final File finalDestination;
        /** "done", "skipped" or "failed". */
        public final String status;
        public final String message;

        Result(OrganizePlanner.Plan plan, File finalDestination, String status, String message) {
            this.plan = plan;
            this.finalDestination = finalDestination;
            this.status = status;
            this.message = message;
        }

        public boolean ok() {
            return "done".equals(status);
        }
    }

    public interface Listener {
        /** Called before each file; {@code index} counts from 0. */
        void onFile(int index, int total, File src);
    }

    /** Runs the plan. A cancelled run stops before the next file; what was done stays done (and in the journal). */
    public static List<Result> run(List<OrganizePlanner.Plan> plans, boolean move, Conflict conflict,
                                   OrganizeJournal journal, Listener listener, BooleanSupplier cancelled) {
        long batch = System.currentTimeMillis();
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < plans.size(); i++) {
            if (cancelled != null && cancelled.getAsBoolean()) break;
            OrganizePlanner.Plan p = plans.get(i);
            if (listener != null) listener.onFile(i, plans.size(), p.source);
            out.add(one(p, move, conflict, journal, batch));
        }
        return out;
    }

    private static Result one(OrganizePlanner.Plan p, boolean move, Conflict conflict, OrganizeJournal journal, long batch) {
        File src = p.source;
        File dst = p.destination;
        try {
            if (!src.isFile()) return new Result(p, dst, "failed", "The file is no longer there.");
            if (src.equals(dst)) return new Result(p, dst, "skipped", "Already in place.");
            boolean replaced = false;
            if (dst.exists()) {
                if (conflict == Conflict.SKIP || (p.sameFile && !move)) {
                    return new Result(p, dst, "skipped", p.sameFile ? "The same file is already there." : "A file with that name is already there.");
                }
                if (conflict == Conflict.KEEP_BOTH) {
                    dst = uniqueName(dst);
                } else {
                    if (!dst.delete()) return new Result(p, dst, "failed", "Cannot replace the existing file.");
                    replaced = true;
                }
            }
            List<File> created = new ArrayList<>();
            File dir = dst.getParentFile();
            List<File> missing = new ArrayList<>();
            for (File d = dir; d != null && !d.exists(); d = d.getParentFile()) missing.add(d);
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return new Result(p, dst, "failed", "Cannot create " + dir.getName() + ".");
            created.addAll(missing);

            long size = src.length();
            if (move) {
                if (!src.renameTo(dst)) {
                    copyVerified(src, dst);
                    if (!src.delete()) return new Result(p, dst, "failed", "Copied, but the original could not be removed.");
                }
            } else {
                copyVerified(src, dst);
            }
            if (journal != null) journal.add(batch, move, src, dst, size, replaced, created);
            return new Result(p, dst, "done", replaced ? "Replaced the existing file." : "");
        } catch (Throwable t) {
            return new Result(p, dst, "failed", t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    /** "Name.mkv" -> "Name (2).mkv", "Name (3).mkv"... */
    static File uniqueName(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        String ext = dot > 0 ? n.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            File c = new File(f.getParentFile(), base + " (" + i + ")" + ext);
            if (!c.exists()) return c;
        }
        return new File(f.getParentFile(), base + " (" + System.currentTimeMillis() + ")" + ext);
    }

    /** Copies through a temporary name and renames, so a half-written file never has the final name. */
    static void copyVerified(File src, File dst) throws IOException {
        File tmp = new File(dst.getParentFile(), "." + dst.getName() + ".partial");
        byte[] buf = new byte[1 << 20];
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(tmp)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (tmp.length() != src.length()) {
            tmp.delete();
            throw new IOException("The copy is incomplete (storage full?).");
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("Cannot rename the copy.");
        }
    }
}
