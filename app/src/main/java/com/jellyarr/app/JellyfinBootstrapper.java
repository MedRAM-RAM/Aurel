package com.jellyarr.app;

import android.content.Context;
import android.system.Os;
import android.util.Log;

import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Enumeration;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import android.os.PowerManager;
import android.os.StatFs;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;

public class JellyfinBootstrapper {

    private static final String TAG = "JellyfinBootstrapper";
    private static final String INITIALIZED_MARKER_FILE = ".jellyfin_initialized_v12.4.0";
    private static final String LEGACY_V123_MARKER_FILE = ".jellyfin_initialized_v12.3.0";
    private static final String[] ASSET_PARTS = {
            "jellyfin-bootstrap.tar.xz.part_aa",
            "jellyfin-bootstrap.tar.xz.part_ab",
            "jellyfin-bootstrap.tar.xz.part_ac"
    };
    private static final long MIN_REQUIRED_BYTES = 1000L * 1024L * 1024L; // ~1.0 GB minimum required free space
    /** The runtime archive (.NET + Jellyfin + FFmpeg) is a release asset, not part of the APK. */
    static final String RUNTIME_URL =
            "https://github.com/MedRAM-RAM/Jellyarr/releases/download/runtime-12.4.0/jellyfin-bootstrap.tar.xz";
    static final String RUNTIME_SHA256 = "b46a06d949ee20c7c49d2a21c7da1259d026c9e55715f2efcabc10edf7230444";
    private static final long RUNTIME_SIZE = 137019436L;
    private static final String RUNTIME_DIR = "runtime-download";
    private static volatile String lastError = null;

