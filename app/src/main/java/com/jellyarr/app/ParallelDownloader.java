package com.jellyarr.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Downloads one file with several connections at the same time (HTTP Range), each into its own place in the file.
 * A single connection to a release server is usually much slower than the line; several together use it.
 * Progress of each piece is saved in a small ".seg" file next to the target, so an interrupted download resumes.
 * Plain Java (no Android), so it can be tested against a local server.
 */
public final class ParallelDownloader {

    private ParallelDownloader() {}

    /** Files smaller than this are not worth splitting. */
    static final long MIN_BYTES = 16L * 1024 * 1024;

    public interface Progress {
        void onProgress(long done, long total);
    }

    /** What {@link #probe} learned: the size and the address the redirects end at. */
    public static final class Probe {
        public final long total;
        public final String url;

        Probe(long total, String url) {
            this.total = total;
            this.url = url;
        }
    }

    public static File segFile(File part) {
        return new File(part.getPath() + ".seg");
    }

    /**
     * Asks for the first byte only: tells whether the server answers ranges (206), the size of the file and where the
     * redirects end (so the pieces do not each follow them). Null when the file is small or ranges are not supported.
     */
    public static Probe probe(String url) {
        return probe(url, MIN_BYTES);
    }

    static Probe probe(String url, long minBytes) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "Jellyarr-Updater");
            c.setRequestProperty("Range", "bytes=0-0");
            if (c.getResponseCode() != 206) return null;
            String cr = c.getHeaderField("Content-Range");
            if (cr == null || !cr.contains("/")) return null;
            long total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim());
            if (total < minBytes) return null;
            return new Probe(total, c.getURL().toString());
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * Fills {@code part} (size {@code total}). Returns normally when the whole file is there; throws IOException
     * (progress kept for the next call) or CancellationException.
     */
    public static void download(String url, File part, long total, BooleanSupplier cancelled, Progress progress) throws Exception {
        download(url, part, total, cancelled, progress, total >= 64L * 1024 * 1024 ? 12 : 6);
    }

    static void download(String url, File part, long total, BooleanSupplier cancelled, Progress progress, int n) throws Exception {
        final long size = (total + n - 1) / n;
        final long[] start = new long[n];
        final long[] end = new long[n];
        final AtomicLongArray done = new AtomicLongArray(n);
        for (int i = 0; i < n; i++) {
            start[i] = i * size;
            end[i] = Math.min(total, start[i] + size) - 1;
        }
        File seg = segFile(part);
        if (!loadSegments(seg, total, n, done) || !part.exists() || part.length() != total) {
            for (int i = 0; i < n; i++) done.set(i, 0);
            try (RandomAccessFile r = new RandomAccessFile(part, "rw")) {
                r.setLength(total);
            }
        }
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[n];
        for (int i = 0; i < n; i++) {
            final int idx = i;
            threads[i] = new Thread(() -> {
                for (int tries = 0; tries < 4 && failure.get() == null; tries++) {
                    try {
                        fetchSegment(url, part, start[idx], end[idx], done, idx, failure, cancelled);
                        return;
                    } catch (CancellationException ce) {
                        failure.compareAndSet(null, ce);
                        return;
                    } catch (Throwable t) {
                        if (tries == 3) {
                            failure.compareAndSet(null, t);
                            return;
                        }
                        try {
                            Thread.sleep(1500L * (tries + 1));
                        } catch (InterruptedException ie) {
                            return;
                        }
                    }
                }
            }, "Jellyarr-UpdateSeg-" + i);
            threads[i].start();
        }
        long lastSave = 0;
        boolean alive = true;
        while (alive) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ie) {
                failure.compareAndSet(null, new CancellationException());
            }
            if (cancelled.getAsBoolean()) failure.compareAndSet(null, new CancellationException());
            long sum = 0;
            for (int i = 0; i < n; i++) sum += done.get(i);
            progress.onProgress(sum, total);
            long now = System.nanoTime() / 1_000_000L;
            if (now - lastSave > 1000) {
                saveSegments(seg, total, n, done);
                lastSave = now;
            }
            alive = false;
            for (Thread t : threads) {
                if (t.isAlive()) {
                    alive = true;
                    break;
                }
            }
        }
        saveSegments(seg, total, n, done);
        Throwable f = failure.get();
        if (f instanceof CancellationException) throw (CancellationException) f;
        if (f != null) throw new IOException("Download piece failed: " + f.getMessage());
        for (int i = 0; i < n; i++) {
            if (done.get(i) != end[i] - start[i] + 1) throw new IOException("Incomplete piece " + i);
        }
        seg.delete();
        progress.onProgress(total, total);
    }

    private static void fetchSegment(String url, File part, long start, long end, AtomicLongArray done, int idx,
                                     AtomicReference<Throwable> failure, BooleanSupplier cancelled) throws Exception {
        long from = start + done.get(idx);
        if (from > end) return;
        HttpURLConnection conn = null;
        RandomAccessFile raf = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "Jellyarr-Updater");
            conn.setRequestProperty("Range", "bytes=" + from + "-" + end);
            int rc = conn.getResponseCode();
            if (rc != 206) throw new IOException("HTTP " + rc);
            raf = new RandomAccessFile(part, "rw");
            raf.seek(from);
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[262144];
            int r;
            while (from <= end && (r = in.read(buf, 0, (int) Math.min(buf.length, end - from + 1))) != -1) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                if (failure.get() != null) return;
                raf.write(buf, 0, r);
                from += r;
                done.addAndGet(idx, r);
            }
            if (from <= end) throw new IOException("Piece ended early");
        } finally {
            try {
                if (raf != null) raf.close();
            } catch (Exception ignored) {
                // closing
            }
            if (conn != null) conn.disconnect();
        }
    }

    private static void saveSegments(File seg, long total, int n, AtomicLongArray done) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(total).append(' ').append(n).append('\n');
            for (int i = 0; i < n; i++) sb.append(done.get(i)).append(' ');
            File tmp = new File(seg.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
            if (!tmp.renameTo(seg)) {
                seg.delete();
                tmp.renameTo(seg);
            }
        } catch (Throwable ignored) {
            // progress is only an optimization for resuming
        }
    }

    /** Reads the saved progress; false when there is none or it belongs to a different file size. */
    private static boolean loadSegments(File seg, long total, int n, AtomicLongArray done) {
        try {
            if (!seg.exists()) return false;
            String[] lines = new String(java.nio.file.Files.readAllBytes(seg.toPath()), "UTF-8").split("\n");
            String[] head = lines[0].trim().split(" ");
            if (head.length != 2 || Long.parseLong(head[0]) != total || Integer.parseInt(head[1]) != n) return false;
            String[] v = lines[1].trim().split(" ");
            if (v.length != n) return false;
            for (int i = 0; i < n; i++) done.set(i, Math.max(0, Long.parseLong(v[i])));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
