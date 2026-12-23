package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Header block that scrolls away with the result lists: it collapses before the list moves on
 * the way up, and only comes back once the list has returned to its top, so the header and the
 * list read as one continuous page with no snapping.
 */
private val MinimumListHeight = 56.dp
private val DraggedHeaderHeight = 48.dp

@Stable
internal class ExploreCollapsingHeaderState {
    private var measuredHeightPx by mutableIntStateOf(0)
    var heightPx: Int
        get() = measuredHeightPx
        internal set(value) {
            measuredHeightPx = value
            offsetPx = offsetPx.coerceIn(-value.toFloat(), 0f)
        }
    var offsetPx by mutableFloatStateOf(0f)
        private set

    fun expand() {
        offsetPx = 0f
    }

    private fun consume(delta: Float): Float {
        val previous = offsetPx
        offsetPx = (previous + delta).coerceIn(-heightPx.toFloat(), 0f)
        return offsetPx - previous
    }

    /** 放不下、被裁掉一截时为 true，这时可以直接拖动头部看到下面的部分 */
    var clipped by mutableStateOf(false)
        internal set
    internal var keptPx by mutableIntStateOf(0)
    internal val dragState = DraggableState(::drag)

    // 没有搜索结果时列表不能滑动，所以拖到底也要留一截头部，否则就再也拉不回来
    private fun drag(delta: Float) {
        val lowest = minOf(offsetPx, (keptPx - heightPx).coerceAtMost(0).toFloat())
        offsetPx = (offsetPx + delta).coerceIn(lowest, 0f)
    }

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f) Offset(0f, consume(available.y)) else Offset.Zero

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset = if (available.y > 0f) Offset(0f, consume(available.y)) else Offset.Zero
    }
}

@Composable
internal fun rememberExploreCollapsingHeaderState(): ExploreCollapsingHeaderState =
    remember { ExploreCollapsingHeaderState() }

internal fun Modifier.exploreCollapsingHeader(state: ExploreCollapsingHeaderState): Modifier =
    clipToBounds().draggable(state.dragState, Orientation.Vertical, state.clipped).layout { measurable, constraints ->
        val placeable = measurable.measure(
            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        )
        if (state.heightPx != placeable.height) state.heightPx = placeable.height
        val offset = state.offsetPx.roundToInt().coerceIn(-placeable.height, 0)
        // 极矮的窗口放不下时只裁掉下面：报出超过上限的高度，父布局会把它居中，向上盖住搜索框
        // 头部靠列表的滑动收起，所以要给列表留一截能按住的高度，再矮就各占一半
        val limit = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - MinimumListHeight.roundToPx()).coerceAtLeast(constraints.maxHeight / 2)
        } else {
            Constraints.Infinity
        }
        val clipped = placeable.height > limit
        if (state.clipped != clipped) state.clipped = clipped
        if (clipped) state.keptPx = minOf(limit, DraggedHeaderHeight.roundToPx())
        layout(placeable.width, constraints.constrainHeight((placeable.height + offset).coerceAtMost(limit))) {
            placeable.placeRelativeWithLayer(0, offset) {
                alpha = if (placeable.height == 0) 1f else {
                    (1f + offset / (placeable.height * 0.7f)).coerceIn(0f, 1f)
                }
            }
        }
    }
