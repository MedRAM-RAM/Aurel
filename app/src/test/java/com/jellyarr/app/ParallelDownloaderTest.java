package com.jellyarr.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** A local server that answers ranges, redirects like GitHub's release downloads, and limits each connection. */
public class ParallelDownloaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ServerSocket server;
    private byte[] data;
    private volatile int bytesPerSecondPerConnection = 0;   // 0 = unlimited
    private final AtomicInteger connections = new AtomicInteger();
    private volatile boolean ranges = true;

    @Before
    public void start() throws Exception {
        data = new byte[20 * 1024 * 1024 + 12345];   // not a multiple of the piece size
        new Random(7).nextBytes(data);
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    final Socket s = server.accept();
                    new Thread(() -> serve(s)).start();
                } catch (Exception e) {
                    return;
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    private void serve(Socket s) {
        try (Socket sock = s) {
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "ISO-8859-1"));
            String request = in.readLine();
            if (request == null) return;
            String range = null;
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("range:")) range = line.substring(6).trim();
            }
            OutputStream o = sock.getOutputStream();
            if (request.contains("/release/app.apk")) {   // like github.com: redirects to the CDN
                o.write(("HTTP/1.1 302 Found\r\nLocation: /cdn/app.apk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes());
                o.flush();
                return;
            }
            connections.incrementAndGet();
            long from = 0;
            long to = data.length - 1;
            boolean partial = false;
            if (ranges && range != null && range.startsWith("bytes=")) {
                String[] p = range.substring(6).split("-");
                from = Long.parseLong(p[0]);
                if (p.length > 1 && !p[1].isEmpty()) to = Math.min(to, Long.parseLong(p[1]));
                partial = true;
            }
            long len = to - from + 1;
            StringBuilder h = new StringBuilder(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            if (partial) h.append("Content-Range: bytes ").append(from).append('-').append(to).append('/').append(data.length).append("\r\n");
            h.append("Content-Length: ").append(len).append("\r\nConnection: close\r\n\r\n");
            o.write(h.toString().getBytes());
            int chunk = 64 * 1024;
            for (long pos = from; pos <= to; pos += chunk) {
                int n = (int) Math.min(chunk, to - pos + 1);
                o.write(data, (int) pos, n);
                if (bytesPerSecondPerConnection > 0) Thread.sleep(1000L * n / bytesPerSecondPerConnection);
            }
            o.flush();
        } catch (Exception ignored) {
            // the client went away (cancel)
        }
    }

    @After
    public void stop() throws Exception {
        server.close();
    }

    private String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/release/app.apk";
    }

    @Test
    public void downloadsTheExactFileFollowingTheRedirect() throws Exception {
        ParallelDownloader.Probe pr = ParallelDownloader.probe(url());
        assertNotNull(pr);
        assertEquals(data.length, pr.total);
        assertTrue("redirect resolved", pr.url.endsWith("/cdn/app.apk"));

        File part = tmp.newFile("update.part");
        AtomicLong last = new AtomicLong();
        ParallelDownloader.download(pr.url, part, pr.total, () -> false, (d, t) -> last.set(d));
        assertEquals(data.length, last.get());
        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertFalse("progress file removed", ParallelDownloader.segFile(part).exists());
    }

    @Test
    public void severalConnectionsBeatOne() throws Exception {
        bytesPerSecondPerConnection = 4 * 1024 * 1024;   // each connection: 4 MB/s (a 20 MB file: ~5 s on one)
        ParallelDownloader.Probe pr = ParallelDownloader.probe(url());
        File one = tmp.newFile("one.part");
        long t0 = System.nanoTime();
        ParallelDownloader.download(pr.url, one, pr.total, () -> false, (d, t) -> { }, 1);
        long oneMs = (System.nanoTime() - t0) / 1_000_000;

        File many = tmp.newFile("many.part");
        t0 = System.nanoTime();
        ParallelDownloader.download(pr.url, many, pr.total, () -> false, (d, t) -> { }, 4);
        long manyMs = (System.nanoTime() - t0) / 1_000_000;

        assertArrayEquals(data, Files.readAllBytes(many.toPath()));
        System.out.println("1 connection: " + oneMs + " ms, 4 connections: " + manyMs + " ms");
        assertTrue("4 connections (" + manyMs + " ms) should be well under 1 (" + oneMs + " ms)", manyMs * 2 < oneMs);
    }

    @Test
    public void cancelKeepsProgressAndResumeFinishesTheFile() throws Exception {
        bytesPerSecondPerConnection = 3 * 1024 * 1024;
        ParallelDownloader.Probe pr = ParallelDownloader.probe(url());
        File part = tmp.newFile("resume.part");
        long[] firstRun = new long[1];
        try {
            ParallelDownloader.download(pr.url, part, pr.total, () -> firstRun[0] > 6 * 1024 * 1024,
                    (d, t) -> firstRun[0] = d, 4);
            fail("should have been cancelled");
        } catch (CancellationException expected) {
            // cancelled half way
        }
        assertTrue("progress saved", ParallelDownloader.segFile(part).exists());
        int before = connections.get();

        bytesPerSecondPerConnection = 0;
        long[] secondStart = new long[]{-1};
        ParallelDownloader.download(pr.url, part, pr.total, () -> false, (d, t) -> {
            if (secondStart[0] < 0) secondStart[0] = d;
        }, 4);
        assertArrayEquals(data, Files.readAllBytes(part.toPath()));
        assertTrue("the second run started where the first stopped, not at 0 (" + secondStart[0] + ")", secondStart[0] > 1024 * 1024);
        assertTrue(connections.get() > before);
    }

    @Test
    public void aServerWithoutRangesIsDetected() throws Exception {
        ranges = false;
        assertNull(ParallelDownloader.probe(url()));
    }

    @Test
    public void smallFilesAreNotSplit() throws Exception {
        assertNull(ParallelDownloader.probe(url(), 100L * 1024 * 1024));
    }
}
