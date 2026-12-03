package com.jellyarr.app.services;

import android.content.Context;
import android.util.Log;

import com.jellyarr.app.MediaStorageManager;
import com.jellyarr.app.model.ManagedService;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deletes finished downloads once they are in the library, after the time chosen in Settings > Automation
 * ({@link AutomationPrefs#getAfterImport}): right away, after 24 h / 3 days / 7 days of seeding, or never.
 *
 * <p>Only downloads for Radarr / Sonarr (Downloads/radarr, Downloads/sonarr) are touched, and only when every video
 * file in them was imported (Radarr / Sonarr import history, or an import by {@link AutoImport}). A torrent is removed
 * from Transmission with its files; a file Transmission does not know is deleted. Anything not imported is never
 * deleted.
 */
public final class TransmissionAutoCleanup {

    private static final String TAG = "TransmissionAutoCleanup";
    // Refuse to act if the device clock is obviously wrong (before Nov 2023): ages would be meaningless.
    private static final long MIN_SANE_CLOCK_MS = 1_700_000_000_000L;
    private static final long MIN_VIDEO_BYTES = 20L * 1024 * 1024;

    private TransmissionAutoCleanup() {}

    public static final class Result {
        public final boolean dryRun;
        public final int checked;
        public final int eligible;
        public final int removed;
        public final int failed;
        public final long eligibleBytes;
        public final long removedBytes;
        public final String skippedReason;

        Result(boolean dryRun, int checked, int eligible, int removed, int failed,
               long eligibleBytes, long removedBytes, String skippedReason) {
            this.dryRun = dryRun;
            this.checked = checked;
            this.eligible = eligible;
            this.removed = removed;
            this.failed = failed;
            this.eligibleBytes = eligibleBytes;
            this.removedBytes = removedBytes;
            this.skippedReason = skippedReason;
        }

        public String describe() {
            if (skippedReason != null) return "Skipped: " + skippedReason;
            if (dryRun) {
                return String.format(Locale.US, "%d download(s) already in the library would be deleted (%s).",
                        eligible, formatBytes(eligibleBytes));
            }
            return String.format(Locale.US, "Deleted %d download(s) already in the library (%s freed).",
                    removed, formatBytes(removedBytes))
                    + (failed > 0 ? "\nFailed: " + failed : "");
        }
    }

    public static String formatBytes(long bytes) {
        return com.jellyarr.app.util.Fmt.bytes(bytes);
    }

    private static boolean isVideo(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.matches(".*\\.(mkv|mp4|avi|mov|webm|m4v|ts|m2ts|wmv|mpg|mpeg)$") && !n.matches("(?:.*[^a-z])?sample(?:[^a-z].*)?");
    }

    private static boolean under(String path, List<String> roots) {
        for (String r : roots) if (path.equals(r) || path.startsWith(r + "/")) return true;
        return false;
    }

    /** One pass. When {@code dryRun} is true nothing is deleted and only what would be is counted. */
    public static synchronized Result run(Context ctx, boolean dryRun) {
        Context app = ctx.getApplicationContext();
        long delay = AutomationPrefs.afterImportDelayMs(AutomationPrefs.getAfterImport(app));
        if (delay < 0) return new Result(dryRun, 0, 0, 0, 0, 0, 0, "downloads are kept (Settings > Automation)");
        if (System.currentTimeMillis() < MIN_SANE_CLOCK_MS) {
            return new Result(dryRun, 0, 0, 0, 0, 0, 0, "device clock looks wrong");
        }
        MediaStorageManager msm = MediaStorageManager.getInstance(app);
        if (msm == null) return new Result(dryRun, 0, 0, 0, 0, 0, 0, "storage manager unavailable");

        List<String> roots = new ArrayList<>();
        for (File d : new File[]{msm.getRadarrDownloadsDir(), msm.getSonarrDownloadsDir(),
                new File(msm.getDownloadsDir(), "torrents/radarr"), new File(msm.getDownloadsDir(), "torrents/sonarr")}) {
            roots.add(d.getAbsolutePath());
        }
        Map<String, Long> imported = AutoImport.importedPaths(app);
        long now = System.currentTimeMillis();
        List<MediaStorageManager.TorrentInfo> torrents = msm.queryTransmissionTorrents();
        Set<String> torrentFiles = new HashSet<>();

        int checked = 0, eligible = 0, removed = 0, failed = 0;
        long eligibleBytes = 0, removedBytes = 0;

        // 1. torrents whose every video file is in the library
        for (MediaStorageManager.TorrentInfo t : torrents) {
            List<String> videos = new ArrayList<>();
            for (String fn : t.fileNames) {
                String path = new File(t.downloadDir, fn).getAbsolutePath();
                torrentFiles.add(path);
                File f = new File(path);
                if (isVideo(fn) && (!f.exists() || f.length() >= MIN_VIDEO_BYTES)) videos.add(path);
            }
            boolean complete = t.percentDone >= 1.0 && t.leftUntilDone == 0;
            if (!complete || t.downloadDir == null || !under(new File(t.downloadDir).getAbsolutePath(), roots)) continue;
            checked++;
            if (videos.isEmpty()) continue;
            long latest = 0;
            boolean all = true;
            for (String v : videos) {
                Long when = imported.get(v);
                if (when == null) { all = false; break; }
                latest = Math.max(latest, when);
            }
            if (!all || now - latest < delay) continue;
            eligible++;
            long size = Math.max(0L, t.sizeWhenDone);
            eligibleBytes += size;
            if (dryRun) continue;
            TransmissionHistoryTracker.noteRemoval(t.id, true, "auto-cleanup");
            if (msm.removeTransmissionTorrent(t.id, true)) {
                removed++;
                removedBytes += size;
                Log.i(TAG, "Removed imported torrent with data: " + t.name);
            } else {
                failed++;
                Log.w(TAG, "Could not remove torrent: " + t.name);
            }
        }

        // 2. files Transmission does not know (removed torrents, files saved by hand) that are in the library
        for (Map.Entry<String, Long> en : imported.entrySet()) {
            String path = en.getKey();
            if (!under(path, roots) || torrentFiles.contains(path)) continue;
            File f = new File(path);
            if (!f.isFile() || now - en.getValue() < delay) continue;
            checked++;
            eligible++;
            long size = f.length();
            eligibleBytes += size;
            if (dryRun) continue;
            if (f.delete()) {
                removed++;
                removedBytes += size;
                Log.i(TAG, "Deleted imported download: " + f.getName());
            } else {
                failed++;
            }
        }

        Result result = new Result(dryRun, checked, eligible, removed, failed, eligibleBytes, removedBytes, null);
        if (!dryRun) {
            AutomationPrefs.recordCleanupRun(app, result.describe());
            if (eligible > 0) {
                MediaServiceManager mgr = MediaServiceManager.getInstance();
                ManagedService tr = mgr != null ? mgr.getService("transmission") : null;
                if (tr != null) tr.appendLog("[Auto-cleanup] " + result.describe());
            }
        }
        return result;
    }
}
