package com.medram.aurelserver

import com.medram.aurelserver.services.PortReclaimer
import com.medram.aurelserver.services.Ports
import android.content.Context
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * One-time move of the media folder of the old Jellyarr install (`JellyarrMedia`) to `AurelServerMedia`.
 *
 * The folder is renamed (instant, same storage), then every saved path is rewritten: this app's preferences, the
 * Radarr / Sonarr / Prowlarr / Jellyfin / download-client settings and databases, and the torrents' saved folders.
 * It runs at process start, before any service starts, and waits for a later start when a service still answers.
 * A marker file records the stage, so an interrupted run only repeats the (idempotent) rewrite.
 */
object MediaRootMigration {

    private const val TAG = "MediaRootMigration"
    private const val OLD = "JellyarrMedia"
    private const val NEW = "AurelServerMedia"
    private val STORAGE_ROOTS = arrayOf("/storage/emulated/0", "/sdcard", "/storage/self/primary")
    private val SKIP_DIRS = setOf("metadata", "cache", "log", "logs", "transcodes", "transcoding-temp", "tmp")
    private const val MAX_BENCODE_BYTES = 8L * 1024 * 1024

    @JvmStatic
    fun runIfNeeded(ctx: Context) {
        try {
            run(ctx)
        } catch (t: Throwable) {
            Log.w(TAG, "media folder migration failed: ${t.message}", t)
        }
    }

    private fun run(ctx: Context) {
        val marker = File(ctx.filesDir, "media_root_migration")
        val stage = if (marker.exists()) marker.readText().trim() else ""
        if (stage.isNotEmpty() && stage != "renamed") return

        val old = File("/storage/emulated/0/$OLD")
        val new = File("/storage/emulated/0/$NEW")
        val prefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")

        if (stage.isEmpty()) {
            if (!old.isDirectory || !prefsMention(prefsDir)) return
            if (anyServiceAnswers()) return
            if (new.exists()) {
                if (!onlyEmptyFolders(new)) {
                    Log.w(TAG, "both $OLD and $NEW hold files; nothing moved")
                    marker.writeText("skipped")
                    return
                }
                new.deleteRecursively()
            }
            if (!old.renameTo(new)) {
                Log.w(TAG, "could not rename $OLD to $NEW; keeping $OLD")
                return
            }
            marker.writeText("renamed")
        } else if (anyServiceAnswers()) {
            return
        }

        val home = TermuxConstants.TERMUX_HOME_DIR
        val targets = listOf(
            prefsDir,
            File(home, ".config"),
            File(home, ".local/share/jellyfin/root"),
            File(home, ".local/share/jellyfin/data"),
            File(home, ".local/share/qBittorrent"),
        )
        var changed = 0
        for (dir in targets) changed += rewriteTree(dir, pairs())
        Log.i(TAG, "$OLD moved to $NEW; $changed file(s) updated")
        marker.writeText("done")
    }

    private fun pairs(): List<Pair<String, String>> = STORAGE_ROOTS.map { "$it/$OLD" to "$it/$NEW" }

    private fun prefsMention(dir: File): Boolean {
        val needle = "/$OLD"
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") && f.length() < 2_000_000 }
            ?.any { runCatching { it.readText().contains(needle) }.getOrDefault(false) } == true
    }

