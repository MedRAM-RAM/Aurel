package com.medram.aurelserver.ui.shell

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.ServiceLooks
import com.termux.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * The menu behind the Menu item of the bottom bar: icons fanned on two arcs around a close button that takes the
 * Menu item's place. The outer arc holds the services (their logos, with a dot that is green while the service
 * runs), the inner arc Media and Activity. Notifications are the bell in the header. Screens already in the bottom bar are not repeated.
 * There are no labels: a long press shows the name, and every icon carries it for TalkBack.
 */
class RadialMenu(private val act: Activity, private val host: Host) {

    interface Host {
        fun selectTab(tab: Int)
        fun activeTab(): Int
        fun isMediaStackEnabled(): Boolean
        /** The bottom bar's Menu item, where the menu opens from (null: the bottom-start corner). */
        fun menuAnchor(): View?
        /** The menu opened or closed (the bar's menu icon morphs to an X and back). */
        fun onMenuOpenChanged(open: Boolean) {}
    }

    private class Item(val tab: Int, val icon: Int, val label: String, val logo: Boolean, val serviceId: String?)

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    private var overlay: FrameLayout? = null
    private var closeButton: FrameLayout? = null
    private var closeIcon: MenuMorphDrawable? = null
    private var bubble: TextView? = null
    private val itemViews = ArrayList<Pair<Item, FrameLayout>>()
    private var inner = emptyList<Item>()
    private var outer = emptyList<Item>()

    var isOpen = false
        private set

    fun build(shell: FrameLayout) {
        val o = FrameLayout(act).also { overlay = it }
        o.setBackgroundColor(AppTheme.withAlpha(AppTheme.bg(), 0xD9))
        o.visibility = View.GONE
        o.alpha = 0f
        o.isClickable = true
        o.setOnClickListener { close() }
        o.elevation = dp(16).toFloat()
        shell.addView(o, FrameLayout.LayoutParams(-1, -1))
        rebuildItems()
    }

