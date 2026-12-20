package com.medram.aurelserver.ui.shell

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ScrollView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import java.util.WeakHashMap

/**
 * Floating / Island bars sit over the content, so screens scroll under them (the strip around the bar is clear).
 * Scrolling lists get this much extra bottom space so the last item can still be lifted above the bar.
 */
object NavReserve {
    /** Px the floating bar covers at the bottom (0 for the Line style, which has its own strip). */
    var px by mutableIntStateOf(0)

    @Composable
    fun dp(): Dp = with(LocalDensity.current) { px.toDp() }

    /** Tag of a view pinned to the bottom of its screen (Home's start / stop dock): it is lifted above the bar. */
    const val DOCK_TAG = "nav_dock"

    private val applied = WeakHashMap<View, IntArray>() // [original bottom padding, applied bottom padding]

    /** Adds [reserve] px of bottom padding to every vertical scroller under [root] and stops them clipping to it. */
    fun applyToViews(root: View, reserve: Int) {
        if (root.tag == DOCK_TAG) {
            val lp = root.layoutParams as? android.widget.FrameLayout.LayoutParams
            if (lp != null && lp.bottomMargin != reserve) { lp.bottomMargin = reserve; root.layoutParams = lp }
        }
        if (root is ViewGroup) {
            if (isVerticalScroller(root)) pad(root, reserve)
            if (root.javaClass.name.endsWith("ComposeView")) return
            for (i in 0 until root.childCount) applyToViews(root.getChildAt(i), reserve)
        }
    }

    private fun isVerticalScroller(v: ViewGroup): Boolean =
        v is ScrollView || v is AbsListView || v.javaClass.name.let {
            it == "androidx.core.widget.NestedScrollView" || it == "androidx.recyclerview.widget.RecyclerView"
        }

    private fun pad(v: ViewGroup, reserve: Int) {
        var rec = applied[v]
        val bottom = v.paddingBottom
        if (rec == null || rec[1] != bottom) { rec = intArrayOf(bottom, bottom); applied[v] = rec }
        val want = rec[0] + reserve
        if (want == bottom && v.clipToPadding == (reserve == 0)) return
        v.clipToPadding = reserve == 0
        v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, want)
        rec[1] = want
    }
}
