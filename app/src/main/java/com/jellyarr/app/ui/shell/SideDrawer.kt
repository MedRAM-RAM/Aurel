package com.jellyarr.app.ui.shell

import com.jellyarr.app.ThemedGradient
import android.app.Activity
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.AbsSeekBar
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.jellyarr.app.AppTheme
import com.jellyarr.app.UiKit
import com.termux.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The side drawer (Library, Sonarr, Radarr...) and the swipe gesture that opens and closes it.
 * It sits over the shell, above the floating bottom bar.
 */
class SideDrawer(private val act: Activity, private val host: Host) {

    interface Host {
        fun selectTab(tab: Int)
        fun activeTab(): Int
        fun isMediaStackEnabled(): Boolean
        fun isSetupShowing(): Boolean
        fun bottomInset(): Int
        /** Pass an event on to the activity's normal dispatch. */
        fun dispatchSuper(ev: MotionEvent): Boolean
    }

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    private var scrim: FrameLayout? = null
    private var panel: LinearLayout? = null
    private var menu: DrawerMenu? = null
    var isOpen = false
        private set

    private val rtl get() = act.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    /** -1 = hidden off the left edge (LTR), +1 = off the right edge (RTL). */
    private val offscreenSign get() = if (rtl) 1 else -1

    fun build(shell: FrameLayout) {
        val s = FrameLayout(act).also { scrim = it }
        s.setBackgroundColor(0x99000000.toInt())
        s.visibility = View.GONE
        s.alpha = 0f
        s.setOnClickListener { close() }
        shell.addView(s, FrameLayout.LayoutParams(-1, -1))

        val p = LinearLayout(act).also { panel = it }
        p.orientation = LinearLayout.VERTICAL
        p.gravity = Gravity.CENTER_HORIZONTAL
        p.background = background()
        p.setPadding(0, dp(20), 0, dp(12))
        p.visibility = View.GONE
        p.isClickable = true
        p.elevation = dp(12).toFloat()
        var downX = 0f
        p.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_DOWN) downX = ev.rawX
            else if (ev.action == MotionEvent.ACTION_MOVE && (ev.rawX - downX) * offscreenSign > dp(36)) {
                close()
                return@setOnTouchListener true
            }
            false
        }
        val m = DrawerMenu(act) { tab -> host.selectTab(tab) }.also { menu = it }
        m.setFooter("Jellyarr v" + com.termux.BuildConfig.VERSION_NAME)
        p.addView(m.view, LinearLayout.LayoutParams(-1, -1))
        shell.addView(p, FrameLayout.LayoutParams(dp(WIDTH_DP), -1).apply { gravity = Gravity.START })
        rebuildItems()
    }

    /** Card-coloured panel whose rounded corners and hairline face the content, in both LTR and RTL. */
    private fun background(): Drawable = ThemedGradient().apply {
        setColor(AppTheme.card())
        val r = UiKit.dp(act, AppTheme.radius(20f)).toFloat()
        // corner order: top-left, top-right, bottom-right, bottom-left (x,y pairs)
        cornerRadii = if (rtl) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        setStroke(dp(1), AppTheme.outline())
    }

    fun applyInsets(top: Int) {
        panel?.setPadding(0, top + dp(20), 0, dp(12))
    }

    fun rebuildItems() {
        val m = menu ?: return
        val stack = host.isMediaStackEnabled()
        val items = ArrayList<DrawerMenu.Item>()
        items.add(DrawerMenu.Item(0, R.drawable.ic_home, "Dashboard", "Media"))
        items.add(DrawerMenu.Item(5, R.drawable.logo_jellyfin, "Jellyfin Library", "Media", true))
        if (stack) {
            items.add(DrawerMenu.Item(TAB_DISCOVER, R.drawable.ic_discover, "Discover", "Media"))
            items.add(DrawerMenu.Item(1, R.drawable.ic_services, "Media", "Media"))
            items.add(DrawerMenu.Item(6, R.drawable.logo_sonarr, "Sonarr", "Services", true))
            items.add(DrawerMenu.Item(TAB_RADARR, R.drawable.logo_radarr, "Radarr", "Services", true))
            items.add(DrawerMenu.Item(TAB_PROWLARR, R.drawable.logo_prowlarr, "Prowlarr", "Services", true))
            items.add(DrawerMenu.Item(TAB_TRANSMISSION, R.drawable.logo_transmission, "Transmission", "Services", true))
        }
        items.add(DrawerMenu.Item(2, R.drawable.ic_activity, "Activity", "System"))
        items.add(DrawerMenu.Item(TAB_NOTIFICATIONS, R.drawable.ic_bell, "Notifications", "System"))
        items.add(DrawerMenu.Item(3, R.drawable.ic_settings, "Settings", "System"))
        m.setItems(items)
        updateSelection()
    }

    fun updateSelection() {
        menu?.setSelected(host.activeTab())
    }

    fun toggle() { if (isOpen) close() else open() }

    /** Keeps the drawer and its scrim above the bottom navigation bar so they never cover it. */
    fun syncBottomMargin() {
        val h = host.bottomInset()
        for (v in listOfNotNull(panel, scrim)) {
            val lp = v.layoutParams
            if (lp is FrameLayout.LayoutParams && lp.bottomMargin != h) {
                lp.bottomMargin = h
                v.layoutParams = lp
            }
        }
    }

    fun open() {
        val p = panel ?: return
        val s = scrim ?: return
        if (isOpen) return
        syncBottomMargin()
        isOpen = true
        updateSelection()
        s.visibility = View.VISIBLE
        p.visibility = View.VISIBLE
        p.translationX = (offscreenSign * dp(WIDTH_DP)).toFloat()
        s.animate().alpha(1f).setDuration(200).start()
        p.animate().translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
    }

    fun close() {
        val p = panel ?: return
        val s = scrim ?: return
        if (!isOpen) return
        isOpen = false
        s.animate().alpha(0f).setDuration(180).withEndAction { if (!isOpen) s.visibility = View.GONE }.start()
        p.animate().translationX((offscreenSign * dp(WIDTH_DP)).toFloat()).setDuration(180)
            .withEndAction { if (!isOpen) p.visibility = View.GONE }.start()
    }

    // -- Swipe gesture --------------------------------------------------------------------------

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var tracking = false
    private var swallow = false
    private val hitLoc = IntArray(2)

    /** True when the finger landed on something that scrolls or drags sideways (chip rows, sliders, pagers...). */
    private fun startsOnHorizontalScroller(rawX: Float, rawY: Float): Boolean {
        val root = act.window?.decorView ?: return false
        return blocksSwipe(root, rawX.roundToInt(), rawY.roundToInt(), 0)
    }

    private fun blocksSwipe(v: View?, x: Int, y: Int, depth: Int): Boolean {
        if (v == null || depth > 80 || v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return false
        if (v === panel || v === scrim) return false
        v.getLocationOnScreen(hitLoc)
        if (x < hitLoc[0] || y < hitLoc[1] || x >= hitLoc[0] + v.width || y >= hitLoc[1] + v.height) return false
        if (v is HorizontalScrollView || v is AbsSeekBar || "h-scroll" == v.tag ||
            v.canScrollHorizontally(1) || v.canScrollHorizontally(-1)) return true
        val cls = v.javaClass.name
        if (cls.contains("ViewPager") || cls.endsWith("Slider")) return true
        if (v is ViewGroup) {
            for (i in v.childCount - 1 downTo 0) if (blocksSwipe(v.getChildAt(i), x, y, depth + 1)) return true
        }
        return false
    }

    /**
     * Swipe anywhere: a clearly horizontal fling toward the inside (rightwards in LTR, leftwards in RTL)
     * opens the drawer; the opposite fling closes it. Gestures that start on a horizontal scroller,
     * during setup, or with more than one finger are left to the views.
     * Returns true when the event was consumed here.
     */
    fun onTouch(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (swallow) {
            // The rest of a gesture that opened / closed the drawer belongs to nobody else.
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallow = false
            if (action != MotionEvent.ACTION_DOWN) return true
            swallow = false
        }
        try {
            if (panel == null) return false
            val slop = ViewConfiguration.get(act).scaledTouchSlop
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    downTime = ev.eventTime
                    tracking = !host.isSetupShowing() && (isOpen || !startsOnHorizontalScroller(downX, downY))
                }
                MotionEvent.ACTION_POINTER_DOWN -> tracking = false
                MotionEvent.ACTION_MOVE -> {
                    if (!tracking) return false
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dy) > slop * 2 && abs(dy) > abs(dx)) {
                        tracking = false   // vertical scroll: never steal it later
                        return false
                    }
                    val quick = ev.eventTime - downTime < 700
                    if (quick && abs(dx) > max(slop * 4, dp(48)) && abs(dx) > abs(dy) * 2.5f) {
                        val inward = if (rtl) dx < 0 else dx > 0
                        tracking = false
                        if (isOpen != inward) {
                            if (inward) open() else close()
                            val c = MotionEvent.obtain(ev)
                            c.action = MotionEvent.ACTION_CANCEL
                            host.dispatchSuper(c)
                            c.recycle()
                            swallow = true
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
            }
        } catch (ignored: Throwable) {}
        return false
    }

    companion object {
        const val WIDTH_DP = 296
        const val TAB_DISCOVER = 7
        const val TAB_RADARR = 10
        const val TAB_PROWLARR = 11
        const val TAB_TRANSMISSION = 12
        /** The Downloads screen of the bottom bar, and the notification list opened by the bell. */
        const val TAB_DOWNLOADS = 13
        const val TAB_NOTIFICATIONS = 14
    }
}
