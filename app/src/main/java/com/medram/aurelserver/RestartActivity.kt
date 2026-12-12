package com.medram.aurelserver

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Process

/**
 * Restarts the app process (used after a restore, so restored preferences are read from disk instead of being
 * overwritten by the copies still held in memory). Runs in its own ":restart" process: it ends the main process,
 * launches the app again and then ends itself.
 */
class RestartActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent?.getIntExtra(EXTRA_PID, 0) ?: 0
        if (pid > 0 && pid != Process.myPid()) {
            try { Process.killProcess(pid) } catch (ignored: Throwable) {}
        }
        val c = applicationContext
        val launch = c.packageManager.getLaunchIntentForPackage(c.packageName)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            startActivity(launch)
        }
        finish()
        Process.killProcess(Process.myPid())
    }

    companion object {
        private const val EXTRA_PID = "main_pid"

        @JvmStatic
        fun restart(from: Activity) {
            val i = Intent(from, RestartActivity::class.java)
            i.putExtra(EXTRA_PID, Process.myPid())
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            from.startActivity(i)
            from.finishAffinity()
            Process.killProcess(Process.myPid())
        }
    }
}
