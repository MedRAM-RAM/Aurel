package com.medram.aurelserver

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A local server that answers ranges, redirects like GitHub's release downloads, and limits each connection. */
class ParallelDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: ServerSocket
    private lateinit var data: ByteArray
    @Volatile private var bytesPerSecondPerConnection = 0   // 0 = unlimited
    private val connections = AtomicInteger()
    @Volatile private var ranges = true

    @Before
    fun start() {
        data = ByteArray(20 * 1024 * 1024 + 12345)   // not a multiple of the piece size
        Random(7).nextBytes(data)
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                try {
                    val s = server.accept()
                    Thread { serve(s) }.start()
                } catch (e: Exception) {
                    return@Thread
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun serve(s: Socket) {
        try {
            s.use { sock ->
                val input = BufferedReader(InputStreamReader(sock.getInputStream(), "ISO-8859-1"))
                val request = input.readLine() ?: return
                var range: String? = null
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("range:")) range = line.substring(6).trim()
                }
                val o = sock.getOutputStream()
                if (request.contains("/release/app.apk")) {   // like github.com: redirects to the CDN
                    o.write("HTTP/1.1 302 Found\r\nLocation: /cdn/app.apk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    o.flush()
                    return
                }
                connections.incrementAndGet()
                var from = 0L
                var to = data.size - 1L
                var partial = false
                if (ranges && range != null && range.startsWith("bytes=")) {
                    val p = range.substring(6).split("-")
                    from = p[0].toLong()
                    if (p.size > 1 && p[1].isNotEmpty()) to = minOf(to, p[1].toLong())
                    partial = true
                }
                val len = to - from + 1
                val h = StringBuilder(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                if (partial) h.append("Content-Range: bytes ").append(from).append('-').append(to).append('/').append(data.size).append("\r\n")
                h.append("Content-Length: ").append(len).append("\r\nConnection: close\r\n\r\n")
                o.write(h.toString().toByteArray())
                val chunk = 64 * 1024
                var pos = from
                while (pos <= to) {
                    val n = minOf(chunk.toLong(), to - pos + 1).toInt()
                    o.write(data, pos.toInt(), n)
                    if (bytesPerSecondPerConnection > 0) Thread.sleep(1000L * n / bytesPerSecondPerConnection)
                    pos += chunk
                }
                o.flush()
            }
        } catch (_: Exception) {
            // the client went away (cancel)
        }
    }

    @After
    fun stop() {
        server.close()
    }

    private fun url() = "http://127.0.0.1:${server.localPort}/release/app.apk"

    @Test
    fun downloadsTheExactFileFollowingTheRedirect() {
        val pr = ParallelDownloader.probe(url())
        assertNotNull(pr)
        assertEquals(data.size.toLong(), pr!!.total)
        assertTrue("redirect resolved", pr.url.endsWith("/cdn/app.apk"))

        val part = tmp.newFile("update.part")
        val last = AtomicLong()
        ParallelDownloader.download(pr.url, part, pr.total, { false }, { d, _ -> last.set(d) })
        assertEquals(data.size.toLong(), last.get())
        assertArrayEquals(data, Files.readAllBytes(part.toPath()))
        assertFalse("progress file removed", ParallelDownloader.segFile(part).exists())
    }

    @Test
    fun severalConnectionsBeatOne() {
        bytesPerSecondPerConnection = 4 * 1024 * 1024   // each connection: 4 MB/s (a 20 MB file: ~5 s on one)
        val pr = ParallelDownloader.probe(url())!!
        val one = tmp.newFile("one.part")
        var t0 = System.nanoTime()
        ParallelDownloader.download(pr.url, one, pr.total, { false }, { _, _ -> }, 1)
        val oneMs = (System.nanoTime() - t0) / 1_000_000

        val many = tmp.newFile("many.part")
        t0 = System.nanoTime()
        ParallelDownloader.download(pr.url, many, pr.total, { false }, { _, _ -> }, 4)
        val manyMs = (System.nanoTime() - t0) / 1_000_000

        assertArrayEquals(data, Files.readAllBytes(many.toPath()))
        println("1 connection: $oneMs ms, 4 connections: $manyMs ms")
        assertTrue("4 connections ($manyMs ms) should be well under 1 ($oneMs ms)", manyMs * 2 < oneMs)
    }

    @Test
    fun cancelKeepsProgressAndResumeFinishesTheFile() {
        bytesPerSecondPerConnection = 3 * 1024 * 1024
        val pr = ParallelDownloader.probe(url())!!
        val part = tmp.newFile("resume.part")
        var firstRun = 0L
        try {
            ParallelDownloader.download(pr.url, part, pr.total, { firstRun > 6 * 1024 * 1024 }, { d, _ -> firstRun = d }, 4)
            fail("should have been cancelled")
        } catch (expected: CancellationException) {
            // cancelled half way
        }
        assertTrue("progress saved", ParallelDownloader.segFile(part).exists())
        val before = connections.get()

        bytesPerSecondPerConnection = 0
        var secondStart = -1L
        ParallelDownloader.download(pr.url, part, pr.total, { false }, { d, _ -> if (secondStart < 0) secondStart = d }, 4)
        assertArrayEquals(data, Files.readAllBytes(part.toPath()))
        assertTrue("the second run started where the first stopped, not at 0 ($secondStart)", secondStart > 1024 * 1024)
        assertTrue(connections.get() > before)
    }

    @Test
    fun aServerWithoutRangesIsDetected() {
        ranges = false
        assertNull(ParallelDownloader.probe(url()))
    }

    @Test
    fun smallFilesAreNotSplit() {
        assertNull(ParallelDownloader.probe(url(), 100L * 1024 * 1024))
    }
}
