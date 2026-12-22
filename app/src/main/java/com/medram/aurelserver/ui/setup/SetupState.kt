package com.medram.aurelserver.ui.setup

import android.content.Context
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.UnifiedAccount
import java.io.File
import java.util.Properties

/**
 * Where the first-run setup is: [WELCOME] (what is installed), [ACCOUNT] (the login) and [PERMISSIONS] are the three steps,
 * in this order, [BACKUP] the page opened from the first, [AUTO] the automatic setup running behind the app, [DONE]
 * finished. [RUNTIME] is the repair of Jellyfin.
 */
enum class SetupStep { WELCOME, ACCOUNT, PERMISSIONS, BACKUP, RUNTIME, AUTO, DONE }

/**
 * Where the first-run setup stands. Everything lives in the no-backup folder, so restoring a backup (which brings back
 * every SharedPreferences file) can neither send a set-up phone back into the setup nor move a running setup to
 * another step.
 */
object SetupState {
    private const val STARTED = "setup_started"
    private const val DONE = "setup_done"
    private const val STATE = "setup_state.properties"
    private const val K_STEP = "step"
    private const val K_RESTORED = "restored"

    private fun mark(c: Context, name: String) = File(c.applicationContext.noBackupFilesDir, name)

    @Synchronized
    private fun load(c: Context): Properties {
        val p = Properties()
        try { mark(c, STATE).takeIf { it.exists() }?.inputStream()?.use { p.load(it) } } catch (_: Throwable) {}
        return p
    }

    @Synchronized
    private fun edit(c: Context, block: Properties.() -> Unit) {
        val p = load(c)
        p.block()
        try {
            val f = mark(c, STATE)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "$STATE.tmp")
            tmp.outputStream().use { p.store(it, null) }
            if (!tmp.renameTo(f)) { f.outputStream().use { p.store(it, null) }; tmp.delete() }
        } catch (_: Throwable) {}
    }

    /** True once the setup has been finished, or for an install that was set up before this setup existed. */
    @JvmStatic
    fun isDone(c: Context): Boolean {
        if (mark(c, DONE).exists()) return true
        if (!mark(c, STARTED).exists() && JellyfinBootstrapper.isInitialized(c)) {
            markDoneFile(c)
            return true
        }
        return false
    }

    @JvmStatic
    fun markStarted(c: Context) {
        try { mark(c, STARTED).createNewFile() } catch (_: Throwable) {}
    }

    @JvmStatic
    fun markDoneFile(c: Context) {
        try { mark(c, DONE).createNewFile() } catch (_: Throwable) {}
    }

    /** The setup is finished: the old first-run dialogs (account, optional services, restore) must not come back. */
    @JvmStatic
    fun markDone(c: Context) {
        markDoneFile(c)
        UnifiedAccount.setFirstRunDone(c)
        c.applicationContext.getSharedPreferences("fishbowl", Context.MODE_PRIVATE).edit()
            .putBoolean("services_choice_pending", false)
            .putBoolean("first_run_restore_prompted", true)
            .apply()
    }

    /**
     * A backup was restored. During the setup it comes back to the welcome screen after the restart (which then shows
     * the restored account); a phone that is already set up stays set up.
     */
    @JvmStatic
    fun onRestored(c: Context) {
        if (mark(c, DONE).exists()) return
        markStarted(c)
        edit(c) {
            setProperty(K_RESTORED, "true")
            setProperty(K_STEP, SetupStep.WELCOME.name)
        }
    }

    /** A backup was restored during this setup. */
    @JvmStatic
    fun wasRestored(c: Context): Boolean = load(c).getProperty(K_RESTORED) == "true"

    @JvmStatic
    fun step(c: Context): SetupStep =
        runCatching { SetupStep.valueOf(load(c).getProperty(K_STEP, "")) }.getOrDefault(SetupStep.WELCOME)

    @JvmStatic
    fun setStep(c: Context, s: SetupStep) = edit(c) { setProperty(K_STEP, s.name) }

    /** The phone maker's own list of apps that may start by themselves cannot be read: the user was in it. */
    @JvmStatic
    fun autostartConfirmed(c: Context): Boolean = load(c).getProperty("autostart_confirmed") == "true"

    @JvmStatic
    fun setAutostartConfirmed(c: Context) = edit(c) { setProperty("autostart_confirmed", "true") }

    /** Steps of the finished setup that failed (stage names): they are tried again when the app opens, see [SetupTasks.resume]. */
    fun pending(c: Context): Set<String> =
        load(c).getProperty("pending_stages", "").split(',').filter { it.isNotEmpty() }.toSet()

    fun setPending(c: Context, stages: Set<String>) = edit(c) {
        if (stages.isEmpty()) { remove("pending_stages"); remove("pending_tries") }
        else setProperty("pending_stages", stages.joinToString(","))
    }

    /** How often the app already tried [pending] again by itself. */
    fun pendingTries(c: Context): Int = load(c).getProperty("pending_tries", "0").toIntOrNull() ?: 0

    fun addPendingTry(c: Context) {
        val n = pendingTries(c) + 1
        edit(c) { setProperty("pending_tries", n.toString()) }
    }

    /** "Run the setup again": back to the first step, nothing remembered from the last run. */
    @JvmStatic
    fun reset(c: Context) = edit(c) { clear() }
}
