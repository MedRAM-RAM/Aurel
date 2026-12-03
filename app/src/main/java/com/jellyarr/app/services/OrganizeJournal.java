package com.jellyarr.app.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything the organizer moved or copied, kept in a small JSON file so any of it can be undone later.
 * Plain Java (no Android).
 */
public final class OrganizeJournal {

    private static final int MAX_ENTRIES = 400;

    public static final class Entry {
        public final long id;
        public final long time;
        public final long batch;
        public final boolean move;
        public final String src;
        public final String dst;
        public final long size;
        public final boolean replaced;
        public final boolean undone;
        final List<String> createdDirs;

        Entry(JSONObject o) {
            id = o.optLong("id");
            time = o.optLong("time");
            batch = o.optLong("batch");
            move = o.optBoolean("move");
            src = o.optString("src");
            dst = o.optString("dst");
            size = o.optLong("size");
            replaced = o.optBoolean("replaced");
            undone = o.optBoolean("undone");
            createdDirs = new ArrayList<>();
            JSONArray a = o.optJSONArray("dirs");
            for (int i = 0; a != null && i < a.length(); i++) createdDirs.add(a.optString(i));
        }

        public String name() {
            return new File(dst).getName();
        }
    }

    private final File file;

    public OrganizeJournal(File file) {
        this.file = file;
    }

    private synchronized JSONArray read() {
        try {
            if (!file.exists()) return new JSONArray();
            return new JSONArray(new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8"));
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private synchronized void write(JSONArray a) {
        try {
            File dir = file.getParentFile();
            if (dir != null) dir.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(a.toString().getBytes("UTF-8"));
            }
            if (!tmp.renameTo(file)) {
                file.delete();
                tmp.renameTo(file);
            }
        } catch (Throwable ignored) {
            // the journal only serves undo
        }
    }

    /** Newest first. */
    public synchronized List<Entry> list() {
        JSONArray a = read();
        List<Entry> out = new ArrayList<>();
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(new Entry(o));
        }
        return out;
    }

    synchronized void add(long batch, boolean move, File src, File dst, long size, boolean replaced, List<File> createdDirs) {
        try {
            JSONArray a = read();
            JSONObject o = new JSONObject();
            o.put("id", System.nanoTime());
            o.put("time", System.currentTimeMillis());
            o.put("batch", batch);
            o.put("move", move);
            o.put("src", src.getAbsolutePath());
            o.put("dst", dst.getAbsolutePath());
            o.put("size", size);
            o.put("replaced", replaced);
            JSONArray dirs = new JSONArray();
            for (File d : createdDirs) dirs.put(d.getAbsolutePath());
            o.put("dirs", dirs);
            a.put(o);
            while (a.length() > MAX_ENTRIES) a.remove(0);
            write(a);
        } catch (Throwable ignored) {
            // see write()
        }
    }

    private synchronized void markUndone(long id) {
        JSONArray a = read();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") == id) {
                try {
                    o.put("undone", true);
                } catch (Throwable ignored) {
                    // keep going
                }
            }
        }
        write(a);
    }

    /** Puts one operation back. Returns null on success, otherwise why not. */
    public String undo(Entry e) {
        if (e.undone) return "Already undone.";
        File src = new File(e.src);
        File dst = new File(e.dst);
        try {
            if (e.move) {
                if (!dst.isFile()) return "The moved file is no longer there.";
                if (src.exists()) return "The original place is taken by another file.";
                File dir = src.getParentFile();
                if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return "Cannot recreate the original folder.";
                if (!dst.renameTo(src)) {
                    OrganizeExecutor.copyVerified(dst, src);
                    if (!dst.delete()) return "Copied back, but the moved file could not be removed.";
                }
            } else {
                if (!dst.isFile()) return "The copy is no longer there.";
                if (dst.length() != e.size) return "The copy was changed since: not deleted.";
                if (!dst.delete()) return "Cannot delete the copy.";
            }
            // folders this operation created, deepest first, only when empty
            List<String> dirs = new ArrayList<>(e.createdDirs);
            java.util.Collections.sort(dirs, (x, y) -> y.length() - x.length());
            for (String d : dirs) {
                File f = new File(d);
                String[] left = f.list();
                if (f.isDirectory() && left != null && left.length == 0) f.delete();
            }
            markUndone(e.id);
            return null;
        } catch (Throwable t) {
            return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        }
    }
}