    fun rebuildItems() {
        val o = overlay ?: return
        val stack = host.isMediaStackEnabled()
        val jellyfin = Item(5, R.drawable.logo_jellyfin, ServiceLooks.fullName("jellyfin"), true, "jellyfin")
        if (stack) {
            outer = listOf(
                jellyfin,
                Item(6, R.drawable.logo_sonarr, ServiceLooks.fullName("sonarr"), true, "sonarr"),
                Item(TAB_RADARR, R.drawable.logo_radarr, ServiceLooks.fullName("radarr"), true, "radarr"),
                Item(TAB_PROWLARR, R.drawable.logo_prowlarr, ServiceLooks.fullName("prowlarr"), true, "prowlarr"),
                Item(TAB_TRANSMISSION, ServiceLooks.iconRes("transmission"), ServiceLooks.fullName("transmission"), true, "transmission"),
            )
            inner = listOf(
                Item(1, R.drawable.ic_services, "Media", false, null),
                Item(2, R.drawable.ic_activity, "Activity", false, null),
            )
        } else {
            // Without the media stack Activity is in the bottom bar.
            outer = emptyList()
            inner = listOf(jellyfin)
        }
        o.removeAllViews()
        itemViews.clear()
        for (it in outer + inner) {
            val v = itemView(it)
            itemViews.add(it to v)
            o.addView(v, FrameLayout.LayoutParams(dp(ITEM_DP), dp(ITEM_DP), Gravity.LEFT or Gravity.TOP))
        }
        val c = closeView().also { closeButton = it }
        o.addView(c, FrameLayout.LayoutParams(dp(ITEM_DP), dp(ITEM_DP), Gravity.LEFT or Gravity.TOP))
        val b = TextView(act).also { bubble = it }
        b.textSize = 13f
        b.typeface = UiKit.BOLD
        b.setTextColor(AppTheme.text())
        b.background = UiKit.shape(act, AppTheme.inner(), AppTheme.outlineStrong(), UiKit.R_PILL)
        b.setPadding(dp(12), dp(6), dp(12), dp(6))
        b.visibility = View.GONE
        o.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP))
    }

    private fun itemView(item: Item): FrameLayout {
        val f = FrameLayout(act)
        f.isClickable = true
        f.isFocusable = true
        f.setOnClickListener { host.selectTab(item.tab) }
        f.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showName(item, it)
            true
        }
        val icon = ImageView(act)
        icon.tag = "icon"
        icon.setImageResource(item.icon)
        f.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        if (item.serviceId != null) {
            val dot = View(act)
            dot.tag = "dot"
            f.addView(dot, FrameLayout.LayoutParams(dp(13), dp(13), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(2)
                marginEnd = dp(2)
            })
        }
        return f
    }

    private fun closeView(): FrameLayout {
        val f = FrameLayout(act)
        f.isClickable = true
        f.isFocusable = true
        f.contentDescription = I18n.tr("Close")
        f.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(AppTheme.accent())
        }
        f.setOnClickListener { close() }
        val x = ImageView(act)
        val m = MenuMorphDrawable(dp(2).toFloat(), AppTheme.textSecondary(), AppTheme.onAccent())
        closeIcon = m
        x.setImageDrawable(m)
        f.addView(x, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        return f
    }

    /** Colours each icon for the open screen and each service dot for its state. */
    private fun paint() {
        val active = host.activeTab()
        for ((item, v) in itemViews) {
            val sel = item.tab == active
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (sel) AppTheme.inner() else AppTheme.card())
                setStroke(dp(1), if (sel) AppTheme.accent() else AppTheme.outlineStrong())
            }
            val icon = v.findViewWithTag<ImageView>("icon")
            if (!item.logo) icon.setColorFilter(if (sel) AppTheme.accent() else AppTheme.textSecondary())
            val running = item.serviceId?.let { isRunning(it) }
            v.findViewWithTag<View>("dot")?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (running == true) AppTheme.success() else AppTheme.textMuted())
                setStroke(dp(2), AppTheme.bg())
            }
            val name = I18n.tr(item.label)
            v.contentDescription = when (running) {
                null -> name
                true -> name + ", " + I18n.tr("Running")
                false -> name + ", " + I18n.tr("Stopped")
            }
        }
    }

    private fun isRunning(id: String): Boolean = runCatching {
        if (id == "jellyfin") JellyfinController.getInstance()?.state == JellyfinController.State.RUNNING
        else MediaServiceManager.getInstance(act).getService(id)?.isRunning == true
    }.getOrDefault(false)

    private fun showName(item: Item, anchor: View) {
        val b = bubble ?: return
        val o = overlay ?: return
        b.text = I18n.tr(item.label)
        b.animate().cancel()
        b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val lp = b.layoutParams as FrameLayout.LayoutParams
        val left = anchor.left + anchor.width / 2 - b.measuredWidth / 2
        lp.leftMargin = left.coerceIn(dp(8), (o.width - b.measuredWidth - dp(8)).coerceAtLeast(dp(8)))
        lp.topMargin = (anchor.top - b.measuredHeight - dp(8)).coerceAtLeast(dp(8))
        b.layoutParams = lp
        b.visibility = View.VISIBLE
        b.alpha = 0f
        b.animate().alpha(1f).setDuration(120).withEndAction {
            b.animate().alpha(0f).setStartDelay(1400).setDuration(200).withEndAction { b.visibility = View.GONE }.start()
        }.start()
    }

    fun updateSelection() {
        if (isOpen) paint()
    }

    fun toggle() { if (isOpen) close() else open() }

    fun open() {
        val o = overlay ?: return
        if (isOpen) return
        if (o.width == 0) {
            o.visibility = View.INVISIBLE
            o.post { if (!isOpen) { o.visibility = View.GONE; open() } }
            return
        }
        isOpen = true
        paint()
        val (cx, cy) = center(o)
        val inward = if (cx < o.width / 2f) 1f else -1f
        val half = dp(ITEM_DP) / 2f
        val cb = closeButton!!
        place(cb, cx - half, cy - half)
        // The menu icon becomes the X: the bars fold into a cross while the accent circle grows under them.
        cb.background?.alpha = 255
        cb.scaleX = 0.55f
        cb.scaleY = 0.55f
        cb.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(OvershootInterpolator(1.6f)).start()
        closeIcon?.progress = 0f
        closeIcon?.animateTo(true, 320)
        host.onMenuOpenChanged(true)

        var order = 0
        fun arc(list: List<Item>, radiusDp: Int, from: Float, to: Float) {
            val r = dp(radiusDp).toFloat()
            list.forEachIndexed { i, item ->
                val deg = if (list.size == 1) (from + to) / 2 else from + (to - from) * i / (list.size - 1)
                val a = Math.toRadians(deg.toDouble())
                val x = cx + inward * r * sin(a).toFloat()
                val y = cy - r * cos(a).toFloat()
                val v = itemViews.first { it.first === item }.second
                place(v, x - half, y - half)
                v.translationX = cx - x
                v.translationY = cy - y
                v.scaleX = 0.3f
                v.scaleY = 0.3f
                v.alpha = 0f
                v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                    .setStartDelay(order++ * 24L).setDuration(260).setInterpolator(OvershootInterpolator(1.1f)).start()
            }
        }
        if (outer.isEmpty()) {
            arc(inner, INNER_DP, 12f, 56f)
        } else {
            arc(inner, INNER_DP, 6f, 60f)
            arc(outer, OUTER_DP, 0f, 64f)
        }
        bubble?.visibility = View.GONE
        o.visibility = View.VISIBLE
        o.animate().alpha(1f).setDuration(180).start()
    }

    fun close() {
        val o = overlay ?: return
        if (!isOpen) return
        isOpen = false
        val (cx, cy) = center(o)
        val half = dp(ITEM_DP) / 2f
        for ((_, v) in itemViews) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            v.animate().translationX(cx - half - lp.leftMargin).translationY(cy - half - lp.topMargin)
                .scaleX(0.3f).scaleY(0.3f).alpha(0f).setStartDelay(0).setDuration(160)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        closeButton?.animate()?.scaleX(0.55f)?.scaleY(0.55f)?.setDuration(200)?.start()
        closeIcon?.animateTo(false, 220)
        host.onMenuOpenChanged(false)
        o.animate().alpha(0f).setDuration(180).withEndAction { if (!isOpen) o.visibility = View.GONE }.start()
    }

    /** The centre of the Menu item in the overlay, or the bottom-start corner without a bottom bar. */
    private fun center(o: View): Pair<Float, Float> {
        val a = host.menuAnchor()
        if (a != null && a.isShown && a.width > 0) {
            val ao = IntArray(2)
            val oo = IntArray(2)
            a.getLocationInWindow(ao)
            o.getLocationInWindow(oo)
            return (ao[0] - oo[0] + a.width / 2f) to (ao[1] - oo[1] + a.height / 2f)
        }
        val rtl = act.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = dp(56).toFloat()
        return (if (rtl) o.width - x else x) to (o.height - dp(80).toFloat())
    }

    private fun place(v: View, left: Float, top: Float) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = left.toInt()
        lp.topMargin = top.toInt()
        v.layoutParams = lp
    }

    companion object {
        private const val ITEM_DP = 52
        private const val INNER_DP = 118
        private const val OUTER_DP = 216

        const val TAB_DISCOVER = 7
        const val TAB_RADARR = 10
        const val TAB_PROWLARR = 11
        const val TAB_TRANSMISSION = 12
        /** The Downloads screen of the bottom bar, and the notification list opened by the bell. */
        const val TAB_DOWNLOADS = 13
        const val TAB_NOTIFICATIONS = 14
    }
}
