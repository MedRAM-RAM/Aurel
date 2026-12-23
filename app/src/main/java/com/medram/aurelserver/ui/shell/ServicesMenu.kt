package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.ServiceLooks
import com.termux.R

/** One entry of the services menu: a service screen with its state, or a plain screen ([service] is null). */
internal class MenuItem(val tab: Int, val icon: Int, val title: String, val service: String? = null, val running: Boolean = false) {
    /** "Movies · Radarr, On": what TalkBack says and a long press shows. */
    val spoken: String get() =
        if (service == null) I18n.tr(title) else ServiceLooks.fullName(service) + ", " + I18n.tr(if (running) "On" else "Off")
}

/**
 * The services menu behind the bottom bar's Menu item: the service screens with their state, then Media and Activity.
 * Screens of the bottom bar are not repeated here, and notifications are the bell in the header.
 *
 * It is shown in one of four ways ([AppTheme.getMenuStyle], drawn by [MenuBody]), always in the shape of the bar and from
 * the side where the language starts. The bar stays lit above the dimmed screen: its Menu icon turns into the X that closes
 * the menu, and its other items still work.
 */
class ServicesMenu(private val act: Activity, private val host: Host, private val running: (String) -> Boolean = { runs(act, it) }) {

    interface Host {
        fun selectTab(tab: Int)
        fun activeTab(): Int
        fun isMediaStackEnabled(): Boolean
        /** The bottom bar, or null before it is built. */
        fun bar(): BottomNav?
    }

    private var overlay: FrameLayout? = null
    private var body: MenuBody? = null

    var isOpen = false
        private set

    /** Adds the hidden menu to [shell]: over the screen, and under the bar, which is added after it. */
    fun build(shell: FrameLayout) {
        val o = FrameLayout(act).also { overlay = it }
        o.visibility = View.GONE
        o.isClickable = true
        o.setOnClickListener { close() }
        ViewCompat.setAccessibilityPaneTitle(o, I18n.tr("Services menu"))
        // Turned or resized while it is open: its places belong to the old size.
        o.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (isOpen && ob > ot && (r - l != or - ol || b - t != ob - ot)) close()
        }
        shell.addView(o, FrameLayout.LayoutParams(-1, -1))
    }

    private fun services(): List<MenuItem> {
        val shown = if (host.isMediaStackEnabled()) SERVICES else SERVICES.take(1)
        return shown.map { (tab, id) -> MenuItem(tab, ServiceLooks.iconRes(id), ServiceLooks.title(id), id, running(id)) }
    }

    /** Without the media stack Activity is in the bottom bar and there is nothing to import. */
    private fun screens(): List<MenuItem> = if (!host.isMediaStackEnabled()) emptyList()
    else listOf(MenuItem(1, R.drawable.ic_services, "Media"), MenuItem(2, R.drawable.ic_activity, "Activity"))

    fun toggle() { if (isOpen) close() else open() }

    fun open() {
        val o = overlay ?: return
        val bar = host.bar() ?: return
        val button = bar.menuItem() ?: return
        if (isOpen || button.width == 0) return
        isOpen = true
        o.animate().cancel()
        o.removeAllViews()
        // Built new each time: the bar, the screen and the services may have changed since.
        val b = MenuBody(act, o, bar, button, services(), screens(), host.activeTab()) { host.selectTab(it) }
        body = b
        b.build(AppTheme.getMenuStyle(act))
        o.setBackgroundColor(AppTheme.withAlpha(AppTheme.bg(), if (b.hasGround) 0xA6 else 0xD9))
        o.alpha = 0f
        o.visibility = View.VISIBLE
        o.animate().alpha(1f).setDuration(160).start()
        b.moves.forEachIndexed { i, m ->
            m.view.translationX = m.dx
            m.view.translationY = m.dy
            m.view.scaleX = m.scale
            m.view.scaleY = m.scale
            m.view.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(i * 20L).setDuration(240).setInterpolator(ENTER).start()
        }
        behind(o, false)
        bar.setMenuOpen(true)
    }

    fun close() {
        val o = overlay ?: return
        if (!isOpen) return
        isOpen = false
        for (m in body?.moves.orEmpty()) {
            m.view.animate().translationX(m.dx).translationY(m.dy).scaleX(m.scale).scaleY(m.scale)
                .setStartDelay(0).setDuration(160).setInterpolator(LEAVE).start()
        }
        body = null
        o.animate().alpha(0f).setDuration(160).withEndAction {
            o.visibility = View.GONE
            o.removeAllViews()
        }.start()
        behind(o, true)
        host.bar()?.setMenuOpen(false)
    }

    /** The dimmed screen under the menu: TalkBack passes over it while the menu is open. */
    private fun behind(o: View, reachable: Boolean) {
        val shell = o.parent as? FrameLayout ?: return
        for (i in 0 until shell.indexOfChild(o)) {
            shell.getChildAt(i).importantForAccessibility =
                if (reachable) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    companion object {
        const val TAB_DISCOVER = 7
        const val TAB_RADARR = 10
        const val TAB_PROWLARR = 11
        const val TAB_TRANSMISSION = 12
        /** The Downloads screen of the bottom bar, and the notification list opened by the bell. */
        const val TAB_DOWNLOADS = 13
        const val TAB_NOTIFICATIONS = 14

        /** The service screens in the order Home has them; the library is there without the media stack too. */
        private val SERVICES = listOf(
            5 to "jellyfin", TAB_RADARR to "radarr", 6 to "sonarr", TAB_TRANSMISSION to "transmission", TAB_PROWLARR to "prowlarr")

        private fun runs(act: Activity, id: String): Boolean = runCatching {
            if (id == "jellyfin") JellyfinController.getInstance()?.state == JellyfinController.State.RUNNING
            else MediaServiceManager.getInstance(act).getService(id)?.isRunning == true
        }.getOrDefault(false)

        private val ENTER = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        private val LEAVE = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
