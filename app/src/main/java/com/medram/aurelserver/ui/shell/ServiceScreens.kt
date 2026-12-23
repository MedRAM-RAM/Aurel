package com.medram.aurelserver.ui.shell

import com.termux.R
import android.app.Activity
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.LibraryTabView
import com.medram.aurelserver.ProwlarrTabView
import com.medram.aurelserver.RadarrTabView
import com.medram.aurelserver.SonarrTabView
import com.medram.aurelserver.TransmissionTabView
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.discover.DiscoverView
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.model.ServiceState
import com.medram.aurelserver.ui.downloads.DownloadsView
import com.medram.aurelserver.ui.notifications.NotificationsView
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.settings.SettingsTab
import com.medram.aurelserver.ui.setup.SetupTasks
import java.util.Locale

/**
 * The service screens (Library, Sonarr, Radarr, Transmission, Prowlarr, Discover): built the first time they are
 * needed, shown by tab number, and covered by a "not installed / not running" page while their service is down.
 */
class ServiceScreens(private val act: Activity, private val host: Host) {

    interface Host {
        fun content(): FrameLayout?
        fun setupOverlay(): View?
        fun isSetupShowing(): Boolean
        fun bottomInset(): Int
        fun controller(): JellyfinController?
        /** Shows [tab]; Back from it returns to [returnTo]. */
        fun openFrom(tab: Int, returnTo: Int)
        /** The Discover tab: where series and movies are added. */
        fun openDiscover()
        /** A notification was tapped: show the screen it is about. */
        fun openNotice(kind: String)
        fun showInstall(svc: ManagedService)
        fun startJellyfin()
        /** The Import section of the Media tab (Radarr / Sonarr manual import). */
        fun openImport()
    }

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private val main = Handler(Looper.getMainLooper())

    var library: LibraryTabView? = null; private set
    var sonarr: SonarrTabView? = null; private set
    var radarr: RadarrTabView? = null; private set
    var transmission: TransmissionTabView? = null; private set
    var prowlarr: ProwlarrTabView? = null; private set
    var discover: DiscoverView? = null; private set
    var downloads: DownloadsView? = null; private set
    var notifications: NotificationsView? = null; private set

    private var libraryV: View? = null
    private var sonarrV: View? = null
    private var radarrV: View? = null
    private var transmissionV: View? = null
    private var prowlarrV: View? = null
    private var discoverV: View? = null
    private var downloadsV: View? = null
    private var notificationsV: View? = null

    private var gateView: LinearLayout? = null
    private var gateKey = ""
    private val gatePoll = Runnable { updateGate(currentTab) }
    private var currentTab = 0
    private var prebuildStep = 0

    /** Builds the screen of [tab] the first time it is needed and adds it under the setup overlay. */
    fun ensure(tab: Int) {
        var v: View? = null
        when {
            tab == 5 && library == null -> { library = LibraryTabView(act); v = library!!.getView(); libraryV = v }
            tab == 6 && sonarr == null -> {
                sonarr = SonarrTabView(act).also { it.openDiscover = Runnable { host.openDiscover() } }
                v = sonarr!!.getView(); sonarrV = v
            }
            tab == ServicesMenu.TAB_RADARR && radarr == null -> {
                radarr = RadarrTabView(act).also { it.openDiscover = Runnable { host.openDiscover() } }
                v = radarr!!.getView(); radarrV = v
            }
            tab == ServicesMenu.TAB_TRANSMISSION && transmission == null -> {
                transmission = TransmissionTabView(act).also {
                    @Suppress("DEPRECATION")
                    it.finished = Runnable { act.onBackPressed() }
                }
                v = transmission!!.getView(); transmissionV = v
            }
            tab == ServicesMenu.TAB_PROWLARR && prowlarr == null -> { prowlarr = ProwlarrTabView(act); v = prowlarr!!.getView(); prowlarrV = v }
            tab == ServicesMenu.TAB_DISCOVER && discover == null -> { discover = DiscoverView(act); v = discover!!.view; discoverV = v }
            tab == ServicesMenu.TAB_DOWNLOADS && downloads == null -> { downloads = DownloadsView(act, downloadsHost); v = downloads!!.view; downloadsV = v }
            tab == ServicesMenu.TAB_NOTIFICATIONS && notifications == null -> {
                notifications = NotificationsView(act, NotificationsView.Host { kind -> host.openNotice(kind) })
                v = notifications!!.view; notificationsV = v
            }
        }
        val c = host.content()
        if (v == null || c == null) return
        v.visibility = View.GONE
        addUnderOverlay(c, v)
        I18n.attach(v)
    }

