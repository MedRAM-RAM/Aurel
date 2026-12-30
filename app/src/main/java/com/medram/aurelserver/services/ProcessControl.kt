package com.medram.aurelserver.services

import android.content.Context
import android.util.Log
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.UnifiedAccount
import com.medram.aurelserver.model.ManagedService
import java.net.HttpURLConnection
import java.net.URL

/** Stopping processes and freeing ports for the companion services. */
internal object ProcessControl {
    private const val TAG = "ProcessControl"

    /** The pid of a Java [Process] (field "pid", else the "pid=N" in its text), or 0 when unknown. */
    fun pidOf(p: Process?): Long {
        if (p == null) return 0
        try {
            val f = p.javaClass.getDeclaredField("pid")
            f.isAccessible = true
            return f.getLong(p)
        } catch (ignored: Throwable) {}
        try {
            val m = Regex("pid=(\\d+)").find(p.toString())
            if (m != null) return m.groupValues[1].toLong()
        } catch (ignored: Throwable) {}
        return 0
    }

    private fun postSessionClose(ctx: Context, rpcUrl: String, sessionId: String?): HttpURLConnection {
        val conn = URL(rpcUrl).openConnection() as HttpURLConnection
        UnifiedAccount.authorize(conn, ctx)
        conn.requestMethod = "POST"
        if (sessionId != null) conn.setRequestProperty("X-Transmission-Session-Id", sessionId)
        conn.connectTimeout = 1500
        conn.readTimeout = 1500
        conn.doOutput = true
        conn.outputStream.use { it.write("{\"method\":\"session-close\"}".toByteArray(Charsets.UTF_8)) }
        return conn
    }

    /** Waits up to [steps] x 100 ms for [p] to end; true when it did. */
    private fun waitExit(p: Process, steps: Int): Boolean {
        for (i in 0 until steps) {
            if (!p.isAlive) return true
            Thread.sleep(100)
        }
        return false
    }

    /** An old qBittorrent that is still ending has closed its port but keeps its lock: a new one would see it and leave. */
    fun awaitOldQbit() {
        val name = "bin/qbittorrent-nox"
        fun gone(steps: Int): Boolean {
            repeat(steps) {
                if (ProcessTools.findPidByPattern(name) == 0L) return true
                Thread.sleep(100)
            }
            return false
        }
        if (gone(150)) return
        ProcessTools.killByPattern(name)
        gone(50)
    }

    fun stopTransmissionGracefully(ctx: Context, p: Process?, ms: ManagedService?) {
        ms?.appendLog(if (QBit.enabled(ctx)) "Asking qBittorrent to save its torrents and exit..." else "Sending Transmission session-close RPC to flush resume data...")
        try {
            if (QBit.enabled(ctx)) QBit(ctx).post("app/shutdown")
            else {
            val rpcUrl = "http://127.0.0.1:${Ports.transmission}/transmission/rpc"
            var conn = postSessionClose(ctx, rpcUrl, null)
            if (conn.responseCode == 409) {
                val sid = conn.getHeaderField("X-Transmission-Session-Id")
                conn.disconnect()
                if (sid != null) {
                    conn = postSessionClose(ctx, rpcUrl, sid)
                    conn.responseCode
                    conn.disconnect()
                }
            } else {
                conn.disconnect()
            }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Request to end the download client failed: " + t.message)
            // Its password was changed by hand, or it is too busy to answer: the signal asks for the same clean end.
            try { p?.destroy() } catch (ignored: Throwable) {}
        }

        // It writes the state of every torrent before it ends: seconds on a slow phone or with many torrents, and what
        // is not written is downloaded again.
        if (p != null) {
            try {
                if (!waitExit(p, 150)) {
                    p.destroy()
                    if (!waitExit(p, 15)) {
                        // On Android destroyForcibly() only asks once more (SIGTERM).
                        pidOf(p).toInt().let { if (it > 0) ProcessTools.kill(it) }
                        // Even then it ends only when the storage has taken what it was writing, and a new one started
                        // before that gives up because the old one is still there.
                        waitExit(p, 100)
                    }
                }
            } catch (ignored: Throwable) {}
        }
    }
}

/** Frees the fixed ports of the companion services when something else (an old process) still holds them. */
internal class PortReclaimer(private val mgr: MediaServiceManager) {

