package com.medram.aurelserver.ui.setup

import android.content.Context
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.UnifiedAccount
import java.io.File
import java.util.Properties

/**
 * Where the first-run setup is. [PERMISSIONS] is the welcome screen (what gets installed, the login, permissions),
 * [BACKUP] the restore screen opened from it, [AUTO] the automatic setup running behind the app, [DONE] finished.
 * RUNTIME is the Jellyfin repair screen; SERVICES, ACCOUNT and SYNC are steps of the old setup, read as the welcome.
 */
enum class SetupStep { PERMISSIONS, RUNTIME, SERVICES, BACKUP, ACCOUNT, SYNC, AUTO, DONE }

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
            setProperty(K_STEP, SetupStep.PERMISSIONS.name)
            remove("skipped_" + SetupStep.BACKUP.name)
        }
    }

    /** A backup was restored during this setup. */
    @JvmStatic
    fun wasRestored(c: Context): Boolean = load(c).getProperty(K_RESTORED) == "true"

    @JvmStatic
    fun step(c: Context): SetupStep =
        runCatching { SetupStep.valueOf(load(c).getProperty(K_STEP, "")) }.getOrDefault(SetupStep.PERMISSIONS)

    @JvmStatic
    fun setStep(c: Context, s: SetupStep) = edit(c) { setProperty(K_STEP, s.name) }

    /** The user chose to do this step later (the summary then says where to find it). */
    @JvmStatic
    fun isSkipped(c: Context, s: SetupStep): Boolean = load(c).getProperty("skipped_" + s.name) == "true"

    @JvmStatic
    fun setSkipped(c: Context, s: SetupStep, skipped: Boolean) = edit(c) {
        if (skipped) setProperty("skipped_" + s.name, "true") else remove("skipped_" + s.name)
    }

    /** Phone-maker autostart can't be read from Android: "opened" = the user went to its settings, "confirmed" = they said it is allowed. */
    @JvmStatic
    fun autostartOpened(c: Context): Boolean = load(c).getProperty("autostart_opened") == "true"

    @JvmStatic
    fun autostartConfirmed(c: Context): Boolean = load(c).getProperty("autostart_confirmed") == "true"

    @JvmStatic
    fun setAutostartOpened(c: Context) = edit(c) { setProperty("autostart_opened", "true") }

    @JvmStatic
    fun setAutostartConfirmed(c: Context) = edit(c) { setProperty("autostart_confirmed", "true") }

    /** "Run the setup again": back to the first step, nothing remembered from the last run. */
    @JvmStatic
    fun reset(c: Context) = edit(c) { clear() }
}