    /** What the Downloads screen opens in the full Transmission screen. */
    private val downloadsHost = object : DownloadsView.Host {
        private fun transmission(): TransmissionTabView? {
            ensure(ServicesMenu.TAB_TRANSMISSION)
            return transmission
        }
        override fun openAdd() { transmission()?.showAdd(); host.openFrom(ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_DOWNLOADS) }
        override fun openLimits() { transmission()?.showSettings(); host.openFrom(ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_DOWNLOADS) }
        override fun openHistory() { transmission()?.showHistory(); host.openFrom(ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_DOWNLOADS) }
        override fun openDetail(id: Int) { transmission()?.showTorrent(id); host.openFrom(ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_DOWNLOADS) }
        override fun openImport() = host.openImport()
    }

    private fun addUnderOverlay(c: FrameLayout, v: View) {
        val overlay = host.setupOverlay()
        val idx = if (overlay != null) c.indexOfChild(overlay) else -1
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (idx >= 0) c.addView(v, idx, lp) else c.addView(v, lp)
    }

    /** Show the screen of [active] and hide the others. */
    fun applyVisibility(active: Int) {
        libraryV?.visibility = if (active == 5) View.VISIBLE else View.GONE
        sonarrV?.visibility = if (active == 6) View.VISIBLE else View.GONE
        radarrV?.visibility = if (active == ServicesMenu.TAB_RADARR) View.VISIBLE else View.GONE
        transmissionV?.visibility = if (active == ServicesMenu.TAB_TRANSMISSION) View.VISIBLE else View.GONE
        notificationsV?.visibility = if (active == ServicesMenu.TAB_NOTIFICATIONS) View.VISIBLE else View.GONE
        prowlarrV?.visibility = if (active == ServicesMenu.TAB_PROWLARR) View.VISIBLE else View.GONE
        // The Downloads screen sits behind the same "not installed / not running" page as Transmission itself.
        if (active != ServicesMenu.TAB_DOWNLOADS) downloadsV?.visibility = View.GONE
        discoverV?.let {
            val show = active == ServicesMenu.TAB_DISCOVER
            if (show && it.visibility != View.VISIBLE) discover?.refresh()
            it.visibility = if (show) View.VISIBLE else View.GONE
        }
        updateGate(active)
    }

    /** The tab was opened: refresh its screen. */
    fun onShown(active: Int) {
        when (active) {
            5 -> library?.refresh()
            6 -> sonarr?.refresh()
            ServicesMenu.TAB_RADARR -> radarr?.refresh()
            ServicesMenu.TAB_TRANSMISSION -> transmission?.refresh()
            ServicesMenu.TAB_PROWLARR -> prowlarr?.refresh()
            ServicesMenu.TAB_DOWNLOADS -> downloads?.refresh()
            ServicesMenu.TAB_NOTIFICATIONS -> notifications?.refresh()
        }
    }

    /** Back inside a screen (a detail page, a search...). True when the screen handled it. */
    /** The buttons of [tab]'s screen for the app header (next to the bell). */
    fun headerActionsFor(tab: Int): List<HeaderAction> = when (tab) {
        3 -> listOf(SettingsTab.supportAction(act), SettingsTab.feedbackAction(act))
        ServicesMenu.TAB_DOWNLOADS -> listOf(
            HeaderAction(R.drawable.ic_refresh, "Refresh", Runnable { downloads?.refresh() }),
            HeaderAction(R.drawable.ic_settings, "Queue & limits", Runnable { downloads?.openQueue() }),
        )
        ServicesMenu.TAB_DISCOVER -> listOf(
            HeaderAction(R.drawable.ic_search, "Search", Runnable { discover?.toggleSearch() }),
            HeaderAction(R.drawable.ic_refresh, "Refresh", Runnable { discover?.reload() }),
            HeaderAction(R.drawable.ic_settings, "Settings", Runnable { discover?.openSettings() }),
        )
        5 -> library?.headerActions().orEmpty()
        6 -> sonarr?.headerActions().orEmpty()
        ServicesMenu.TAB_RADARR -> radarr?.headerActions().orEmpty()
        ServicesMenu.TAB_PROWLARR -> prowlarr?.headerActions().orEmpty()
        ServicesMenu.TAB_TRANSMISSION -> transmission?.headerActions().orEmpty()
        else -> emptyList()
    }