    fun reclaim(port: Int, serviceId: String?): Boolean {
        if (!mgr.isPortOccupied(port)) return true
        val own = serviceId == null || ownRuns(serviceId)

        Log.w(TAG, "[PortReclaimer] Port $port is occupied. Reclaiming for $serviceId...")

        // 1. Target by known process name / patterns
        if (serviceId != null) {
            mgr.killProcessByPattern(serviceId)
            patterns[serviceId.lowercase()]?.forEach { mgr.killProcessByPattern(it) }
        }

        // 2. Target specific listening PID
        val listeningPid = ProcessTools.findPidListeningOnPort(port)
        if (listeningPid > 0 && listeningPid != android.os.Process.myPid()) {
            Log.i(TAG, "[PortReclaimer] Identified PID $listeningPid on port $port. Terminating...")
            ProcessTools.kill(listeningPid)
        }

        if (!own && listeningPid <= 0) return false // another app holds it: waiting does not help

        // 3. Poll for port release up to 2500ms
        for (i in 0 until 10) {
            try {
                Thread.sleep(250)
            } catch (ignored: InterruptedException) {}
            if (!mgr.isPortOccupied(port)) {
                Log.i(TAG, "[PortReclaimer] Port $port released successfully after ${(i + 1) * 250}ms.")
                return true
            }
        }
        return !mgr.isPortOccupied(port)
    }

    /** Reclaims every stack port whose service is not running under the manager. Returns how many were freed. */
    fun reclaimAllZombies(): Int {
        var reclaimed = 0
        for ((port, id) in Ports.stack()) {
            val managedRunning = if (id == "jellyfin") {
                when (JellyfinController.getInstance().state) {
                    JellyfinController.State.INITIALIZING, JellyfinController.State.STARTING,
                    JellyfinController.State.RUNNING, JellyfinController.State.STOPPING -> true
                    else -> false
                }
            } else {
                mgr.getService(id)?.state?.let { it.isRunning || it.isTransitioning } == true
            }
            if (!managedRunning && mgr.isPortOccupied(port) && reclaim(port, id)) reclaimed++
        }
        return reclaimed
    }

    /**
     * Before a start: true when the service's port is free, or was held by a process of ours that has ended now. One that
     * still writes its last data gets a while. False means another app holds the port, and that one cannot be stopped.
     */
    fun freeForStart(port: Int, serviceId: String): Boolean {
        if (Ports.isFree(port)) return true
        reclaim(port, serviceId)
        val end = android.os.SystemClock.elapsedRealtime() + 20_000L
        while (!Ports.isFree(port)) {
            if (!ownRuns(serviceId) || android.os.SystemClock.elapsedRealtime() > end) return Ports.isFree(port)
            try { Thread.sleep(300) } catch (_: InterruptedException) { return false }
        }
        return true
    }

    companion object {
        private const val TAG = "PortReclaimer"

        private val patterns = mapOf(
            "jellyfin" to listOf("jellyfin.dll", "jellyfin"),
            "radarr" to listOf("Radarr.dll", "radarr"),
            "sonarr" to listOf("Sonarr.dll", "sonarr"),
            "prowlarr" to listOf("Prowlarr.dll", "prowlarr"),
            "transmission" to listOf("transmission-daemon", "qbittorrent-nox")
        )

        /** A process of this app runs the service. Android shows an app its own processes only, never those of another app. */
        fun ownRuns(serviceId: String): Boolean = when (serviceId) {
            "transmission" -> patterns.getValue(serviceId)
            else -> listOf("$serviceId.dll")
        }.any { ProcessTools.findPidByPattern(it) > 0 }
    }
}
