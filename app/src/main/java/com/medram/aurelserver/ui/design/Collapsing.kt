package com.medram.aurelserver.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt

/**
 * A bar (search field, filters) that slides away while the list below scrolls down and comes back as soon as the
 * list scrolls up. Put [Modifier.nestedScroll] of [connection] on a parent of the list and [collapsing] on the bar.
 */
class CollapseState {
    /** Full height of the bar, measured on layout. */
    var height by mutableFloatStateOf(0f)

    /** 0 = shown, -height = hidden. */
    var offset by mutableFloatStateOf(0f)

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (height > 0f) offset = (offset + available.y).coerceIn(-height, 0f)
            return Offset.Zero
        }
    }

    /** Shows the bar again (a new search, a screen that was left). */
    fun show() { offset = 0f }
}

@Composable
fun rememberCollapseState(): CollapseState = remember { CollapseState() }

/** The bar takes only the space left after [CollapseState.offset], and slides under the edge above it. */
fun Modifier.collapsing(state: CollapseState): Modifier = this
    .clipToBounds()
    .layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        state.height = p.height.toFloat()
        val h = (p.height + state.offset).roundToInt().coerceAtLeast(0)
        layout(p.width, h) { p.placeRelative(0, state.offset.roundToInt()) }
    }

/** Parent of the list and the collapsing bar. */
fun Modifier.collapseHost(state: CollapseState): Modifier = nestedScroll(state.connection)
