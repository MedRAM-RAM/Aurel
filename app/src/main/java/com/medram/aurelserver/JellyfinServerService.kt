package com.medram.aurelserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.util.Log
import androidx.core.app.NotificationCompat
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.StackRestart
import com.medram.aurelserver.services.recoveryTargets
import com.medram.aurelserver.widget.AurelServicesWidgetProvider
import com.medram.aurelserver.widget.AurelWidgetProvider
import com.termux.R

/**
 * Universal Android Background Survival & Multi-Service Foreground Service.
 *
 * Keeps Aurel Server media server process alive across all Android devices & OEMs.
 * Holds PARTIAL_WAKE_LOCK as long as ANY service (Jellyfin, Transmission, Radarr,
 * Sonarr, Prowlarr) is running or active.
 * Activity does not own service lifetime.
 */
class JellyfinServerService : Service(), JellyfinController.Listener, MediaServiceManager.ServiceListener {

    private lateinit var controller: JellyfinController
    private var serviceManager: MediaServiceManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val multicastReleaseRunnable = Runnable {
        synchronized(this) {
            val lock = multicastLock
            if (lock != null && lock.isHeld) {
                try {
                    lock.release()
                    Log.i(TAG, "Wi-Fi MulticastLock released after discovery window (battery optimization)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to release MulticastLock: ${e.message}")
                }
            }
        }
    }
    private val restart = StackRestart()
    private val restartTimeout = Runnable {
        if (restart.pending) {
            restart.cancel()
            Log.w(TAG, "Restart cancelled: shutdown did not finish in time")
            android.widget.Toast.makeText(this, I18n.tr("Restart timed out"), android.widget.Toast.LENGTH_LONG).show()
            updateNotificationState()
        }
    }
    private var destroyed = false
    private var stoppingAll = false
    private var hasStarted = false
    private var serviceStartTimeMs = 0L

    private fun isStackActivePref(): Boolean = getSharedPreferences(PREF_NAME, MODE_PRIVATE).getBoolean(KEY_STACK_ACTIVE, false)

    private fun setStackActivePref(active: Boolean) {
        getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().putBoolean(KEY_STACK_ACTIVE, active).apply()
    }

