package com.medram.aurelserver.services

import android.system.Os
import android.util.Log
import java.io.File
import java.util.Locale

/** Finds and stops other processes through /proc (the app has no `ps` or `pkill`). */
object ProcessTools {
    private const val TAG = "ProcessTools"

    private fun pids(): List<Int> {
        val me = android.os.Process.myPid()
        return File("/proc").listFiles()
            ?.filter { it.isDirectory && it.name.all(Char::isDigit) }
            ?.mapNotNull { it.name.toIntOrNull() }
            ?.filter { it != me }
            ?: emptyList()
    }

    private fun cmdline(pid: Int): String? {
        val f = File("/proc/$pid/cmdline")
        if (!f.exists() || !f.canRead()) return null
        val buf = ByteArray(2048)
        val read = try { f.inputStream().use { it.read(buf) } } catch (ignored: Throwable) { 0 }
        if (read <= 0) return null
        return String(buf, 0, read, Charsets.UTF_8).replace('\u0000', ' ')
    }

    /** The first process whose command line contains [pattern] (case-insensitive), or 0. */
    @JvmStatic
    fun findPidByPattern(pattern: String?): Long {
        if (pattern.isNullOrEmpty()) return 0
        return try {
            val p = pattern.lowercase(Locale.ROOT)
            pids().firstOrNull { pid -> cmdline(pid)?.lowercase(Locale.ROOT)?.contains(p) == true }?.toLong() ?: 0L
        } catch (ignored: Throwable) { 0L }
    }

    /** Stops every process whose command line contains [pattern]. */
    @JvmStatic
    fun killByPattern(pattern: String?) {
        if (pattern.isNullOrEmpty()) return
        try {
            val p = pattern.lowercase(Locale.ROOT)
            for (pid in pids()) {
                val cmd = cmdline(pid) ?: continue
                if (cmd.lowercase(Locale.ROOT).contains(p)) {
                    Log.i(TAG, "[ProcessTerminator] Terminating matching PID $pid ($pattern): $cmd")
                    kill(pid)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error in killProcessByPattern for $pattern: ${t.message}")
        }
    }

    /** SIGTERM, then every other way to make sure it is gone. */
    @JvmStatic
    fun kill(pid: Int) {
        try { android.os.Process.sendSignal(pid, 15) } catch (ignored: Throwable) {}
        try { android.os.Process.killProcess(pid) } catch (ignored: Throwable) {}
        try { android.os.Process.sendSignal(pid, 9) } catch (ignored: Throwable) {}
        try { Runtime.getRuntime().exec(arrayOf("/system/bin/kill", "-9", pid.toString())) } catch (ignored: Throwable) {}
    }

    /** The process listening on TCP [port] (found through /proc/net/tcp and the socket inodes), or 0. */
    @JvmStatic
    fun findPidListeningOnPort(port: Int): Int {
        val hex = String.format(Locale.ROOT, "%04X", port)
        val inodes = HashSet<String>()
        for (path in arrayOf("/proc/net/tcp", "/proc/net/tcp6")) {
            val f = File(path)
            if (!f.exists() || !f.canRead()) continue
            try {
                f.forEachLine { raw ->
                    val t = raw.trim().split(Regex("\\s+"))
                    if (t.size >= 10 && "0A".equals(t[3], ignoreCase = true) &&
                        t[1].uppercase(Locale.ROOT).endsWith(":$hex") && t[9] != "0") {
                        inodes.add(t[9])
                    }
                }
            } catch (ignored: Throwable) {}
        }
        if (inodes.isEmpty()) return 0

        for (pid in pids()) {
            val fds = File("/proc/$pid/fd").listFiles() ?: continue
            for (fd in fds) {
                try {
                    val target = Os.readlink(fd.absolutePath)
                    if (target != null && inodes.any { target.contains("socket:[$it]") }) return pid
                } catch (ignored: Throwable) {}
            }
        }
        return 0
    }
}
