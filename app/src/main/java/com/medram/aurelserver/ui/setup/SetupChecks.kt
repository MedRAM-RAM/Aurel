package com.medram.aurelserver.ui.setup

import android.content.Context
import android.os.Build
import android.os.StatFs
import java.util.Locale

/** What the phone must have before the setup can work, and what a failure of the setup means in plain words. */
object SetupChecks {
    /** Below this the runtime cannot even be unpacked. */
    const val MIN_FREE_BYTES = com.medram.aurelserver.JellyfinBootstrapper.MIN_REQUIRED_BYTES
    /** Jellyfin, the four services and their databases, with a little left to download with. */
    const val GOOD_FREE_BYTES = 2L * 1024 * 1024 * 1024

    /** The runtime and the services are ARM64 builds (same rule as MediaServiceManager.blockOnUnsupportedCpu). */
    fun cpuSupported(): Boolean = Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) }

    /** Free space where the services are installed, or -1 when it cannot be read. */
    fun freeBytes(c: Context): Long = try {
        StatFs(c.applicationContext.filesDir.absolutePath).availableBytes
    } catch (_: Throwable) {
        -1L
    }

    const val CPU_ERROR = "This processor is not supported: the media services are ARM64 builds."

    enum class Problem { INTERNET, STORAGE, SERVER, DAMAGED, PORT, CPU, OTHER }

    private val INTERNET = listOf("unable to resolve host", "unknownhost", "failed to connect", "connectexception", "timeout",
        "timed out", "socketexception", "connection reset", "connection abort", "connection closed", "unexpected end of stream",
        "network is unreachable", "no route to host", "sslexception", "ssl handshake", "could not be downloaded", "check the internet",
        "broken pipe", "eofexception")
    private val STORAGE = listOf("insufficient internal storage", "no space left", "enospc", "storage_is_full", "storage is full")
    private val SERVER = Regex("http (error )?(403|408|429|5\\d\\d)")
    private val DAMAGED = listOf("checksum", "corrupt", "sha-256")
    private val PORT = listOf("port 8096", "port_conflict", "address already in use")

    fun classify(error: String?): Problem {
        val e = error.orEmpty().lowercase(Locale.ROOT)
        return when {
            STORAGE.any { it in e } -> Problem.STORAGE
            "startup timeout" in e -> Problem.OTHER // the server was slow to start: nothing to do with the internet
            "is not supported: the media services" in e -> Problem.CPU
            PORT.any { it in e } -> Problem.PORT
            DAMAGED.any { it in e } -> Problem.DAMAGED
            SERVER.containsMatchIn(e) -> Problem.SERVER
            INTERNET.any { it in e } -> Problem.INTERNET
            else -> Problem.OTHER
        }
    }

    /** What the user can do about an [error] of an installer. The error itself stays in the log. */
    fun explain(error: String): String = when (classify(error)) {
        Problem.INTERNET -> "The internet connection dropped or is too slow. Check the Wi-Fi, then try again."
        Problem.STORAGE -> "There is not enough free space on the phone. Free up about 2 GB, then try again."
        Problem.SERVER -> "The download server is busy or refused the connection. Try again in a few minutes."
        Problem.DAMAGED -> "The downloaded file was damaged. Try again."
        Problem.PORT -> "Another app on this phone uses the same port (for example Termux or the old Jellyarr app). Close it, then try again."
        Problem.CPU -> "The server needs a 64-bit ARM processor (arm64-v8a), and this device has another kind."
        Problem.OTHER -> "It did not finish. Try again. If it happens again, tell us in Settings > Check & help."
    }

    /** Why a service is not running, from the code the service manager keeps as its last error. */
    fun explainService(error: String): String = when {
        "MISSING_LIBRARY" in error -> "Some of its files could not be downloaded. Check the internet, then start it again."
        "NOT_INSTALLED" in error -> "Some of its files are missing. Install it again."
        "Wi-Fi only" in error -> "It is set to run only on Wi-Fi, and the phone is not on Wi-Fi now. You can change that in Settings > Startup & permissions."
        "CRASH_LOOP" in error -> "It stopped several times in a row, so it stays off. Start it again. If that does not help, install it again: its settings can stay."
        "RECOVERING" in error -> "It stopped and is starting again by itself."
        "TIMEOUT" in error -> "It took too long to start. Start it again."
        "RESOURCE_EXHAUSTED" in error || "STREAM_REGISTRATION" in error -> "The phone is busy. Try again in a moment."
        classify(error) in setOf(Problem.STORAGE, Problem.PORT, Problem.CPU) -> explain(error)
        else -> "It stopped unexpectedly. Start it again."
    }

    /** Trying again by itself can only help with these. */
    fun worthRetrying(error: String): Boolean = classify(error) !in setOf(Problem.STORAGE, Problem.CPU, Problem.PORT)

    /**
     * Runs [attempt] (null = it worked, else the error) up to [tries] times. A connection error while the phone is
     * offline does not count as a try: [waitOnline] holds until the internet is back (or a while has passed), up to
     * [offlineTries] times.
     */
    fun retry(tries: Int, offlineTries: Int, online: () -> Boolean, waitOnline: () -> Unit, pause: (Long) -> Unit,
              attempt: () -> String?): String? {
        var failed = 0
        var offline = 0
        while (true) {
            val error = attempt() ?: return null
            if (!worthRetrying(error)) return error
            if (classify(error) == Problem.INTERNET && !online()) {
                if (++offline > offlineTries) return error
                waitOnline()
                continue
            }
            if (++failed >= tries) return error
            pause(3000L * failed)
        }
    }

    /** What to run again after [failed]: every failed stage and the ones that build on its result. */
    fun stagesToRepeat(failed: Set<SetupTasks.Stage>): Set<SetupTasks.Stage> {
        val out = failed.toMutableSet()
        if (SetupTasks.Stage.JELLYFIN in failed) out.addAll(SetupTasks.Stage.values())
        if (SetupTasks.Stage.SERVICES in failed) out.addAll(SetupTasks.Stage.values().filter { it != SetupTasks.Stage.JELLYFIN })
        if (SetupTasks.Stage.ACCOUNT in failed) out.add(SetupTasks.Stage.LINK)
        return out
    }
}