    // -- Lifecycle -------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        controller = JellyfinController.getInstance()
        controller.setContext(applicationContext)
        controller.addListener(this)
        serviceManager = MediaServiceManager.getInstance(this)
        serviceManager?.addListener(this)
        acquireLocks()
        PasswordResetManager.getInstance(applicationContext).startMonitoring()
        com.medram.aurelserver.gateway.AurelGateway.start(applicationContext)
        com.medram.aurelserver.gateway.AurelGateway.warmUp(applicationContext)
        promoteToForeground(buildNotification("Jellyfin Server", "Starting...", false))
    }

    /** Marks the stack as wanted: keeps the process alive and shows [text] until the real state arrives. */
    private fun begin(title: String, text: String) {
        stoppingAll = false
        hasStarted = true
        acquireLocks()
        promoteToForeground(buildNotification(title, text, false))
    }

    private fun startEverything() {
        val sm = serviceManager
        if (sm != null) sm.startAllServices() else controller.start(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sm = serviceManager
        if (intent != null) {
            if (intent.action != ACTION_KEEP_ALIVE) {
                restart.cancel()
                mainHandler.removeCallbacks(restartTimeout)
            }
            when (val action = intent.action) {
                ACTION_START_JELLYFIN, ACTION_START -> {
                    Log.i(TAG, "Service received START_JELLYFIN - launching Jellyfin server only")
                    begin("Jellyfin Server", "Starting...")
                    sm?.startService("jellyfin")
                    updateNotificationState()
                }
                ACTION_STOP_JELLYFIN -> {
                    Log.i(TAG, "Service received STOP_JELLYFIN - stopping Jellyfin server only")
                    hasStarted = true
                    sm?.stopService("jellyfin")
                    updateNotificationState()
                }
                ACTION_START_ALL -> {
                    Log.i(TAG, "Service received START_ALL - launching all media stack services")
                    setStackActivePref(true)
                    begin("Jellyfin Server", "Starting services...")
                    startEverything()
                    updateNotificationState()
                }
                ACTION_STOP_ALL, ACTION_STOP -> {
                    Log.i(TAG, "Service received $action - stopping all media stack services")
                    setStackActivePref(false)
                    stoppingAll = true
                    hasStarted = false
                    releaseLocks()
                    sm?.stopAllServices()
                    sm?.stopService("jellyfin")
                    refreshWidgets()
                    stopSelf()
                }
                ACTION_RESTART_ALL -> {
                    Log.i(TAG, "Service received RESTART_ALL - restarting all media stack services")
                    val token = restart.begin()
                    begin("Aurel Server", I18n.tr("Restarting services…"))
                    mainHandler.postDelayed(restartTimeout, 60_000L)
                    sm?.stopAllServices()
                    controller.stopForRestart {
                        mainHandler.post {
                            restart.coreStopped(token)
                            updateNotificationState()
                        }
                    }
                }
                ACTION_TOGGLE_SERVICE -> {
                    toggleService(intent.getStringExtra(EXTRA_SERVICE_ID))
                    updateNotificationState()
                }
                ACTION_KEEP_ALIVE -> {
                    if (!stoppingAll || sm?.allServices.orEmpty().any { it.isStarting }) {
                        stoppingAll = false
                        hasStarted = true
                        acquireLocks()
                    }
                    updateNotificationState()
                }
            }
        } else {
            // Intent is null: restarted by Android after the low-memory killer (START_STICKY)
            val activeServices: Set<String> = sm?.persistedActiveServices ?: emptySet()
            val targets = recoveryTargets(activeServices, isStackActivePref(), sm?.recoveryCompanions().orEmpty())
            Log.i(TAG, "Android restarted the service. Restoring: $targets")
            if (targets.isNotEmpty()) {
                begin("Aurel Server", I18n.tr("Recovering…"))
                if ("jellyfin" in targets) sm?.startService("jellyfin")
                if (targets.any { it != "jellyfin" }) sm?.autoRevivePersistedServices(applicationContext)
                updateNotificationState()
            } else {
                // The user stopped the services earlier: dismiss any transient notification
                Log.i(TAG, "No services were active prior to OS kill; releasing resources and terminating service.")
                releaseLocks()
                dismissNotification()
                stopSelf()
            }
        }
        return START_STICKY // Restart service if killed by the OS
    }

    private fun toggleService(serviceId: String?) {
        Log.i(TAG, "Service received TOGGLE_SERVICE for: $serviceId")
        val sm = serviceManager
        if ("jellyfin".equals(serviceId, ignoreCase = true)) {
            if (controller.state == JellyfinController.State.STOPPING) return
            if (controller.state == JellyfinController.State.RUNNING || controller.state == JellyfinController.State.STARTING || controller.state == JellyfinController.State.INITIALIZING) {
                Log.i(TAG, "Stopping Jellyfin via service toggle")
                sm?.stopService("jellyfin")
            } else {
                Log.i(TAG, "Starting Jellyfin via service toggle")
                begin("Jellyfin Server", "Starting...")
                sm?.startService("jellyfin")
            }
        } else if (sm != null && serviceId != null) {
            val ms = sm.getService(serviceId) ?: return
            if (ms.state == ServiceState.STOPPING) return
            if (ms.isRunning || ms.isStarting) {
                Log.i(TAG, "Stopping companion service via toggle: $serviceId")
                sm.stopService(serviceId)
            } else {
                Log.i(TAG, "Starting companion service via toggle: $serviceId")
                begin("Aurel Server Services", "Starting ${ms.displayName}...")
                sm.startService(serviceId, applicationContext)
            }
        }
    }

    /** Takes the service out of the foreground and removes its notification. */
    private fun dismissNotification() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
            else stopForeground(true)
            (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        destroyed = true
        restart.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        controller.removeListener(this)
        serviceManager?.removeListener(this)
        PasswordResetManager.getInstance(applicationContext).stopMonitoring()
        com.medram.aurelserver.gateway.AurelGateway.stop()
        releaseLocks()
        dismissNotification()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "Aurel Server task removed from recents - preserving foreground streaming & download service")
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // -- Listeners -------------------------------------------------------------

    override fun onServerChanged(state: JellyfinController.State) {
        updateNotificationState()
        AurelQuickSettingsTileService.requestTileUpdate(this)
    }

    override fun onBootstrapProgress(message: String?, percent: Int) = updateNotificationState()

    override fun onServiceStateChanged(serviceId: String, state: ServiceState) = updateNotificationState()

    private fun refreshWidgets() {
        AurelWidgetProvider.updateAllWidgets(applicationContext)
        AurelServicesWidgetProvider.updateAllWidgets(applicationContext)
    }

    private fun updateNotificationState() {
        mainHandler.post {
            if (destroyed || stoppingAll) return@post
            if (restart.pending) {
                if (!restart.takeIfReady(serviceManager?.companionsStopped != false)) return@post
                mainHandler.removeCallbacks(restartTimeout)
                startEverything()
            }
            val jfState = controller.state ?: JellyfinController.State.STOPPED
            val jfRunning = jfState == JellyfinController.State.RUNNING
            val all = serviceManager?.allServices.orEmpty()
            val activeCompanions = all
                .filter { !it.manifest.isCore && it.isRunning }
                .map { it.displayName }

            val isInitializing = jfState == JellyfinController.State.INITIALIZING
            val companionsStarting = serviceManager?.restoringCompanions == true ||
                all.any { !it.manifest.isCore && it.isStarting }
            val isStarting = jfState == JellyfinController.State.STARTING || isInitializing || companionsStarting
            val anyRunning = jfRunning || activeCompanions.isNotEmpty()
            val isFailed = jfState == JellyfinController.State.FAILED ||
                jfState == JellyfinController.State.CRASHED || jfState == JellyfinController.State.CRASH_LOOP

            if (anyRunning) {
                if (serviceStartTimeMs == 0L) serviceStartTimeMs = System.currentTimeMillis()
            } else if (!isStarting) {
                serviceStartTimeMs = 0
            }

            if (anyRunning || isStarting) {
                hasStarted = true
                acquireLocks()
                val fullUrl = NetworkUtils.getLanAddress() ?: "http://127.0.0.1:8096"
                val title: String
                val shortText: String
                val expandedText: String
                val subText: String
                when {
                    isInitializing -> {
                        val bMsg = controller.bootstrapProgressMessage
                        val displayPct = maxOf(5, controller.bootstrapProgressPercent)
                        title = "Jellyfin Setup ($displayPct%)"
                        shortText = if (!bMsg.isNullOrEmpty()) bMsg else "Configuring server environment..."
                        expandedText = shortText
                        subText = "$displayPct%"
                    }
                    isStarting && !anyRunning -> {
                        title = if (companionsStarting) "Aurel Server" else "Jellyfin Server"
                        shortText = if (companionsStarting) I18n.tr("Starting services…") else "Starting server..."
                        expandedText = shortText
                        subText = "Starting"
                    }
                    jfRunning -> {
                        title = "Jellyfin Server"
                        shortText = fullUrl
                        if (activeCompanions.isNotEmpty()) {
                            subText = "Online • ${activeCompanions.size} Active"
                            expandedText = "$fullUrl\nServices: ${TextUtils.join(", ", activeCompanions)}"
                        } else {
                            subText = "Online"
                            expandedText = fullUrl
                        }
                    }
                    else -> {
                        // only companions are running; Jellyfin is stopped
                        title = "Aurel Server Services"
                        shortText = "${activeCompanions.size} active: ${TextUtils.join(", ", activeCompanions)}"
                        expandedText = "Running services:\n• ${TextUtils.join("\n• ", activeCompanions)}"
                        subText = "${activeCompanions.size} Active"
                    }
                }
                promoteToForeground(
                    buildNotification(title, shortText, expandedText, subText, jfRunning, anyRunning, isInitializing, isFailed)
                )
                refreshWidgets()
            } else if (isFailed && hasStarted) {
                // A failure: report the real error instead of leaving "Starting..." or stopping silently
                serviceStartTimeMs = 0
                releaseLocks()
                val err = controller.lastError ?: "Server stopped unexpectedly"
                val title = if (jfState == JellyfinController.State.CRASH_LOOP) "Jellyfin: Crash Loop" else "Jellyfin: Server Error"
                promoteToForeground(buildNotification(title, err, err, "Error", false, false, false, true))
                refreshWidgets()
            } else if (hasStarted) {
                // fully stopped cleanly after having been active
                serviceStartTimeMs = 0
                hasStarted = false
                releaseLocks()
                refreshWidgets()
                dismissNotification()
                stopSelf()
            }
        }
    }

    private fun promoteToForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    return
                } catch (t: Throwable) {
                    Log.w(TAG, "startForeground with mediaPlayback type failed, falling back: ${t.message}")
                }
            }
            startForeground(NOTIFICATION_ID, notification)
        } catch (e: Throwable) {
            Log.e(TAG, "startForeground error: ${e.message}", e)
        }
    }

    // -- WakeLock & MulticastLock Management -----------------------------------

    @Synchronized
    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aurel Server:ServerWakeLock")?.also { it.setReferenceCounted(false) }
        }
        val wl = wakeLock
        if (wl != null && !wl.isHeld) {
            wl.acquire(24 * 60 * 60 * 1000L) // 24 hours
            Log.i(TAG, "CPU WakeLock acquired for Aurel Server media stack & background supervision")
        }
        acquireWifiLock()
        acquireDiscoveryMulticastLock(DISCOVERY_WINDOW_MS)
    }

    /** Keeps the Wi-Fi radio at full speed while the server runs: without it Android sleeps the radio between packets and video stutters. */
    @Synchronized
    private fun acquireWifiLock() {
        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Aurel Server:ServerWifiLock")
                    ?.also { it.setReferenceCounted(false) }
            }
            val lock = wifiLock ?: return
            if (!lock.isHeld) {
                lock.acquire()
                Log.i(TAG, "Wi-Fi lock (high performance) acquired")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire the Wi-Fi lock: ${e.message}")
        }
    }

    @Synchronized
    fun acquireDiscoveryMulticastLock(durationMs: Long) {
        if (multicastLock == null) {
            try {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
                multicastLock = wm?.createMulticastLock("Aurel Server:SmartTvMulticastLock")?.also { it.setReferenceCounted(false) }
            } catch (e: Exception) {
                Log.w(TAG, "Could not initialize Wi-Fi MulticastLock: ${e.message}")
            }
        }
        val lock = multicastLock ?: return
        try {
            if (!lock.isHeld) {
                lock.acquire()
                Log.i(TAG, "Wi-Fi MulticastLock acquired for ${durationMs / 1000}s discovery window")
            }
            mainHandler.removeCallbacks(multicastReleaseRunnable)
            mainHandler.postDelayed(multicastReleaseRunnable, durationMs)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire MulticastLock: ${e.message}")
        }
    }

    @Synchronized
    private fun releaseLocks() {
        mainHandler.removeCallbacks(multicastReleaseRunnable)
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.i(TAG, "CPU WakeLock released")
            }
        }
        wifiLock?.let {
            try {
                if (it.isHeld) it.release()
            } catch (_: Exception) {
            }
        }
        multicastLock?.let {
            if (it.isHeld) {
                try {
                    it.release()
                    Log.i(TAG, "Wi-Fi MulticastLock released")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to release MulticastLock: ${e.message}")
                }
            }
        }
    }

    // -- Notification helpers --------------------------------------------------

    private fun buildNotification(title: String, text: String, isRunning: Boolean): Notification =
        buildNotification(title, text, null, if (isRunning) "Online" else "Starting", isRunning, isRunning, false, false)

    private fun buildNotification(
        title: String, shortText: String, expandedText: String?, subText: String?,
        isJfRunning: Boolean, isAnyRunning: Boolean, isInitializing: Boolean, isFailed: Boolean,
    ): Notification {
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openIntent = Intent(this, AurelActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)
        val stopPi = PendingIntent.getService(this, 1, Intent(this, JellyfinServerService::class.java).setAction(ACTION_STOP), piFlags)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(shortText)
            .setSmallIcon(R.drawable.ic_aurel_logo)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        if (!subText.isNullOrEmpty()) builder.setSubText(subText)

        when {
            isAnyRunning -> {
                builder.setColor(Color.parseColor("#10B981")) // emerald green for the active stack
                if (serviceStartTimeMs > 0) {
                    builder.setWhen(serviceStartTimeMs)
                    builder.setUsesChronometer(true)
                }
            }
            isInitializing -> {
                builder.setColor(Color.parseColor("#38BDF8")) // sky blue for setup
                builder.setProgress(100, maxOf(5, controller.bootstrapProgressPercent), false)
            }
            isFailed -> builder.setColor(Color.parseColor("#EF4444")) // crimson for an error
            else -> builder.setColor(Color.parseColor("#F59E0B")) // amber for starting
        }

        if (!expandedText.isNullOrEmpty()) {
            builder.setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(expandedText))
        }

        when {
            isJfRunning -> {
                val web = Intent(this, JellyfinWebActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                builder.addAction(R.drawable.ic_open_in_browser, "Open", PendingIntent.getActivity(this, 2, web, piFlags))
                builder.addAction(R.drawable.ic_stop, I18n.tr("Stop All"), stopPi)
            }
            isAnyRunning -> { // companions running, Jellyfin stopped
                builder.addAction(R.drawable.ic_aurel_logo, "Dashboard", openPi)
                builder.addAction(R.drawable.ic_stop, "Stop All", stopPi)
            }
            isFailed -> {
                val retry = Intent(this, JellyfinServerService::class.java).setAction(ACTION_START)
                builder.addAction(R.drawable.ic_restart, "Retry", PendingIntent.getService(this, 3, retry, piFlags))
                builder.addAction(R.drawable.ic_aurel_logo, "Dashboard", openPi)
            }
            else -> builder.addAction(R.drawable.ic_stop, "Stop", stopPi)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm?.deleteNotificationChannel("jellyfin_server")
        } catch (_: Throwable) {
        }
        val channel = NotificationChannel(CHANNEL_ID, "Jellyfin Media Server", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Jellyfin media server and background supervision"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm?.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "JellyfinServerService"
        const val ACTION_START = "com.medram.aurelserver.START"
        const val ACTION_START_JELLYFIN = "com.medram.aurelserver.START_JELLYFIN"
        const val ACTION_STOP_JELLYFIN = "com.medram.aurelserver.STOP_JELLYFIN"
        const val ACTION_START_ALL = "com.medram.aurelserver.START_ALL"
        const val ACTION_RESTART_ALL = "com.medram.aurelserver.RESTART_ALL"
        const val ACTION_TOGGLE_SERVICE = "com.medram.aurelserver.TOGGLE_SERVICE"
        const val EXTRA_SERVICE_ID = "service_id"
        const val ACTION_STOP = "com.medram.aurelserver.STOP"
        const val ACTION_STOP_ALL = "com.medram.aurelserver.STOP_ALL"
        const val ACTION_KEEP_ALIVE = "com.medram.aurelserver.KEEP_ALIVE"
        const val CHANNEL_ID = "fishbowl_server_service"
        private const val NOTIFICATION_ID = 1001
        private const val DISCOVERY_WINDOW_MS = 60_000L // 60 seconds SSDP/mDNS discovery window
        private const val PREF_NAME = "fishbowl_service"
        private const val KEY_STACK_ACTIVE = "stack_active"
    }
}