    fun onBack(active: Int): Boolean = when (active) {
        5 -> library?.onBack() == true
        6 -> sonarr?.onBack() == true
        ServicesMenu.TAB_RADARR -> radarr?.onBack() == true
        ServicesMenu.TAB_TRANSMISSION -> transmission?.onBack() == true
        ServicesMenu.TAB_PROWLARR -> prowlarr?.onBack() == true
        else -> false
    }

    /** Opens the Radarr movie or Sonarr series page of a title added from Discover. */
    fun showTitle(movie: Boolean, id: Int) {
        ensure(if (movie) ServicesMenu.TAB_RADARR else 6)
        if (movie) radarr?.showMovie(id) else sonarr?.showSeries(id)
    }

    /** Opens the queue of Radarr or Sonarr. */
    fun showQueue(movies: Boolean) {
        ensure(if (movies) ServicesMenu.TAB_RADARR else 6)
        if (movies) radarr?.showQueue() else sonarr?.showQueue()
    }

    /** After start-up, builds the remaining screens one at a time while the UI is idle. */
    fun schedulePrebuild() {
        val order = intArrayOf(6, ServicesMenu.TAB_RADARR, ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_PROWLARR, 5)
        if (prebuildStep >= order.size) return
        main.postDelayed({
            if (act.isFinishing || act.isDestroyed) return@postDelayed
            if (prebuildStep < order.size) ensure(order[prebuildStep++])
            schedulePrebuild()
        }, 700)
    }

    // -- Service gate: a screen opened while its service is missing or stopped ----------------------

    private fun serviceId(tab: Int): String? = when (tab) {
        5 -> "jellyfin"
        6 -> "sonarr"
        ServicesMenu.TAB_RADARR -> "radarr"
        ServicesMenu.TAB_TRANSMISSION, ServicesMenu.TAB_DOWNLOADS -> "transmission"
        ServicesMenu.TAB_PROWLARR -> "prowlarr"
        else -> null
    }

    private fun screenView(tab: Int): View? = when (tab) {
        5 -> libraryV
        6 -> sonarrV
        ServicesMenu.TAB_RADARR -> radarrV
        ServicesMenu.TAB_TRANSMISSION -> transmissionV
        ServicesMenu.TAB_DOWNLOADS -> downloadsV
        ServicesMenu.TAB_PROWLARR -> prowlarrV
        else -> null
    }

    /** 0 = ready, 1 = not installed, 2 = stopped, 3 = starting, 4 = blocked. */
    private fun gateState(sid: String): Int = try {
        if ("jellyfin" == sid) {
            when (host.controller()?.state ?: JellyfinController.State.STOPPED) {
                JellyfinController.State.RUNNING -> 0
                JellyfinController.State.STARTING, JellyfinController.State.INITIALIZING -> 3
                else -> 2
            }
        } else {
            val svc = MediaServiceManager.getInstance(act).getService(sid)
            when {
                svc == null -> 1
                svc.isBlocked -> 4
                !svc.isInstalled -> 1
                svc.isRunning -> 0
                svc.isStarting || svc.state == ServiceState.RECOVERING -> 3
                else -> 2
            }
        }
    } catch (t: Throwable) {
        0
    }

