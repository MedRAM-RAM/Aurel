package com.jellyarr.app.ui.shell

import com.jellyarr.app.Retheme
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.jellyarr.app.AppTheme
import com.jellyarr.app.I18n
import com.jellyarr.app.UiKit
import com.jellyarr.app.ui.Widgets
import com.termux.R

/** The floating bottom bar (Menu, Home, Discover, Downloads, Settings) and the screen header with the bell above the content. */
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

    fun build(): LinearLayout {
        val nav = LinearLayout(act)
        view = nav
        nav.orientation = LinearLayout.HORIZONTAL
        nav.gravity = Gravity.CENTER_VERTICAL
        // Rounded (not fully pill-shaped) floating bar: reads as one surface on every width and keeps the
        // selected-item pill visually inside it.
        nav.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), 26)
        nav.setPadding(dp(6), dp(6), dp(6), dp(6))
        nav.elevation = dp(8).toFloat()
        nav.clipToOutline = true
        nav.outlineProvider = ViewOutlineProvider.BACKGROUND
        nav.minimumHeight = dp(64)
        populate()
        return nav
    }

    /** Rebuild the items (the media stack was switched on or off). */
    fun rebuild() {
        view.removeAllViews()
        populate()
        updateSelection()
    }

    /**
     * Navigation, ordered by what you do: control the server (Home), find titles (Discover), follow the downloads,
     * configure (Settings); the Menu item opens the drawer with Media, the service screens and Activity.
     */
    private fun populate() {
        addTab(-1, R.drawable.ic_menu, "Menu")
        addTab(0, R.drawable.ic_home, "Home")
        val stack = host.isMediaStackEnabled()
        if (stack) {
            addTab(SideDrawer.TAB_DISCOVER, R.drawable.ic_discover, "Discover")
            addTab(SideDrawer.TAB_DOWNLOADS, R.drawable.ic_downloads, "Downloads")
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
        tab.contentDescription = I18n.tr(label)
        tab.setPadding(0, dp(4), 0, dp(4))
        tab.minimumHeight = dp(52)
        tab.background = RippleDrawable(
            ColorStateList.valueOf(AppTheme.withAlpha(AppTheme.accent(), 0x30)), null,
            UiKit.shape(act, -0x1, 0, 20))
        tab.setOnClickListener {
            when {
                index == -1 -> host.toggleDrawer()
                host.activeTab() == index -> host.reselected(index)
                else -> host.switchTo(index)
            }
        }

        // Active indicator ("pill") that holds the icon.
        val pill = FrameLayout(act)
        pill.tag = "pill"
        val icon = ImageView(act)
        icon.tag = "icon"
        icon.setImageResource(iconRes)
        pill.addView(icon, FrameLayout.LayoutParams(dp(22), dp(22)).apply { gravity = Gravity.CENTER })
        tab.addView(pill, LinearLayout.LayoutParams(dp(52), dp(30)))

        val lbl = TextView(act)
        lbl.tag = "label"
        lbl.text = label
        lbl.textSize = 11f
        lbl.gravity = Gravity.CENTER
        lbl.setSingleLine(true)
        lbl.ellipsize = TextUtils.TruncateAt.END
        lbl.includeFontPadding = false
        lbl.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        tab.addView(lbl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        view.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun updateSelection() {
        val active = host.activeTab()
        for (i in 0 until view.childCount) {
            val tab = view.getChildAt(i) as? LinearLayout ?: continue
            val pill = tab.findViewWithTag<View>("pill")
            val icon = tab.findViewWithTag<ImageView>("icon")
            val label = tab.findViewWithTag<TextView>("label")
            val index = (tab.tag as? Int) ?: i

            val selected = index == active || (index == -1 && host.isDrawerTab(active))
            val was = java.lang.Boolean.TRUE == tab.getTag(R.id.nav_selected_state)
            tab.setTag(R.id.nav_selected_state, selected)
            tab.isSelected = selected
            if (pill != null) {
                pill.background = if (selected) Widgets.rounded(act, AppTheme.accentContainer(), dp(15)) else null
                // Only the item that just became selected animates; the others stay still.
                if (selected && !was) {
                    pill.scaleX = 0.6f
                    pill.alpha = 0.6f
                    pill.animate().scaleX(1f).alpha(1f).setDuration(180).start()
                } else {
                    pill.animate().cancel()
                    pill.scaleX = 1f
                    pill.alpha = 1f
                }
            }
            icon?.let { Retheme.tint(it) { if (selected) AppTheme.onAccentContainer() else AppTheme.textSecondary() } }
            label?.let {
                it.setTextColor(if (selected) AppTheme.text() else AppTheme.textMuted())
                it.typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }

    companion object {
        /** Tag of the screen title and of the unread badge, so the activity can update them. */
        const val TAG_TITLE = "header_title"
        const val TAG_BADGE = "header_badge"

        /** The header on every screen: menu button, screen title and the notification bell with its unread count. */
        @JvmStatic
        fun buildHeader(act: Activity, onMenu: Runnable, onBell: Runnable): View {
            fun dp(v: Int) = UiKit.dp(act, v.toFloat())
            val outer = LinearLayout(act)
            outer.orientation = LinearLayout.VERTICAL
            outer.setBackgroundColor(AppTheme.bg())
            outer.setPadding(dp(8), dp(4), dp(20), dp(4))

            val header = LinearLayout(act)
            header.orientation = LinearLayout.HORIZONTAL
            header.gravity = Gravity.CENTER_VERTICAL
            header.setPadding(0, dp(2), 0, dp(2))

            val logo = ImageView(act)
            logo.setImageResource(R.drawable.ic_menu)
            Retheme.tint(logo) { AppTheme.text() }
            logo.scaleType = ImageView.ScaleType.CENTER
            logo.contentDescription = I18n.tr("Menu")
            logo.isClickable = true
            logo.isFocusable = true
            logo.background = UiKit.rowRipple(act)
            logo.setOnClickListener { onMenu.run() }
            header.addView(logo, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(6) })

            header.addView(TextView(act).apply {
                tag = TAG_TITLE
                text = I18n.tr("Dashboard")
                textSize = 20f
                typeface = UiKit.BOLD
                setTextColor(AppTheme.text())
                setSingleLine(true)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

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