    private fun anyServiceAnswers(): Boolean = Ports.stack().any { (port, id) ->
        try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250); PortReclaimer.ownRuns(id) }
        } catch (_: Throwable) {
            false
        }
    }

    private fun onlyEmptyFolders(dir: File): Boolean =
        dir.listFiles().orEmpty().all { it.isDirectory && onlyEmptyFolders(it) }

    /** Rewrites every file under [dir] for every (from, to) pair. Returns how many files changed. */
    @JvmStatic
    internal fun rewriteTree(dir: File, pairs: List<Pair<String, String>>, depth: Int = 0): Int {
        if (!dir.exists() || depth > 24) return 0
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26 && java.nio.file.Files.isSymbolicLink(dir.toPath())) return 0
        } catch (_: Throwable) {}
        if (dir.isDirectory) {
            if (depth > 0 && dir.name.lowercase() in SKIP_DIRS) return 0
            return dir.listFiles().orEmpty().sumOf { rewriteTree(it, pairs, depth + 1) }
        }
        var changed = false
        for ((from, to) in pairs) {
            val done = try {
                if (dir.name.endsWith(".resume") || dir.name.endsWith(".fastresume")) rewriteBencodeFile(dir, from, to)
                else BackupRestoreManager.rewriteResized(dir, from, to)
            } catch (t: Throwable) {
                Log.w(TAG, "skipped ${dir.name}: ${t.message}")
                false
            }
            if (done) changed = true
        }
        return if (changed) 1 else 0
    }

    private fun rewriteBencodeFile(f: File, from: String, to: String): Boolean {
        if (f.length() !in 1..MAX_BENCODE_BYTES) return false
        val out = rewriteBencode(f.readBytes(), from, to) ?: return false
        val tmp = File(f.parentFile, f.name + ".rewrite.tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(f)) {
            f.writeBytes(out)
            tmp.delete()
        }
        return true
    }

    /**
     * A bencoded file (qBittorrent .fastresume, Transmission .resume) with [from] replaced by [to] inside its text
     * values, lengths recomputed. Null when the file does not contain [from] or is not valid bencode.
     */
    @JvmStatic
    internal fun rewriteBencode(data: ByteArray, from: String, to: String): ByteArray? {
        val needle = from.toByteArray(StandardCharsets.UTF_8)
        if (indexOf(data, needle, 0) < 0) return null
        return try {
            val parser = Bencode(data)
            val root = parser.value()
            if (parser.pos != data.size) return null
            val hit = booleanArrayOf(false)
            val replaced = replace(root, needle, to.toByteArray(StandardCharsets.UTF_8), hit)
            if (!hit[0]) return null
            val out = ByteArrayOutputStream()
            encode(replaced, out)
            out.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    private fun indexOf(data: ByteArray, needle: ByteArray, start: Int): Int {
        var i = start
        while (i + needle.size <= data.size) {
            var j = 0
            while (j < needle.size && data[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    private fun replace(v: Any, needle: ByteArray, to: ByteArray, hit: BooleanArray): Any = when (v) {
        is ByteArray -> {
            var at = indexOf(v, needle, 0)
            if (at < 0) v else {
                hit[0] = true
                val out = ByteArrayOutputStream()
                var last = 0
                while (at >= 0) {
                    out.write(v, last, at - last)
                    out.write(to)
                    last = at + needle.size
                    at = indexOf(v, needle, last)
                }
                out.write(v, last, v.size - last)
                out.toByteArray()
            }
        }
        is List<*> -> v.map { replace(it!!, needle, to, hit) }
        is Map<*, *> -> LinkedHashMap<String, Any>().also { m -> v.forEach { (k, x) -> m[k as String] = replace(x!!, needle, to, hit) } }
        else -> v
    }

    private fun encode(v: Any, out: ByteArrayOutputStream) {
        when (v) {
            is Long -> out.write("i${v}e".toByteArray(StandardCharsets.US_ASCII))
            is ByteArray -> { out.write("${v.size}:".toByteArray(StandardCharsets.US_ASCII)); out.write(v) }
            is List<*> -> { out.write('l'.code); v.forEach { encode(it!!, out) }; out.write('e'.code) }
            is Map<*, *> -> {
                out.write('d'.code)
                v.forEach { (k, x) -> encode((k as String).toByteArray(StandardCharsets.ISO_8859_1), out); encode(x!!, out) }
                out.write('e'.code)
            }
            else -> error("bencode type")
        }
    }

    /** Minimal bencode reader: integers, byte strings, lists, dictionaries (keys kept in file order). */
    internal class Bencode(private val d: ByteArray) {
        var pos = 0

        fun value(): Any {
            val c = d[pos].toInt().toChar()
            return when {
                c == 'i' -> { pos++; val e = find('e'.code.toByte()); val n = String(d, pos, e - pos, StandardCharsets.US_ASCII).toLong(); pos = e + 1; n }
                c == 'l' -> { pos++; val l = ArrayList<Any>(); while (d[pos].toInt().toChar() != 'e') l.add(value()); pos++; l }
                c == 'd' -> {
                    pos++
                    val m = LinkedHashMap<String, Any>()
                    while (d[pos].toInt().toChar() != 'e') { val k = String(bytes(), StandardCharsets.ISO_8859_1); m[k] = value() }
                    pos++
                    m
                }
                c.isDigit() -> bytes()
                else -> error("bad bencode")
            }
        }

        private fun find(b: Byte): Int {
            var i = pos
            while (d[i] != b) i++
            return i
        }

        private fun bytes(): ByteArray {
            val colon = find(':'.code.toByte())
            val len = String(d, pos, colon - pos, StandardCharsets.US_ASCII).toInt()
            val out = d.copyOfRange(colon + 1, colon + 1 + len)
            pos = colon + 1 + len
            return out
        }
    }
}
