package com.jellyarr.app.services;

import android.content.Context;

import com.jellyarr.app.MediaStorageManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Downloads music into the Navidrome folder with yt-dlp. Python, yt-dlp and a JavaScript runtime (YouTube needs one)
 * come from Termux packages and live in their own folder ("music-tools"), so the libraries of Jellyfin and the other
 * services are never touched. ffmpeg is the one Jellyfin already has.
 */
public final class MusicDownloader {

    private MusicDownloader() {}

    public static final String[] FORMATS = {"opus", "mp3", "m4a"};
    private static final String PREFS = "jellyarr_music_dl";

    /** Termux packages to install; the rest (libraries) follows from their dependencies. */
    public static final String[] ROOTS = {"python", "python-yt-dlp", "nodejs-lts", "yt-dlp-ejs"};
    /** Never installed: ffmpeg comes from Jellyfin, pip is not needed, and the heavy JS runtimes are avoided. */
    public static final java.util.Set<String> SKIP = new java.util.HashSet<>(java.util.Arrays.asList(
            "ffmpeg", "python-pip", "python-ensurepip-wheels", "deno", "nodejs", "python-tkinter", "termux-tools"));

    public static File root() { return new File(TermuxConstants.TERMUX_FILES_DIR, "music-tools"); }
    public static File prefix() { return new File(root(), "usr"); }
    private static File marker() { return new File(root(), ".installed"); }

    public static boolean isInstalled() {
        return marker().exists() && new File(prefix(), "bin/python3").exists();
    }

    public static void markInstalled() {
        try { marker().createNewFile(); } catch (Throwable ignored) { }
    }

    public static void uninstall() {
        deleteTree(root());
    }

    private static void deleteTree(File f) {
        File[] kids = f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    public static String getFormat(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("format", "opus");
    }

    public static void setFormat(Context c, String f) {
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("format", f).apply();
    }

    /** ffmpeg of Jellyfin runs only with its own libraries: a small script gives yt-dlp a plain "ffmpeg". */
    private static File ffmpegDir() throws java.io.IOException {
        File jfBin = new File(TermuxConstants.TERMUX_PREFIX_DIR, "opt/jellyfin/bin");
        File jfLib = new File(TermuxConstants.TERMUX_PREFIX_DIR, "opt/jellyfin/lib");
        File dir = new File(root(), "bin");
        dir.mkdirs();
        for (String tool : new String[]{"ffmpeg", "ffprobe"}) {
            File real = new File(jfBin, tool);
            if (!real.exists()) continue;
            File w = new File(dir, tool);
            String script = "#!/system/bin/sh\nexport LD_LIBRARY_PATH=\"" + jfLib.getAbsolutePath() + ":"
                    + new File(TermuxConstants.TERMUX_PREFIX_DIR, "lib").getAbsolutePath() + "\"\nexec \""
                    + real.getAbsolutePath() + "\" \"$@\"\n";
            java.nio.file.Files.write(w.toPath(), script.getBytes(StandardCharsets.UTF_8));
            w.setExecutable(true, false);
        }
        return dir;
    }

    /** What the user typed: a link is used as it is, anything else is searched on YouTube. Null = refused. */
    public static String target(String input) {
        String t = input == null ? "" : input.trim();
        if (t.isEmpty() || t.startsWith("-")) return null;
        if (t.startsWith("http://") || t.startsWith("https://")) return t;
        return "ytsearch1:" + t;
    }

    /** Runs "import yt_dlp" once after the install; returns null when it works, else what went wrong. */
    public static String selfTest(Context c) {
        try {
            File prefix = prefix();
            ProcessBuilder pb = new ProcessBuilder(new File(prefix, "bin/python3").getAbsolutePath(), "-c",
                    "import yt_dlp, ssl, sqlite3; print(yt_dlp.version.__version__)");
            pb.redirectErrorStream(true);
            pb.environment().put("LD_LIBRARY_PATH", new File(prefix, "lib").getAbsolutePath());
            pb.environment().put("HOME", root().getAbsolutePath());
            pb.environment().put("OPENSSL_CONF", "/dev/null");
            Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null && sb.length() < 2000) sb.append(line).append('\n');
            }
            return p.waitFor() == 0 ? null : sb.toString().trim();
        } catch (Throwable t) {
            return String.valueOf(t.getMessage());
        }
    }

    public interface Listener {
        void onLine(String line);
    }

    /** Handle to stop a running download. */
    public static final class Job {
        volatile Process process;
        volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
            Process p = process;
            if (p != null) p.destroy();
        }
    }

    /** Blocking: run it on a background thread. Returns the exit code of yt-dlp (-1 = could not start). */
    public static int download(Context c, String input, Job job, Listener out) {
        String target = target(input);
        if (target == null) {
            out.onLine("Type a link or the name of a song.");
            return -1;
        }
        try {
            File prefix = prefix();
            File music = new File(NavidromePrefs.getMusicFolder(c));
            music.mkdirs();
            File tmp = new File(c.getCacheDir(), "tmp");
            tmp.mkdirs();
            File ff = ffmpegDir();
            File node = new File(prefix, "bin/node");
            String format = getFormat(c);
            List<String> cmd = new ArrayList<>();
            cmd.add(new File(prefix, "bin/python3").getAbsolutePath());
            cmd.add("-m");
            cmd.add("yt_dlp");
            cmd.add("--newline");
            cmd.add("--no-colors");
            cmd.add("--ignore-errors");
            cmd.add("-x");
            cmd.add("--audio-format");
            cmd.add(format);
            cmd.add("--audio-quality");
            cmd.add("0");
            cmd.add("--embed-metadata");
            cmd.add("--ffmpeg-location");
            cmd.add(ff.getAbsolutePath());
            cmd.add("--cache-dir");
            cmd.add(new File(root(), "cache").getAbsolutePath());
            if (node.exists()) {
                cmd.add("--js-runtimes");
                cmd.add("node:" + node.getAbsolutePath());
            }
            cmd.add("-o");
            cmd.add(music.getAbsolutePath() + "/%(artist,uploader,channel|Unknown)s/%(album|Singles)s/%(title)s.%(ext)s");
            cmd.add("--");
            cmd.add(target);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.directory(root());
            java.util.Map<String, String> env = pb.environment();
            String prefixLib = new File(prefix, "lib").getAbsolutePath();
            env.put("LD_LIBRARY_PATH", prefixLib);
            env.put("PATH", new File(prefix, "bin").getAbsolutePath() + ":" + ff.getAbsolutePath() + ":" + env.getOrDefault("PATH", ""));
            env.put("HOME", root().getAbsolutePath());
            env.put("TMPDIR", tmp.getAbsolutePath());
            env.put("PYTHONUNBUFFERED", "1");
            env.put("PYTHONIOENCODING", "utf-8");
            env.put("PYTHONDONTWRITEBYTECODE", "1");
            env.put("OPENSSL_CONF", "/dev/null");
            File cert = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/tls/cert.pem");
            if (!cert.exists()) cert = new File(prefix, "etc/tls/cert.pem");
            if (cert.exists()) {
                env.put("SSL_CERT_FILE", cert.getAbsolutePath());
                env.put("REQUESTS_CA_BUNDLE", cert.getAbsolutePath());
            }
            Process p = pb.start();
            job.process = p;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) out.onLine(line);
            }
            int code = p.waitFor();
            if (job.cancelled) return -2;
            return code;
        } catch (Throwable t) {
            out.onLine("Could not run the downloader: " + t.getMessage());
            return -1;
        }
    }
}
