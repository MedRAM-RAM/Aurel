package com.medram.aurelserver.ui.shell

import com.medram.aurelserver.Retheme
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import com.termux.R

/**
 * The bottom bar (Menu, Home, Discover, Downloads, Settings) and the screen header with the bell above the content.
 * Icons only (a long press shows the name; each item carries it for TalkBack). Three looks, chosen in
 * Settings > Appearance: a floating card across the width, a flat line along the bottom edge with a small glowing
 * mark over the open screen, or a compact island in the middle. Corners follow the corner setting.
 */
class BottomNav(private val act: Activity, private val host: Host) {

    interface Host {
        fun activeTab(): Int
        fun isMediaStackEnabled(): Boolean
        fun isDrawerTab(tab: Int): Boolean
        fun toggleDrawer()
        /** A different item was tapped. */
        fun switchTo(tab: Int)
        /** The item of the screen already shown was tapped again. */
        fun reselected(tab: Int)
    }

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())

    lateinit var view: LinearLayout
        private set

    private val style: Int = AppTheme.getNavStyle(act)

    /** The flat "line" look instead of the floating card. */
    val isLine: Boolean = style == AppTheme.NAV_LINE
    private val isIsland: Boolean = style == AppTheme.NAV_ISLAND

    private var systemInset = 0

    /** The menu icon, which turns into an X while the radial menu is open. */
    var menuIcon: MenuMorphDrawable? = null
        private set

    fun build(): LinearLayout {
        val nav = LinearLayout(act)
        view = nav
        nav.orientation = LinearLayout.HORIZONTAL
        nav.gravity = Gravity.CENTER
        when {
            isLine -> {
                // Flat on the screen's background, a hairline on top; it runs under the system navigation bar.
                nav.background = LayerDrawable(arrayOf(ColorDrawable(AppTheme.outline()), ColorDrawable(AppTheme.bg()))).apply {
                    setLayerInset(1, 0, dp(1), 0, 0)
                }
                nav.minimumHeight = dp(56)
            }
            else -> {
                nav.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), if (isIsland) 30 else 24)
                nav.elevation = dp(if (isIsland) 10 else 8).toFloat()
                nav.clipToOutline = true
                nav.outlineProvider = ViewOutlineProvider.BACKGROUND
                nav.minimumHeight = dp(if (isIsland) 56 else 60)
            }
        }
        applyInsets(0)
        populate()
        return nav
    }

    /** Places the bar for a system navigation bar [inset] px tall (margins for the card, padding for the line). */
    fun applyInsets(inset: Int) {
        systemInset = inset
        when {
            isLine -> view.setPadding(dp(4), dp(2), dp(4), inset)
            isIsland -> view.setPadding(dp(6), dp(5), dp(6), dp(5))
            else -> view.setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        val lp = view.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        when {
            isLine -> lp.setMargins(0, 0, 0, 0)
            isIsland -> {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                lp.setMargins(dp(14), 0, dp(14), dp(12) + inset)
            }
            else -> lp.setMargins(dp(14), 0, dp(14), dp(10) + inset)
        }
        view.layoutParams = lp
    }

    /** Floating and Island float over the content (it scrolls under them); the Line style has its own strip. */
    val overlaysContent: Boolean get() = !isLine

    /** Height the bar takes from the bottom of the content area. */
    fun takenHeight(): Int {
        val h = if (view.height > 0) view.height else if (isLine) dp(58) + systemInset else dp(66)
        return when {
            isLine -> h
            isIsland -> h + dp(12) + systemInset + dp(6)
            else -> h + dp(10) + systemInset + dp(6)
        }
    }

    /** The Menu item, where the radial menu opens from. */
    fun menuItem(): View? = view.findViewWithTag(-1)

    /** Rebuild the items (the media stack was switched on or off). */
    fun rebuild() {
        view.removeAllViews()
        populate()
        updateSelection()
    }

    /** The radial menu opened or closed: the menu icon morphs to an X and back. */
    fun setMenuOpen(open: Boolean) {
        menuIcon?.animateTo(open)
    }

    /**
     * Navigation, ordered by what you do: control the server (Home), find titles (Discover), follow the downloads,
     * configure (Settings); the Menu item opens the radial menu with Media, the service screens and Activity.
     */
    private fun populate() {
        addTab(-1, R.drawable.ic_menu, "Menu")
        addTab(0, R.drawable.ic_home, "Home")
        val stack = host.isMediaStackEnabled()
        if (stack) {
            addTab(RadialMenu.TAB_DISCOVER, R.drawable.ic_discover, "Discover")
            addTab(RadialMenu.TAB_DOWNLOADS, R.drawable.ic_downloads, "Downloads")
        }
        // Activity lives in the menu so the bar keeps five destinations.
        if (!stack) addTab(2, R.drawable.ic_activity, "Activity")
        addTab(3, R.drawable.ic_settings, "Settings")
    }

    private fun addTab(index: Int, iconRes: Int, label: String) {
        val tab = LinearLayout(act)
        tab.orientation = LinearLayout.VERTICAL
        tab.gravity = Gravity.CENTER
        tab.tag = index
        tab.isClickable = true
        tab.isFocusable = true
        val name = I18n.tr(label)
        tab.contentDescription = name
        androidx.core.view.ViewCompat.setTooltipText(tab, name)
        tab.minimumHeight = dp(if (isLine) 54 else 48)
        tab.background = RippleDrawable(
            ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.accent(), 0x30)), null,
            UiKit.shape(act, -0x1, 0, UiKit.R_PILL))
        tab.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            when {
                index == -1 -> host.toggleDrawer()
                host.activeTab() == index -> host.reselected(index)
                else -> host.switchTo(index)
            }
        }

        if (isLine) {
            // The glowing mark above the open screen's icon: a soft halo around a thin accent bar.
            val mark = View(act)
            mark.tag = "mark"
            mark.background = LayerDrawable(arrayOf(
                UiKit.shape(act, AppTheme.withAlpha(AppTheme.accent(), 0x38), 0, UiKit.R_PILL),
                UiKit.shape(act, AppTheme.accent(), 0, UiKit.R_PILL),
            )).apply { setLayerInset(1, dp(5), dp(2), dp(5), dp(3)) }
            mark.visibility = View.INVISIBLE
            tab.addView(mark, LinearLayout.LayoutParams(dp(30), dp(8)).apply { bottomMargin = dp(6) })
        }

        // Active indicator that holds the icon: a pill (floating), a circle (island), nothing (line).
        val pill = FrameLayout(act)
        pill.tag = "pill"
        val icon = ImageView(act)
        icon.tag = "icon"
        if (index == -1) {
            val m = MenuMorphDrawable(dp(2).toFloat(), AppTheme.textSecondary(), AppTheme.text())
            menuIcon = m
            icon.setImageDrawable(m)
        } else {
            icon.setImageResource(iconRes)
        }
        pill.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24)).apply { gravity = Gravity.CENTER })
        tab.addView(pill, if (isIsland) LinearLayout.LayoutParams(dp(46), dp(46)) else LinearLayout.LayoutParams(dp(60), dp(36)))
        if (isLine) tab.addView(View(act), LinearLayout.LayoutParams(1, dp(8)))

        val lp = if (isIsland) LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT)
        else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        view.addView(tab, lp)
    }

    fun updateSelection() {
        val active = host.activeTab()
        for (i in 0 until view.childCount) {
            val tab = view.getChildAt(i) as? LinearLayout ?: continue
            val pill = tab.findViewWithTag<View>("pill")
            val mark = tab.findViewWithTag<View>("mark")
            val icon = tab.findViewWithTag<ImageView>("icon")
            val index = (tab.tag as? Int) ?: i

            val selected = index == active || (index == -1 && host.isDrawerTab(active))
            val was = java.lang.Boolean.TRUE == tab.getTag(R.id.nav_selected_state)
            tab.setTag(R.id.nav_selected_state, selected)
            tab.isSelected = selected
            if (mark != null) {
                mark.visibility = if (selected) View.VISIBLE else View.INVISIBLE
                if (selected && !was) {
                    mark.scaleX = 0.2f
                    mark.animate().scaleX(1f).setDuration(200).start()
                }
            }
            if (pill != null && !isLine) {
                pill.background = when {
                    !selected -> null
                    isIsland -> UiKit.shape(act, AppTheme.accent(), 0, UiKit.R_PILL)
                    else -> UiKit.shape(act, AppTheme.accentContainer(), 0, 18)
                }
                // Only the item that just became selected animates; the others stay still.
                if (selected && !was) {
                    pill.scaleX = 0.6f
                    pill.scaleY = if (isIsland) 0.6f else 1f
                    pill.alpha = 0.6f
                    pill.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
                } else {
                    pill.animate().cancel()
                    pill.scaleX = 1f
                    pill.scaleY = 1f
                    pill.alpha = 1f
                }
            }
            val tint = when {
                !selected -> AppTheme.textSecondary()
                isLine -> AppTheme.accent()
                isIsland -> AppTheme.onAccent()
                else -> AppTheme.onAccentContainer()
            }
            if (index == -1) {
                menuIcon?.let { m ->
                    m.from = tint
                    m.to = tint
                    m.invalidateSelf()
                }
            } else icon?.let { Retheme.tint(it) { tint } }
        }
    }

    companion object {
        /** Tag of the screen title and of the unread badge, so the activity can update them. */
        const val TAG_TITLE = "header_title"
        const val TAG_BADGE = "header_badge"
        const val TAG_ACTIONS = "header_actions"
        const val TAG_DIVIDER = "header_divider"

        /** Puts [actions] in the header's button slot (an empty list hides the slot and its divider). */
        @JvmStatic
        fun setActions(header: View?, act: Activity, actions: List<HeaderAction>) {
            val row = header?.findViewWithTag<LinearLayout>(TAG_ACTIONS) ?: return
            val divider = header.findViewWithTag<View>(TAG_DIVIDER)
            val size = UiKit.dp(act, 48f)
            row.removeAllViews()
            for (a in actions) {
                if (a.caption != null) {
                    fun dp(v: Int) = UiKit.dp(act, v.toFloat())
                    val button = UiKit.icon(act, a.icon, a.caption, true, AppTheme.bg(),
                        AppTheme.text(), AppTheme.accent(), false) { a.onClick.run() }
                    button.setLabel(I18n.tr(a.label))
                    button.textSize = 13f
                    button.background = InsetDrawable(button.background, 0, dp(7), 0, dp(7))
                    button.setPadding(dp(10), 0, dp(10), 0)
                    row.addView(button, LinearLayout.LayoutParams(-2, dp(48)).apply {
                        marginEnd = dp(4)
                    })
                    continue
                }
                val b = ImageView(act)
                b.setImageResource(a.icon)
                Retheme.tint(b) { AppTheme.text() }
                b.scaleType = ImageView.ScaleType.CENTER
                b.contentDescription = I18n.tr(a.label)
                b.isClickable = true
                b.isFocusable = true
                b.background = UiKit.rowRipple(act)
                b.setOnClickListener { a.onClick.run() }
                row.addView(b, LinearLayout.LayoutParams(size, size))
            }
            divider?.setBackgroundColor(AppTheme.outlineStrong())
            divider?.visibility = if (actions.isEmpty()) View.GONE else View.VISIBLE
        }

        /** The header on every screen: the screen title, its buttons and the notification bell with its unread count. The Menu is in the bottom bar only. */
        @JvmStatic
        fun buildHeader(act: Activity, onBell: Runnable): View {
            fun dp(v: Int) = UiKit.dp(act, v.toFloat())
            val outer = LinearLayout(act)
            outer.orientation = LinearLayout.VERTICAL
            outer.setBackgroundColor(AppTheme.bg())
            outer.setPadding(dp(20), dp(4), dp(20), dp(4))

            val header = LinearLayout(act)
            header.orientation = LinearLayout.HORIZONTAL
            header.gravity = Gravity.CENTER_VERTICAL
            header.minimumHeight = dp(48)

            header.addView(TextView(act).apply {
                tag = TAG_TITLE
                text = I18n.tr("Dashboard")
                textSize = 20f
                typeface = UiKit.BOLD
                setTextColor(AppTheme.text())
                setSingleLine(true)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            // The current screen's buttons (refresh, settings), a small divider, then the bell.
            header.addView(LinearLayout(act).apply {
                tag = TAG_ACTIONS
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            header.addView(View(act).apply {
                tag = TAG_DIVIDER
                visibility = View.GONE
            }, LinearLayout.LayoutParams(dp(1), dp(22)).apply { marginStart = dp(4); marginEnd = dp(4) })

            // The bell: always in the header, with the number of unread notifications.
            val bell = FrameLayout(act)
            bell.isClickable = true
            bell.isFocusable = true
            bell.contentDescription = I18n.tr("Notifications")
            bell.background = UiKit.rowRipple(act)
            bell.setOnClickListener { onBell.run() }
            val bellIcon = ImageView(act)
            bellIcon.setImageResource(R.drawable.ic_bell)
            Retheme.tint(bellIcon) { AppTheme.text() }
            bell.addView(bellIcon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            val badge = TextView(act).apply {
                tag = TAG_BADGE
                textSize = 10f
                typeface = UiKit.BOLD
                gravity = Gravity.CENTER
                setTextColor(AppTheme.onAccent())
                background = UiKit.shape(act, AppTheme.accent(), 0, UiKit.R_PILL)
                minWidth = dp(16)
                setPadding(dp(4), 0, dp(4), 0)
                visibility = View.GONE
            }
            bell.addView(badge, FrameLayout.LayoutParams(-2, dp(16), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(5)
                marginEnd = dp(3)
            })
            header.addView(bell, LinearLayout.LayoutParams(dp(44), dp(44)))
            outer.addView(header)
            return outer
        }
    }
}
