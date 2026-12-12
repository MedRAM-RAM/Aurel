package com.medram.aurelserver

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier

/**
 * Downloads one file with several connections at the same time (HTTP Range), each into its own place in the file.
 * A single connection to a release server is usually much slower than the line; several together use it.
 * Progress of each piece is saved in a small ".seg" file next to the target, so an interrupted download resumes.
 * Plain JVM code (no Android), so it can be tested against a local server.
 */
object ParallelDownloader {

    /** Files smaller than this are not worth splitting. */
    const val MIN_BYTES: Long = 4L * 1024 * 1024

    fun interface Progress {
        fun onProgress(done: Long, total: Long)
    }

    /** What [probe] learned: the size and the address the redirects end at. */
    class Probe(@JvmField val total: Long, @JvmField val url: String)

    @JvmStatic
    fun segFile(part: File): File = File(part.path + ".seg")

    /**
     * Asks for the first byte only: tells whether the server answers ranges (206), the size of the file and where the
     * redirects end (so the pieces do not each follow them). Null when the file is small or ranges are not supported.
     */
    @JvmStatic
    fun probe(url: String): Probe? = probe(url, MIN_BYTES)

    @JvmStatic
    fun probe(url: String, minBytes: Long): Probe? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "AurelServer-Updater")
            c.setRequestProperty("Range", "bytes=0-0")
            if (c.responseCode != 206) return null
            val cr = c.getHeaderField("Content-Range")
            if (cr == null || !cr.contains("/")) return null
            val total = cr.substring(cr.indexOf('/') + 1).trim().toLong()
            if (total < minBytes) null else Probe(total, c.url.toString())
        } catch (_: Throwable) {
            null
        } finally {
            c?.disconnect()
        }
    }

    /**
     * Fills [part] (size [total]). Returns normally when the whole file is there; throws IOException
     * (progress kept for the next call) or CancellationException.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun download(url: String, part: File, total: Long, cancelled: BooleanSupplier, progress: Progress) =
        download(url, part, total, cancelled, progress, if (total >= 64L * 1024 * 1024) 12 else if (total >= 16L * 1024 * 1024) 8 else 6)

    @JvmStatic
    @Throws(Exception::class)
    fun download(url: String, part: File, total: Long, cancelled: BooleanSupplier, progress: Progress, n: Int) {
        val size = (total + n - 1) / n
        val start = LongArray(n) { it * size }
        val end = LongArray(n) { minOf(total, start[it] + size) - 1 }
        val done = AtomicLongArray(n)
        val seg = segFile(part)
        if (!loadSegments(seg, total, n, done) || !part.exists() || part.length() != total) {
            for (i in 0 until n) done.set(i, 0)
            RandomAccessFile(part, "rw").use { it.setLength(total) }
        }
        val failure = AtomicReference<Throwable?>()
        val threads = Array(n) { idx ->
            Thread({
                var tries = 0
                while (tries < 4 && failure.get() == null) {
                    try {
                        fetchSegment(url, part, start[idx], end[idx], done, idx, failure, cancelled)
                        return@Thread
                    } catch (ce: CancellationException) {
                        failure.compareAndSet(null, ce)
                        return@Thread
                    } catch (t: Throwable) {
                        if (tries == 3) {
                            failure.compareAndSet(null, t)
                            return@Thread
                        }
                        try {
                            Thread.sleep(1500L * (tries + 1))
                        } catch (_: InterruptedException) {
                            return@Thread
                        }
                    }
                    tries++
                }
            }, "Aurel Server-UpdateSeg-$idx").also { it.start() }
        }
        var lastSave = 0L
        var alive = true
        while (alive) {
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                failure.compareAndSet(null, CancellationException())
            }
            if (cancelled.asBoolean) failure.compareAndSet(null, CancellationException())
            var sum = 0L
            for (i in 0 until n) sum += done.get(i)
            progress.onProgress(sum, total)
            val now = System.nanoTime() / 1_000_000L
            if (now - lastSave > 1000) {
                saveSegments(seg, total, n, done)
                lastSave = now
            }
            alive = threads.any { it.isAlive }
        }
        saveSegments(seg, total, n, done)
        val f = failure.get()
        if (f is CancellationException) throw f
        if (f != null) throw IOException("Download piece failed: ${f.message}")
        for (i in 0 until n) {
            if (done.get(i) != end[i] - start[i] + 1) throw IOException("Incomplete piece $i")
        }
        seg.delete()
        progress.onProgress(total, total)
    }

    @Throws(Exception::class)
    private fun fetchSegment(
        url: String, part: File, start: Long, end: Long, done: AtomicLongArray, idx: Int,
        failure: AtomicReference<Throwable?>, cancelled: BooleanSupplier,
    ) {
        var from = start + done.get(idx)
        if (from > end) return
        var conn: HttpURLConnection? = null
        var raf: RandomAccessFile? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "AurelServer-Updater")
            conn.setRequestProperty("Range", "bytes=$from-$end")
            val rc = conn.responseCode
            if (rc != 206) throw IOException("HTTP $rc")
            raf = RandomAccessFile(part, "rw")
            raf.seek(from)
            val input = conn.inputStream
            val buf = ByteArray(262144)
            while (from <= end) {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), end - from + 1).toInt())
                if (r == -1) break
                if (cancelled.asBoolean) throw CancellationException()
                if (failure.get() != null) return
                raf.write(buf, 0, r)
                from += r
                done.addAndGet(idx, r.toLong())
            }
            if (from <= end) throw IOException("Piece ended early")
        } finally {
            try {
                raf?.close()
            } catch (_: Exception) {
            }
            conn?.disconnect()
        }
    }

    private fun saveSegments(seg: File, total: Long, n: Int, done: AtomicLongArray) {
        try {
            val sb = StringBuilder().append(total).append(' ').append(n).append('\n')
            for (i in 0 until n) sb.append(done.get(i)).append(' ')
            val tmp = File(seg.path + ".tmp")
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(seg)) {
                seg.delete()
                tmp.renameTo(seg)
            }
        } catch (_: Throwable) {
            // progress is only an optimization for resuming
        }
    }

    /** Reads the saved progress; false when there is none or it belongs to a different file size. */
    private fun loadSegments(seg: File, total: Long, n: Int, done: AtomicLongArray): Boolean = try {
        if (!seg.exists()) false
        else {
            val lines = seg.readText(Charsets.UTF_8).split("\n")
            val head = lines[0].trim().split(" ")
            if (head.size != 2 || head[0].toLong() != total || head[1].toInt() != n) false
            else {
                val v = lines[1].trim().split(" ")
                if (v.size != n) false
                else {
                    for (i in 0 until n) done.set(i, maxOf(0L, v[i].toLong()))
                    true
                }
            }
        }
    } catch (_: Throwable) {
        false
    }
}