    /** Concatenates the split asset parts lazily so the archive is never copied to disk. */
    private static InputStream openPartsStream(final Context context, final List<String> parts) {
        final java.util.Iterator<String> it = parts.iterator();
        return new SequenceInputStream(new Enumeration<InputStream>() {
            @Override public boolean hasMoreElements() { return it.hasNext(); }
            @Override public InputStream nextElement() {
                try {
                    return context.getAssets().open(it.next());
                } catch (java.io.IOException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }


    /** True when this build still carries the archive inside the APK (older builds); newer ones download it. */
    private static boolean hasBundledParts(Context context) {
        try {
            String[] all = context.getAssets().list("");
            if (all != null) for (String a : all) if (a.startsWith("jellyfin-bootstrap.tar.xz.part_")) return true;
        } catch (Exception ignored) {}
        return false;
    }

    static String sha256(File f) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            int r;
            while ((r = in.read(b)) != -1) md.update(b, 0, r);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * Downloads the runtime archive into {@code archive}: several connections when the server allows ranges, one
     * resumable connection otherwise; up to 5 tries, each continuing where the last stopped. Checks the SHA-256.
     */
    private static void downloadRuntime(File archive, ProgressCallback callback) throws Exception {
        File dir = archive.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        if (archive.exists() && archive.length() == RUNTIME_SIZE && !ParallelDownloader.segFile(archive).exists()
                && RUNTIME_SHA256.equals(sha256(archive))) {
            return;   // a complete, checked copy from an earlier try
        }
        final long[] last = {0};
        ParallelDownloader.Progress prog = (done, total) -> {
            long now = System.currentTimeMillis();
            if (callback == null || (now - last[0] < 500 && done < total)) return;
            last[0] = now;
            int pct = 12 + (int) (26L * done / Math.max(1, total));
            callback.onProgress("Downloading Jellyfin runtime: " + formatSize(done) + " / " + formatSize(total), pct);
        };
        Exception failure = null;
        boolean parallel = true;
        for (int attempt = 1; attempt <= 5; attempt++) {
            try {
                if (parallel) {
                    ParallelDownloader.Probe pr = ParallelDownloader.probe(RUNTIME_URL);
                    if (pr != null) {
                        ParallelDownloader.download(pr.url, archive, pr.total, () -> false, prog);
                        break;
                    }
                    parallel = false;
                }
                singleDownload(archive, prog);
                break;
            } catch (Exception e) {
                failure = e;
                Log.w(TAG, "Runtime download try " + attempt + " failed: " + e);
                if (attempt >= 3) parallel = false;
                if (attempt == 5) throw e;
                Thread.sleep(2000L * attempt);
            }
        }
        if (archive.length() != RUNTIME_SIZE || !RUNTIME_SHA256.equals(sha256(archive))) {
            archive.delete();
            ParallelDownloader.segFile(archive).delete();
            throw new java.io.IOException("The downloaded runtime failed its checksum; try again");
        }
    }

    /** One connection, continuing a partial file with a Range request. */
    private static void singleDownload(File archive, ParallelDownloader.Progress prog) throws Exception {
        ParallelDownloader.segFile(archive).delete();
        long have = archive.exists() ? archive.length() : 0;
        if (have > RUNTIME_SIZE) { archive.delete(); have = 0; }
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(RUNTIME_URL).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "Jellyarr-Setup");
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int rc = c.getResponseCode();
            if (rc == 416) { archive.delete(); throw new java.io.IOException("HTTP 416"); }
            if (rc != 200 && rc != 206) throw new java.io.IOException("HTTP " + rc);
            boolean append = rc == 206;
            if (!append) have = 0;
            try (InputStream in = new BufferedInputStream(c.getInputStream(), 1 << 18);
                 FileOutputStream out = new FileOutputStream(archive, append)) {
                byte[] b = new byte[1 << 16];
                int r;
                long done = have;
                while ((r = in.read(b)) != -1) {
                    out.write(b, 0, r);
                    done += r;
                    prog.onProgress(done, RUNTIME_SIZE);
                }
            }
        } finally {
            c.disconnect();
        }
    }

    public interface ProgressCallback {
        void onProgress(String statusMessage, int percent);
    }

    public static String getLastError() {
        return lastError;
    }

    private static void setLastError(String error) {
        lastError = error;
    }

    private static String formatSize(long bytes) {
        return com.jellyarr.app.util.Fmt.bytes(bytes);
    }

    private static final Object EXTRACT_LOCK = new Object();
    private static volatile Boolean isInitializedCached = null;

    public static boolean isInitialized(Context context) {
        if (isInitializedCached != null && isInitializedCached) {
            return true;
        }
        File marker = new File(TermuxConstants.TERMUX_FILES_DIR, INITIALIZED_MARKER_FILE);
        File jellyfinDll = new File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/jellyfin/jellyfin.dll");
        File dotnetBin = new File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/dotnet/dotnet");
        File ffmpegBin = new File(TermuxConstants.TERMUX_PREFIX_DIR, "opt/jellyfin/bin/ffmpeg");
        boolean ready = marker.exists() && jellyfinDll.exists() && dotnetBin.exists() && ffmpegBin.exists();
        if (ready) {
            isInitializedCached = true;
        }
        return ready;
    }

    /**
     * Completely purges the replaceable runtime files and marker to allow a clean reinstall.
     * Note: Does NOT touch persistent user data in ~/.local/share/jellyfin or configs in ~/.config/jellyfin.
     */
    public static boolean reinstallRuntime(Context context, ProgressCallback callback) {
        synchronized (EXTRACT_LOCK) {
            isInitializedCached = false;
            lastError = null;
            if (callback != null) {
                callback.onProgress("Clearing previous runtime...", 0);
            }
            File marker = new File(TermuxConstants.TERMUX_FILES_DIR, INITIALIZED_MARKER_FILE);
            if (marker.exists()) {
                marker.delete();
            }
            File marker123 = new File(TermuxConstants.TERMUX_FILES_DIR, LEGACY_V123_MARKER_FILE);
            if (marker123.exists()) {
                marker123.delete();
            }
            File legacyMarker = new File(TermuxConstants.TERMUX_FILES_DIR, ".jellyfin_initialized_v10.11.11");
            if (legacyMarker.exists()) {
                legacyMarker.delete();
            }
            File v121Marker = new File(TermuxConstants.TERMUX_FILES_DIR, ".jellyfin_initialized_v12.1.0");
            if (v121Marker.exists()) {
                v121Marker.delete();
            }
            File prefixDir = TermuxConstants.TERMUX_PREFIX_DIR;
            if (prefixDir.exists()) {
                deleteRecursively(prefixDir);
            }
            return initializeInternal(context, callback);
        }
    }

    private static boolean deleteRecursively(File fileOrDir) {
        return com.jellyarr.app.util.Files.deleteRecursively(fileOrDir);
    }

    private static void ensureParentWritable(File file) {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null) {
            if (!parent.exists()) {
                parent.mkdirs();
            }
            try {
                parent.setWritable(true, false);
                parent.setExecutable(true, false);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Phase 14: Cross-package migration is NOT possible due to Android UID sandbox isolation.
     * /data/data/com.termux/ (UID u0_a1598) cannot be read by com.jellyarr.app (UID u0_a1599).
     * Jellyarr starts with a fresh independent server instance under its own sandbox.
     * Users must reconfigure their Jellyfin server (add libraries, create accounts, etc.).
     */

    public static void ensureNetworkConfig(Context context) {
        try {
            File etcDir = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc");
            if (!etcDir.exists()) etcDir.mkdirs();

            File hostsFile = new File(etcDir, "hosts");
            String hostsContent = "127.0.0.1 localhost\n::1 ip6-localhost\n";
            try (FileOutputStream out = new FileOutputStream(hostsFile)) {
                out.write(hostsContent.getBytes());
            }

            File resolvFile = new File(etcDir, "resolv.conf");
            String resolvContent = "nameserver 8.8.8.8\nnameserver 1.1.1.1\n";
            try (FileOutputStream out = new FileOutputStream(resolvFile)) {
                out.write(resolvContent.getBytes());
            }

            // Ensure CA Root certificate symlinks for OpenSSL and .NET SslStream
            File certPem = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/tls/cert.pem");
            if (certPem.exists()) {
                File sslDir = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/ssl");
                if (!sslDir.exists()) sslDir.mkdirs();
                File sslCertsDir = new File(sslDir, "certs");
                if (!sslCertsDir.exists()) sslCertsDir.mkdirs();

                File sslCertPem = new File(sslDir, "cert.pem");
                if (!sslCertPem.exists()) {
                    try {
                        Os.symlink(certPem.getAbsolutePath(), sslCertPem.getAbsolutePath());
                    } catch (Exception ignored) {}
                }

                File caCertsCrt = new File(sslCertsDir, "ca-certificates.crt");
                if (!caCertsCrt.exists()) {
                    try {
                        Os.symlink(certPem.getAbsolutePath(), caCertsCrt.getAbsolutePath());
                    } catch (Exception ignored) {}
                }

                File pkiDir = new File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/pki/tls/certs");
                if (!pkiDir.exists()) pkiDir.mkdirs();
                File pkiBundle = new File(pkiDir, "ca-bundle.crt");
                if (!pkiBundle.exists()) {
                    try {
                        Os.symlink(certPem.getAbsolutePath(), pkiBundle.getAbsolutePath());
                    } catch (Exception ignored) {}
                }
            }

            // Ensure Jellyfin network configuration explicitly enables binding across all interfaces (0.0.0.0)
            ensureJellyfinNetworkXml();
            ensureStorageSymlinks();
            ensureNativeLibrarySymlinks();
        } catch (Exception e) {
            Log.e(TAG, "Failed to write network config: " + e.getMessage(), e);
        }
    }

    public static void ensureStorageSymlinks() {
        try {
            File homeDir = TermuxConstants.TERMUX_HOME_DIR;
            if (!homeDir.exists()) homeDir.mkdirs();

            // 1. Symlink /storage/emulated/0 to ~/storage/shared
            File storageDir = new File(homeDir, "storage");
            if (!storageDir.exists()) storageDir.mkdirs();

            File sharedLink = new File(storageDir, "shared");
            if (!sharedLink.exists()) {
                try {
                    Os.symlink("/storage/emulated/0", sharedLink.getAbsolutePath());
                    Log.i(TAG, "Created storage symlink ~/storage/shared -> /storage/emulated/0");
                } catch (Exception e) {
                    Log.w(TAG, "Failed to create ~/storage/shared symlink: " + e.getMessage());
                }
            }

            // 2. Symlink /storage to ~/storage/external (for SD cards / USB OTG)
            File extLink = new File(storageDir, "external");
            if (!extLink.exists()) {
                try {
                    Os.symlink("/storage", extLink.getAbsolutePath());
                    Log.i(TAG, "Created storage symlink ~/storage/external -> /storage");
                } catch (Exception e) {
                    Log.w(TAG, "Failed to create ~/storage/external symlink: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to create storage symlinks: " + e.getMessage(), e);
        }
    }

    public static void ensureJellyfinNetworkXml() {
        try {
            File configDir = new File(TermuxConstants.TERMUX_HOME_DIR, ".config/jellyfin");
            if (!configDir.exists()) configDir.mkdirs();

            File networkXml = new File(configDir, "network.xml");
            String xmlContent = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<NetworkConfiguration xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n"
                    + "  <RequireHttps>false</RequireHttps>\n"
                    + "  <InternalHttpPort>8096</InternalHttpPort>\n"
                    + "  <InternalHttpsPort>8920</InternalHttpsPort>\n"
                    + "  <PublicHttpPort>8096</PublicHttpPort>\n"
                    + "  <PublicHttpsPort>8920</PublicHttpsPort>\n"
                    + "  <AutoRunWebApp>false</AutoRunWebApp>\n"
                    + "  <EnableRemoteAccess>true</EnableRemoteAccess>\n"
                    // no router port mapping: it needs the internet and is of no use on a home network
                    + "  <EnableUPnP>false</EnableUPnP>\n"
                    + "  <LocalNetworkAddresses />\n"
                    + "  <LocalNetworkSubnets />\n"
                    + "  <KnownProxies />\n"
                    + "  <IgnoreVirtualInterfaces>false</IgnoreVirtualInterfaces>\n"
                    + "  <VirtualInterfaceNames />\n"
                    + "  <EnablePublishedServerUriByRequest>true</EnablePublishedServerUriByRequest>\n"
                    + "</NetworkConfiguration>";
            try (FileOutputStream out = new FileOutputStream(networkXml)) {
                out.write(xmlContent.getBytes());
            }
            Log.i(TAG, "Written network.xml enabling remote access and virtual interface binding.");
            JellyfinEncodingConfig.ensureDefaultEncodingXml(null);
        } catch (Exception e) {
            Log.e(TAG, "Failed to write network.xml: " + e.getMessage(), e);
        }
    }

    public static void ensureNativeLibrarySymlinks() {
        try {
            File libDir = new File(TermuxConstants.TERMUX_PREFIX_DIR, "lib");
            if (!libDir.exists() || !libDir.isDirectory()) return;

            // 1. Repair libexpat.so.1 soname symlink if missing or pointing to non-existent target
            File expatLink = new File(libDir, "libexpat.so.1");
            boolean repairExpat = false;
            try {
                if (!expatLink.exists()) {
                    repairExpat = true;
                } else {
                    File target = expatLink.getCanonicalFile();
                    if (!target.exists()) repairExpat = true;
                }
            } catch (Throwable t) {
                repairExpat = true;
            }

            if (repairExpat) {
                File[] expatCandidates = libDir.listFiles((dir, name) -> name.startsWith("libexpat.so.1.") && !name.endsWith(".tmp"));
                if (expatCandidates != null && expatCandidates.length > 0) {
                    File best = expatCandidates[0];
                    for (File f : expatCandidates) {
                        if (f.isFile() && f.length() > 0) {
                            best = f;
                            break;
                        }
                    }
                    try {
                        expatLink.delete();
                        Os.symlink(best.getName(), expatLink.getAbsolutePath());
                        Log.i(TAG, "Repaired native library symlink: libexpat.so.1 -> " + best.getName());
                    } catch (Throwable e) {
                        Log.w(TAG, "Failed to repair libexpat.so.1 symlink: " + e.getMessage());
                    }
                }
            }

            // 2. Also ensure libexpat.so points to a valid file
            File expatSo = new File(libDir, "libexpat.so");
            if (!expatSo.exists() && expatLink.exists()) {
                try {
                    Os.symlink("libexpat.so.1", expatSo.getAbsolutePath());
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureNativeLibrarySymlinks error: " + t.getMessage());
        }
    }

    public static boolean initializeIfNeeded(Context context) {
        return initializeIfNeeded(context, null);
    }

    public static boolean initializeIfNeeded(Context context, ProgressCallback callback) {
        synchronized (EXTRACT_LOCK) {
            return initializeInternal(context, callback);
        }
    }

    private static boolean initializeInternal(Context context, ProgressCallback callback) {
        lastError = null;
        ensureNetworkConfig(context);
        patchJellyfin124Version(context);
        if (isInitialized(context)) {
            Log.i(TAG, "Jellyfin environment already initialized.");
            if (callback != null) {
                callback.onProgress("Runtime verified and ready", 100);
            }
            return true;
        }

        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wakeLock = null;
        if (pm != null) {
            try {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jellyarr:BootstrapWakeLock");
                wakeLock.acquire(40 * 60 * 1000L);
            } catch (Exception e) {
                Log.w(TAG, "Failed to acquire bootstrap WakeLock: " + e.getMessage());
            }
        }

        try {
            File filesDir = TermuxConstants.TERMUX_FILES_DIR;
            try {
                if (!filesDir.exists()) {
                    filesDir.mkdirs();
                }
                StatFs stat = new StatFs(filesDir.getAbsolutePath());
                long availableBytes = stat.getAvailableBytes();
                Log.i(TAG, "Available internal storage: " + formatSize(availableBytes));
                if (availableBytes < MIN_REQUIRED_BYTES) {
                    String err = "Insufficient internal storage: " + formatSize(availableBytes)
                            + " free, but at least " + formatSize(MIN_REQUIRED_BYTES) + " is required to unpack Jellyfin runtime.";
                    Log.e(TAG, err);
                    setLastError(err);
                    if (callback != null) {
                        callback.onProgress(err, 0);
                    }
                    return false;
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to inspect available storage: " + e.getMessage());
            }

            if (callback != null) {
                callback.onProgress("Preparing runtime packages...", 10);
            }
            Log.i(TAG, "Initializing Jellyfin self-contained environment...");
            File marker = new File(TermuxConstants.TERMUX_FILES_DIR, INITIALIZED_MARKER_FILE);
            if (marker.exists()) {
                marker.delete();
            }
            File marker123 = new File(TermuxConstants.TERMUX_FILES_DIR, LEGACY_V123_MARKER_FILE);
            if (marker123.exists()) {
                marker123.delete();
            }
            File legacyMarker = new File(TermuxConstants.TERMUX_FILES_DIR, ".jellyfin_initialized_v10.11.11");
            if (legacyMarker.exists()) {
                legacyMarker.delete();
            }
            File v121Marker = new File(TermuxConstants.TERMUX_FILES_DIR, ".jellyfin_initialized_v12.1.0");
            if (v121Marker.exists()) {
                v121Marker.delete();
            }

            File prefixDir = TermuxConstants.TERMUX_PREFIX_DIR;
            // Purge incomplete or uninitialized prefix directory to guarantee clean slate and avoid EACCES collisions
            if (prefixDir.exists()) {
                Log.i(TAG, "Purging uninitialized/incomplete prefix directory before extraction: " + prefixDir);
                deleteRecursively(prefixDir);
            }
            if (!prefixDir.exists()) {
                prefixDir.mkdirs();
            }
            try {
                prefixDir.setWritable(true, false);
                prefixDir.setExecutable(true, false);
            } catch (Exception ignored) {}

            List<String> partFiles = new ArrayList<>();
            File archive = null;
            if (hasBundledParts(context)) {
                Log.i(TAG, "Locating split bootstrap asset parts...");
                try {
                    String[] allAssets = context.getAssets().list("");
                    if (allAssets != null) {
                        for (String asset : allAssets) {
                            if (asset.startsWith("jellyfin-bootstrap.tar.xz.part_")) partFiles.add(asset);
                        }
                        Collections.sort(partFiles);
                    }
                } catch (Exception ignored) {}
                if (partFiles.isEmpty()) Collections.addAll(partFiles, ASSET_PARTS);
                Log.i(TAG, "Found bootstrap asset parts: " + partFiles);
            } else {
                archive = new File(context.getFilesDir(), RUNTIME_DIR + "/jellyfin-bootstrap.tar.xz");
                if (callback != null) callback.onProgress("Downloading Jellyfin runtime...", 12);
                try {
                    downloadRuntime(archive, callback);
                } catch (Exception e) {
                    String err = "Could not download the Jellyfin runtime: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())
                            + ". Check the internet connection and try again.";
                    Log.e(TAG, err, e);
                    setLastError(err);
                    if (callback != null) callback.onProgress(err, 0);
                    return false;
                }
            }

            if (callback != null) {
                callback.onProgress("Extracting Jellyfin runtime & FFmpeg...", 40);
            }
            Log.i(TAG, "Streaming bootstrap archive parts through XZ + tar (no intermediate cache copy)...");
            try (InputStream fileIn = new BufferedInputStream(archive != null ? new java.io.FileInputStream(archive) : openPartsStream(context, partFiles), 1 << 16);
                 XZCompressorInputStream xzIn = new XZCompressorInputStream(fileIn);
                 TarArchiveInputStream tarIn = new TarArchiveInputStream(xzIn)) {

                TarArchiveEntry entry;
                byte[] buffer = new byte[65536];
                int extractedCount = 0;
                String canonicalDestPath = prefixDir.getCanonicalPath();
                while ((entry = tarIn.getNextTarEntry()) != null) {
                    String name = entry.getName();
                    while (name.startsWith("./") || name.startsWith("/")) {
                        name = name.startsWith("./") ? name.substring(2) : name.substring(1);
                    }
                    File targetFile = new File(prefixDir, name);
                    if (name.contains("..") || !targetFile.toPath().normalize().startsWith(prefixDir.toPath().normalize())) {
                        throw new SecurityException("Zip slip detected in archive entry: " + name);
                    }
                    String canonicalTargetPath = targetFile.getCanonicalPath();
                    if (!canonicalTargetPath.startsWith(canonicalDestPath + File.separator) && !canonicalTargetPath.equals(canonicalDestPath)) {
                        throw new SecurityException("Zip slip detected in archive entry: " + name);
                    }

                    if (entry.isDirectory()) {
                        targetFile.mkdirs();
                        try {
                            targetFile.setWritable(true, false);
                            targetFile.setReadable(true, false);
                            targetFile.setExecutable(true, false);
                        } catch (Exception ignored) {}
                    } else if (entry.isSymbolicLink()) {
                        ensureParentWritable(targetFile);
                        if (targetFile.exists()) {
                            deleteRecursively(targetFile);
                        }
                        try {
                            Os.symlink(entry.getLinkName(), targetFile.getAbsolutePath());
                        } catch (Exception e) {
                            Log.w(TAG, "Failed to create symlink " + targetFile + " -> " + entry.getLinkName() + ": " + e.getMessage());
                        }
                    } else {
                        ensureParentWritable(targetFile);
                        if (targetFile.exists()) {
                            if (!targetFile.delete()) {
                                try {
                                    targetFile.setWritable(true, false);
                                    targetFile.delete();
                                } catch (Exception ignored) {}
                            }
                        }
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(targetFile))) {
                            int count;
                            while ((count = tarIn.read(buffer, 0, buffer.length)) != -1) {
                                out.write(buffer, 0, count);
                            }
                        }
                        int mode = entry.getMode();
                        if (mode != 0) {
                            try {
                                Os.chmod(targetFile.getAbsolutePath(), mode);
                            } catch (Exception ignored) {}
                        }
                    }
                    extractedCount++;
                    if (callback != null && extractedCount % 100 == 0) {
                        int pct = Math.min(88, 40 + (extractedCount / 50));
                        callback.onProgress("Extracting runtime files (" + extractedCount + ")...", pct);
                    }
                }
                Log.i(TAG, "Extracted " + extractedCount + " entries from tar.xz!");
            }
            if (archive != null) {
                archive.delete();   // 130 MB no longer needed
                ParallelDownloader.segFile(archive).delete();
            }


            if (callback != null) {
                callback.onProgress("Configuring permissions & binaries...", 90);
            }
            File dotnetBin = new File(prefixDir, "lib/dotnet/dotnet");
            if (dotnetBin.exists()) {
                Os.chmod(dotnetBin.getAbsolutePath(), 0755);
            }
            File ffmpegBin = new File(prefixDir, "opt/jellyfin/bin/ffmpeg");
            if (ffmpegBin.exists()) {
                Os.chmod(ffmpegBin.getAbsolutePath(), 0755);
            }

            File libDir = new File(prefixDir, "lib");
            if (!libDir.exists()) libDir.mkdirs();
            File prefixMono = new File(libDir, "libMonoPosixHelper.so");
            if (!prefixMono.exists()) {
                try (InputStream in = context.getAssets().open("libMonoPosixHelper.so");
                     OutputStream out = new FileOutputStream(prefixMono)) {
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                } catch (Throwable ignored) {}
            }
            if (prefixMono.exists()) {
                try { Os.chmod(prefixMono.getAbsolutePath(), 0755); } catch (Throwable ignored) {}
            }

            File jellyfinDll = new File(prefixDir, "lib/jellyfin/jellyfin.dll");
            Log.i(TAG, "Post-extraction check: dotnetBin=" + dotnetBin.getAbsolutePath() + " exists=" + dotnetBin.exists() + ", jellyfinDll=" + jellyfinDll.getAbsolutePath() + " exists=" + jellyfinDll.exists());

            ensureNativeLibrarySymlinks();
            patchJellyfin124Version(context);

            if (!marker.getParentFile().exists()) {
                marker.getParentFile().mkdirs();
            }
            marker.createNewFile();
            isInitializedCached = null;

            if (!isInitialized(context)) {
                StringBuilder missing = new StringBuilder();
                if (!marker.exists()) missing.append("marker file, ");
                if (!jellyfinDll.exists()) missing.append("jellyfin.dll, ");
                if (!dotnetBin.exists()) missing.append("dotnet binary, ");
                if (!ffmpegBin.exists()) missing.append("ffmpeg binary, ");
                String missingFiles = missing.length() > 2 ? missing.substring(0, missing.length() - 2) : "unknown components";
                String valErr = "Extraction finished but validation failed: missing " + missingFiles;
                Log.e(TAG, valErr);
                setLastError(valErr);
                if (callback != null) {
                    callback.onProgress(valErr, 0);
                }
                return false;
            }

            ensureNetworkConfig(context);
            BackupRestoreManager.autoRestoreJellyfinDatabaseIfNeeded(context);
            Log.i(TAG, "Jellyfin self-contained environment initialized successfully!");
            if (callback != null) {
                callback.onProgress("Runtime installation complete!", 100);
            }
            return true;

        } catch (Exception e) {
            Log.e(TAG, "Failed to initialize Jellyfin bootstrap environment", e);
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            String fullErr = "Bootstrap extraction failed: " + errorMsg;
            setLastError(fullErr);
            if (callback != null) {
                callback.onProgress(fullErr, 0);
            }
            return false;
        } finally {
            if (wakeLock != null && wakeLock.isHeld()) {
                try {
                    wakeLock.release();
                } catch (Exception ignored) {}
            }
        }
    }

    public static void patchJellyfin124Version(Context context) {
        try {
            File jfLibDir = new File(TermuxConstants.TERMUX_PREFIX_DIR, "lib/jellyfin");
            if (!jfLibDir.exists() || !jfLibDir.isDirectory()) return;

            File patchMarker = new File(jfLibDir, ".version_12_4_0_patched");
            if (patchMarker.exists()) return;

            Log.i(TAG, "Applying Jellyfin 12.4.0 in-place version patcher...");

            // ECMA-335 CLI Assembly & AssemblyRef table binary row pattern:
            // Major=12 (0x000c), Minor=3 (0x0003), Build=0 (0x0000), Revision=0 (0x0000)
            byte[] oldAsmBytes = new byte[] { 0x0c, 0x00, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00 };
            byte[] newAsmBytes = new byte[] { 0x0c, 0x00, 0x04, 0x00, 0x00, 0x00, 0x00, 0x00 };

            byte[] u16OldFull = "12.3.0".getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
            byte[] u16NewFull = "12.4.0".getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
            byte[] u16OldShort = "12.3".getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
            byte[] u16NewShort = "12.4".getBytes(java.nio.charset.StandardCharsets.UTF_16LE);

            byte[] u8OldFull = "12.3.0".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] u8NewFull = "12.4.0".getBytes(java.nio.charset.StandardCharsets.UTF_8);

            patchDirectory(jfLibDir, oldAsmBytes, newAsmBytes, u16OldFull, u16NewFull, u16OldShort, u16NewShort, u8OldFull, u8NewFull);

            File webDir = new File(jfLibDir, "jellyfin-web");
            if (webDir.exists() && webDir.isDirectory()) {
                patchWebDirectory(webDir);
            }

            patchMarker.createNewFile();
            Log.i(TAG, "Jellyfin 12.4.0 in-place version patcher completed successfully!");
        } catch (Throwable t) {
            Log.w(TAG, "Notice during Jellyfin 12.4.0 version patching: " + t.getMessage());
        }
    }

    private static void patchDirectory(File dir, byte[] oldAsm, byte[] newAsm,
                                       byte[] u16OldFull, byte[] u16NewFull,
                                       byte[] u16OldShort, byte[] u16NewShort,
                                       byte[] u8OldFull, byte[] u8NewFull) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (!"jellyfin-web".equals(f.getName())) {
                    patchDirectory(f, oldAsm, newAsm, u16OldFull, u16NewFull, u16OldShort, u16NewShort, u8OldFull, u8NewFull);
                }
            } else if (f.isFile()) {
                String name = f.getName();
                if (name.endsWith(".dll")) {
                    replaceInFile(f, oldAsm, newAsm);
                    replaceInFile(f, u16OldFull, u16NewFull);
                    replaceInFile(f, u16OldShort, u16NewShort);
                    replaceInFile(f, u8OldFull, u8NewFull);
                } else if (name.endsWith(".json")) {
                    replaceInFile(f, u8OldFull, u8NewFull);
                }
            }
        }
    }

    private static void patchWebDirectory(File webDir) {
        File[] files = webDir.listFiles();
        if (files == null) return;
        byte[] oldChild = "children:\"12.3\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] newChild = "children:\"12.4\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] oldBuster = "buster:\"12.3\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] newBuster = "buster:\"12.4\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] oldConcat = "concat(\"12.3\")".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] newConcat = "concat(\"12.4\")".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] oldQuote = "\"12.3.0\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] newQuote = "\"12.4.0\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".js")) {
                replaceInFile(f, oldChild, newChild);
                replaceInFile(f, oldBuster, newBuster);
                replaceInFile(f, oldConcat, newConcat);
                replaceInFile(f, oldQuote, newQuote);
            }
        }
    }

    private static void replaceInFile(File file, byte[] target, byte[] replacement) {
        if (target.length != replacement.length || !file.exists() || !file.canRead() || !file.canWrite()) return;
        try {
            byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
            int n = data.length;
            int m = target.length;
            boolean modified = false;
            for (int i = 0; i <= n - m; i++) {
                boolean match = true;
                for (int j = 0; j < m; j++) {
                    if (data[i + j] != target[j]) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    System.arraycopy(replacement, 0, data, i, m);
                    modified = true;
                    i += m - 1;
                }
            }
            if (modified) {
                java.nio.file.Files.write(file.toPath(), data);
            }
        } catch (Throwable ignored) {}
    }
}
