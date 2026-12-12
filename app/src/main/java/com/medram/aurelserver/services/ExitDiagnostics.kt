package com.medram.aurelserver.services

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records why the previous app process ended (Java crash, system kill, low memory...) and prints
 * it in the Jellyfin console log on the next launch.
 */
object ExitDiagnostics {

    private const val TAG = "ExitDiagnostics"
    private const val CRASH_FILE = "last_java_crash.txt"

    @JvmStatic
    fun install(ctx: Context, mgr: MediaServiceManager) {
        val app = ctx.applicationContext
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val sw = StringWriter()
                    throwable.printStackTrace(PrintWriter(sw))
                    val text = "Thread: ${thread.name}\n$sw"
                    File(app.filesDir, CRASH_FILE).writeText(text, Charsets.UTF_8)
                } catch (ignored: Throwable) {}
                previous?.uncaughtException(thread, throwable)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not install crash handler: " + t.message)
        }

        Thread({ report(app, mgr) }, "Aurel Server-ExitDiagnostics").start()
    }

    private fun report(app: Context, mgr: MediaServiceManager) {
        try {
            Thread.sleep(3000L)
            val sink = mgr.getService("jellyfin") ?: return

            val crash = File(app.filesDir, CRASH_FILE)
            if (crash.exists()) {
                val text = crash.readText(Charsets.UTF_8)
                sink.appendLog("[ExitDiagnostics] Previous run ended with a JAVA CRASH:")
                for (line in text.split("\n")) sink.appendLog("[ExitDiagnostics]   $line")
                crash.renameTo(File(app.filesDir, "last_java_crash_prev.txt"))
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val list = am.getHistoricalProcessExitReasons(app.packageName, 0, 4)
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                for (i in list) {
                    sink.appendLog(
                        "[ExitDiagnostics] Process exit @ " + fmt.format(Date(i.timestamp)) +
                            " | reason=" + reasonName(i.reason) +
                            " | status=" + i.status +
                            " | importance=" + i.importance +
                            " | pss=" + (i.pss / 1024) + "MB rss=" + (i.rss / 1024) + "MB" +
                            " | process=" + i.processName +
                            " | desc=" + i.description
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "report failed: " + t.message)
        }
    }

    private fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "JAVA_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY(lmkd)"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "CODE_$r"
    }
}
