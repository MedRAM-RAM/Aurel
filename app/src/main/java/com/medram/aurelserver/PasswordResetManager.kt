package com.medram.aurelserver

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.FileObserver
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.termux.R
import com.termux.shared.termux.TermuxConstants
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Monitors Jellyfin data directory for password reset PIN tokens generated when a user
 * triggers "Forgot Password" on the Jellyfin web client.
 *
 * Automatically mirrors the reset PIN to app-private storage with 5-minute auto-deletion,
 * and posts a dedicated high-priority system notification with a direct 'COPY PIN' action button.
 */
class PasswordResetManager private constructor(context: Context) {

    class ActiveResetInfo(
        @JvmField val pin: String,
        @JvmField val userName: String?,
        @JvmField val expirationIso: String?,
        @JvmField val timestampMs: Long,
        @JvmField val expiresMs: Long,
    ) {
        val isExpired: Boolean get() = System.currentTimeMillis() >= expiresMs

        val remainingSeconds: Long get() = maxOf(0L, (expiresMs - System.currentTimeMillis()) / 1000L)
    }

    fun interface ResetStateListener {
        fun onResetStateChanged(info: ActiveResetInfo?)
    }

    private val appContext: Context = context.applicationContext
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AurelPasswordResetWatcher").apply { isDaemon = true }
    }
    private val processedPins = HashSet<String>()
    private var fileObserver: FileObserver? = null
    private var isMonitoring = false

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager?
            if (nm != null) {
                val channel = NotificationChannel(CHANNEL_ID, I18n.tr("Password reset"), NotificationManager.IMPORTANCE_HIGH)
                channel.description = I18n.tr("The code for a new library password.")
                channel.enableVibration(true)
                channel.setShowBadge(true)
                nm.createNotificationChannel(channel)
            }
        }
    }

    private var poll: java.util.concurrent.ScheduledFuture<*>? = null

    /** Starts continuous monitoring for Jellyfin password reset token files. */
    @Synchronized
    fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true

        // Periodic background poll every 3 seconds to ensure reliability across all Android versions
        poll?.cancel(false)
        poll = scheduler.scheduleWithFixedDelay({ checkAndProcessTokens() }, 1, 3, TimeUnit.SECONDS)

        // FileObserver for instantaneous inotify dispatch
        try {
            val jfShareDir = getJellyfinShareDir()
            if (jfShareDir.exists()) {
                val mask = FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or FileObserver.DELETE or FileObserver.MOVED_FROM
                fileObserver = object : FileObserver(jfShareDir.absolutePath, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path != null && path.startsWith("passwordreset") && path.endsWith(".json")) {
                            if ((event and (DELETE or MOVED_FROM)) != 0) {
                                sActiveResetInfo?.userName?.let { JellyfinAccountManager.removeKnownPassword(appContext, it) }
                                clearActiveResetInfo()
                                notifyResetListeners(null)
                            } else {
                                scheduler.execute { checkAndProcessTokens() }
                            }
                        }
                    }
                }.also { it.startWatching() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "FileObserver initialization skipped: " + t.message)
        }

        // Clean up any stale files on startup
        scheduler.execute { cleanupExpiredPasswordFiles() }
    }

    /** Stops monitoring. */
    @Synchronized
    fun stopMonitoring() {
        if (!isMonitoring) return
        isMonitoring = false
        // Without this every start/stop cycle of the server service left one more 3 s poll running.
        poll?.cancel(false)
        poll = null
        try { fileObserver?.stopWatching() } catch (ignored: Throwable) {}
        fileObserver = null
    }

    /** Checks immediately for pending password reset tokens. */
    fun checkOnce() {
        scheduler.execute { checkAndProcessTokens() }
    }

    private fun getJellyfinShareDir() = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin")

    fun getPasswordDirectory(): File = getPasswordDirectory(appContext)

    private fun resetFilesIn(dir: File): Array<File>? =
        dir.listFiles { _, name -> name != null && name.startsWith("passwordreset") && name.endsWith(".json") }

    private fun checkAndProcessTokens() {
        try {
            cleanupExpiredPasswordFiles()
            val jfDir = getJellyfinShareDir()
            if (!jfDir.exists() || !jfDir.isDirectory) return
            resetFilesIn(jfDir)?.forEach { processResetJsonFile(it) }
        } catch (t: Throwable) {
            Log.e(TAG, "Error checking password reset tokens", t)
        }
    }

    private fun broadcastUpdate() {
        try {
            appContext.sendBroadcast(Intent(ACTION_PASSWORD_RESET_UPDATED).setPackage(appContext.packageName))
        } catch (ignored: Throwable) {}
    }

    private fun processResetJsonFile(rf: File) {
        try {
            val json = JSONObject(rf.readText(Charsets.UTF_8).lines().joinToString(""))
            val pin = json.optString("Pin", "").trim()
            val userName = json.optString("UserName", "").trim()
            val expiration = json.optString("ExpirationDate", "").trim()
            if (pin.isEmpty()) return

            synchronized(processedPins) {
                if (!processedPins.add(pin)) return
            }

            Log.i(TAG, "Active Jellyfin Password Reset PIN detected for user: $userName")

            // 1. Write the PIN to app-private files
            val passwordDir = getPasswordDirectory()
            val pinTextFile = File(passwordDir, "jellyfin_password_reset_pin.txt")
            val userPinTextFile = File(passwordDir, "jellyfin_password_reset_$userName.txt")

            val content = "==================================================\n" +
                "Aurel Server Jellyfin Password Reset PIN\n" +
                "==================================================\n" +
                "Username:   $userName\n" +
                "Reset PIN:  $pin\n" +
                "Expires:    $expiration\n" +
                "Generated:  " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n" +
                "\n" +
                "NOTE: This file will be automatically deleted in 5 minutes\n" +
                "to protect account security and prevent storage buildup.\n" +
                "==================================================\n"

            writeTextFile(pinTextFile, content)
            writeTextFile(userPinTextFile, content)

            // 2. Schedule deletion within 5 minutes
            scheduleFileDeletion(pinTextFile, EXPIRATION_DURATION_MS)
            scheduleFileDeletion(userPinTextFile, EXPIRATION_DURATION_MS)

            // 3. Update active in-app reset state
            val nowMs = System.currentTimeMillis()
            val resetInfo = ActiveResetInfo(pin, userName, expiration, nowMs, nowMs + EXPIRATION_DURATION_MS)
            sActiveResetInfo = resetInfo
            notifyResetListeners(resetInfo)
            broadcastUpdate()

            // 4. Schedule automatic clearing of active in-app reset after 5 minutes
            scheduler.schedule({
                if (sActiveResetInfo?.pin == pin) {
                    sActiveResetInfo = null
                    notifyResetListeners(null)
                    broadcastUpdate()
                }
            }, EXPIRATION_DURATION_MS, TimeUnit.MILLISECONDS)

            // 5. Post Dedicated System Notification with 'COPY PIN' Action
            postSystemNotification(pin, userName)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to process password reset file: " + rf.name, t)
        }
    }

    private fun writeTextFile(file: File, content: String) {
        if (!MediaStorageManager.safeAtomicWrite(file, content.toByteArray(Charsets.UTF_8))) {
            Log.e(TAG, "Failed safe atomic write of reset PIN file: " + file.absolutePath)
        }
    }

    private fun scheduleFileDeletion(file: File, delayMs: Long) {
        scheduler.schedule({
            try {
                if (file.exists()) {
                    val deleted = file.delete()
                    Log.i(TAG, "Auto-deleted temporary PIN file: ${file.name} (success=$deleted)")
                }
            } catch (ignored: Throwable) {}
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    /** Purges temporary password reset files older than 5 minutes to prevent storage accumulation. */
    fun cleanupExpiredPasswordFiles() {
        try {
            val passwordDir = getPasswordDirectory()
            if (passwordDir.exists() && passwordDir.isDirectory) {
                val now = System.currentTimeMillis()
                passwordDir.listFiles()?.forEach { if (now - it.lastModified() > EXPIRATION_DURATION_MS) it.delete() }
            }

            // Also clean up any legacy plaintext PIN files that may have been written to public external storage
            try {
                val legacy = File(MediaStorageManager.DEFAULT_MEDIA_ROOT, "password")
                if (legacy.exists() && legacy.isDirectory) {
                    legacy.listFiles { _, name -> name != null && name.startsWith("jellyfin_password_reset") }?.forEach { it.delete() }
                }
            } catch (ignored: Throwable) {}

            // Also check internal Jellyfin share directory for expired reset json files
            val jfDir = getJellyfinShareDir()
            if (jfDir.exists() && jfDir.isDirectory) {
                val now = System.currentTimeMillis()
                resetFilesIn(jfDir)?.forEach { if (now - it.lastModified() > EXPIRATION_DURATION_MS + 60_000L) it.delete() }
            }

            if (sActiveResetInfo?.isExpired == true) {
                sActiveResetInfo = null
                notifyResetListeners(null)
            }
        } catch (ignored: Throwable) {}
    }

    private fun postSystemNotification(pin: String, userName: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted. PIN written to file only.")
                return
            }

            // Intent to Copy PIN directly to clipboard
            val copyIntent = Intent(appContext, CopyPinReceiver::class.java).apply {
                action = CopyPinReceiver.ACTION_COPY_PIN
                putExtra(CopyPinReceiver.EXTRA_PIN, pin)
                putExtra(CopyPinReceiver.EXTRA_NOTIFICATION_ID, NOTIFICATION_ID)
            }
            val pFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val copyPendingIntent = PendingIntent.getBroadcast(appContext, 101, copyIntent, pFlags)

            // Intent to open Aurel Server Activity if user taps notification body
            val activityIntent = Intent(appContext, AurelActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("focus_password_pin", pin)
            }
            val activityPendingIntent = PendingIntent.getActivity(appContext, 102, activityIntent, pFlags)

            val title = "Jellyfin Password Reset PIN: $pin"
            val shortText = "User: $userName | PIN: $pin (Expires in 5 min)"
            val detailedText = "Username: $userName\n" +
                "Reset PIN: $pin\n" +
                "Saved in: /sdcard/AurelServerMedia/password/\n" +
                "Expires in 5 minutes. Tap 'COPY PIN' below."

            val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_aurel_logo)
                .setContentTitle(I18n.tr(title))
                .setContentText(I18n.tr(shortText))
                .setStyle(NotificationCompat.BigTextStyle().bigText(I18n.tr(detailedText)))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                // The PIN resets the Jellyfin admin password: hidden on the lock screen.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(
                    NotificationCompat.Builder(appContext, CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_aurel_logo)
                        .setContentTitle(I18n.tr("Jellyfin password reset"))
                        .setContentText(I18n.tr("Unlock the phone to see the PIN"))
                        .build()
                )
                .setAutoCancel(true)
                .setTimeoutAfter(EXPIRATION_DURATION_MS)
                .setContentIntent(activityPendingIntent)
                .addAction(android.R.drawable.ic_menu_save, I18n.tr("COPY PIN"), copyPendingIntent)

            NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, builder.build())
            Log.i(TAG, "Dedicated Password Reset PIN system notification posted successfully!")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed posting password reset notification", t)
        }
    }

    companion object {
        private const val TAG = "PasswordResetManager"
        const val CHANNEL_ID = "fishbowl_password_reset_channel"
        const val NOTIFICATION_ID = 2048
        const val EXPIRATION_DURATION_MS = 5 * 60 * 1000L // 5 minutes
        const val ACTION_PASSWORD_RESET_UPDATED = "com.medram.aurelserver.ACTION_PASSWORD_RESET_UPDATED"

        @Volatile
        private var sActiveResetInfo: ActiveResetInfo? = null
        private val sListeners = CopyOnWriteArraySet<ResetStateListener>()

        @Volatile
        private var instance: PasswordResetManager? = null

        @JvmStatic
        fun getActiveResetInfo(): ActiveResetInfo? {
            val info = sActiveResetInfo
            if (info != null && info.isExpired) {
                sActiveResetInfo = null
                notifyResetListeners(null)
            }
            return sActiveResetInfo
        }

        @JvmStatic
        fun clearActiveResetInfo() {
            sActiveResetInfo = null
            notifyResetListeners(null)
        }

        @JvmStatic
        fun registerListener(listener: ResetStateListener?) {
            if (listener != null) {
                sListeners.add(listener)
                listener.onResetStateChanged(getActiveResetInfo())
            }
        }

        @JvmStatic
        fun unregisterListener(listener: ResetStateListener?) {
            if (listener != null) sListeners.remove(listener)
        }

        private fun notifyResetListeners(info: ActiveResetInfo?) {
            for (l in sListeners) {
                try { l.onResetStateChanged(info) } catch (ignored: Throwable) {}
            }
        }

        @JvmStatic
        fun getInstance(context: Context): PasswordResetManager =
            instance ?: synchronized(PasswordResetManager::class.java) {
                instance ?: PasswordResetManager(context).also { instance = it }
            }

        /** Legacy compatibility accessor; redirects to app-private storage. */
        @JvmStatic
        fun getPasswordDirectory(context: Context?): File {
            val baseDir = context?.filesDir ?: File(TermuxConstants.TERMUX_HOME_DIR, ".fishbowl")
            val passDir = File(baseDir, "password_resets")
            if (!passDir.exists()) passDir.mkdirs()
            return passDir
        }
    }
}