    /**
     * A service screen only shows its settings while the service is installed and running. Otherwise it shows one
     * clear message with the action that fixes it: install, or start. The screen comes back by itself once ready.
     */
    fun updateGate(active: Int) {
        currentTab = active
        main.removeCallbacks(gatePoll)
        val c = host.content() ?: return
        val sid = serviceId(active)
        val overlay = host.isSetupShowing()
        val real = if (sid == null || overlay) 0 else gateState(sid)
        // The setup installs and starts it already: a second install would write into the same files.
        val state = if ((real == 1 || real == 2) && SetupTasks.autoRunning) 5 else real
        val tabView = screenView(active)
        if (state == 0) {
            val wasGated = gateView?.visibility == View.VISIBLE
            gateView?.visibility = View.GONE
            gateKey = ""
            if (sid != null && tabView != null && !overlay) {
                tabView.visibility = View.VISIBLE
                if (wasGated) onShown(active)
            }
            return
        }
        tabView?.visibility = View.GONE
        val gate = gateView ?: UiKit.column(act).also {
            it.gravity = Gravity.CENTER
            it.setBackgroundColor(AppTheme.bg())
            it.isClickable = true
            addUnderOverlayMatch(c, it)
            gateView = it
        }
        gate.visibility = View.VISIBLE
        gate.bringToFront()
        host.setupOverlay()?.bringToFront()
        gate.setPadding(dp(32), dp(24), dp(32), host.bottomInset() + dp(24))

        val key = "$sid:$state"
        if (key != gateKey) {
            gateKey = key
            gate.removeAllViews()
            val gs = if ("jellyfin" == sid) null else MediaServiceManager.getInstance(act).getService(sid!!)
            val name = gs?.displayName ?: (sid!!.substring(0, 1).uppercase(Locale.ROOT) + sid.substring(1))

            val logo = ImageView(act)
            logo.setImageResource(ServiceLooks.iconRes(sid))
            logo.alpha = if (state == 3) 1f else 0.55f
            gate.addView(logo, LinearLayout.LayoutParams(dp(64), dp(64)))

            val title = UiKit.title(act, name)
            title.gravity = Gravity.CENTER
            title.setPadding(0, dp(16), 0, dp(6))
            gate.addView(title, LinearLayout.LayoutParams(-2, -2))

            val msg = when (state) {
                1 -> I18n.tr("Not installed. Tap to install it.")
                2 -> I18n.tr("Not running. Tap to start it.")
                3 -> I18n.tr("Starting… this screen opens by itself when it is ready.")
                5 -> I18n.tr("The setup is getting this service ready. The bar at the top shows how far it is.")
                else -> I18n.tr("This service is not compatible with this phone.")
            }
            val body = UiKit.body(act, msg)
            body.gravity = Gravity.CENTER
            gate.addView(body, LinearLayout.LayoutParams(-2, -2))

            if (state == 3 || state == 5) {
                val pb = ProgressBar(act)
                pb.isIndeterminate = true
                pb.indeterminateTintList = ColorStateList.valueOf(AppTheme.accent())
                gate.addView(pb, LinearLayout.LayoutParams(dp(28), dp(28)).apply { topMargin = dp(20) })
            } else if (state == 1 || state == 2) {
                val id = sid!!
                val action = UiKit.primary(act, SettingsKit.buttonLabel(if (state == 1) "INSTALL" else "START")) {
                    if (state == 1) {
                        MediaServiceManager.getInstance(act).getService(id)?.let { host.showInstall(it) }
                    } else if ("jellyfin" == id) {
                        host.startJellyfin()
                    } else {
                        MediaServiceManager.getInstance(act).startService(id)
                    }
                    main.postDelayed({ updateGate(currentTab) }, 600)
                }
                gate.addView(action, LinearLayout.LayoutParams(dp(200), dp(44)).apply { topMargin = dp(20) })
                gate.setOnClickListener { action.performClick() }
            }
            I18n.attach(gate)
        }
        if (state == 1 || state == 2) {
            // the whole screen is the button; keep watching in case the service is started elsewhere
            main.postDelayed(gatePoll, 2500)
        } else {
            gate.setOnClickListener(null)
            main.postDelayed(gatePoll, 1200)
        }
    }

    private fun addUnderOverlayMatch(c: FrameLayout, v: View) {
        val overlay = host.setupOverlay()
        val idx = if (overlay != null) c.indexOfChild(overlay) else -1
        val lp = FrameLayout.LayoutParams(-1, -1)
        if (idx >= 0) c.addView(v, idx, lp) else c.addView(v, lp)
    }
}
