package moe.ouom.neriplayer.ui.component.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import moe.ouom.neriplayer.util.platform.isCarUiMode
import moe.ouom.neriplayer.util.platform.rememberLayoutUiMode

private val ShortCarWindowHeight = 400.dp
private val ShortWindowHeight = 480.dp
private val CompactTitleRowHeight = 48.dp

/** 横屏手机、分屏和矮车机上，大标题栏会占去近一半高度 */
@Composable
internal fun useCompactHeader(): Boolean {
    val shortHeight = if (isCarUiMode(rememberLayoutUiMode())) ShortCarWindowHeight else ShortWindowHeight
    return with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() <= shortHeight }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NeriLargeTopAppBar(
    title: @Composable () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets
) {
    // 矮窗口里两行标题各留一个触控区，避免搜索框和列表被迷你播放器挡住
    val compact = useCompactHeader()
    val collapsedHeight = if (compact) CompactTitleRowHeight else TopAppBarDefaults.LargeAppBarCollapsedHeight
    val expandedHeight = if (compact) CompactTitleRowHeight * 2 else TopAppBarDefaults.LargeAppBarExpandedHeight
    LargeTopAppBar(
        title = {
            if (isExpandedTitleSlot()) {
                Box(
                    Modifier
                        .keepCollapsedFraction(scrollBehavior.state, expandedHeight - collapsedHeight)
                        .focusProperties { if (scrollBehavior.state.showsCollapsedTitle()) canFocus = false }
                ) { title() }
            } else {
                Box(Modifier.focusProperties { if (!scrollBehavior.state.showsCollapsedTitle()) canFocus = false }) { title() }
            }
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        windowInsets = windowInsets,
        collapsedHeight = collapsedHeight,
        expandedHeight = expandedHeight,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
    )
}

/** 两个槽位的标题一直都在，看不见的那个不能接住遥控器或键盘的焦点 */
@OptIn(ExperimentalMaterial3Api::class)
private fun TopAppBarState.showsCollapsedTitle(): Boolean = collapsedFraction >= 0.5f

/** 大标题栏会把同一个标题放进展开和收起两个槽位，展开槽用的是更大的字号 */
@Composable
internal fun isExpandedTitleSlot(): Boolean = LocalTextStyle.current.fontSize.value > 24f

/**
 * 列表状态会跨窗口复用，标题行高度变化后要按原折叠比例换算偏移，否则收起的标题会重新露出，或者首次下拉被吞掉
 *
 * 大字号或多行标题会撑高标题行，所以以实测高度为准。标题先于标题行读取偏移完成测量，在这里换算当帧就能生效
 */
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.keepCollapsedFraction(state: TopAppBarState, minRowHeight: Dp): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val rowHeight = maxOf(minRowHeight.roundToPx(), placeable.height)
        // 这里订阅偏移会让标题在滚动时逐帧重新测量
        Snapshot.withoutReadObservation { state.resizeCollapseRange(rowHeight) }
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

@OptIn(ExperimentalMaterial3Api::class)
private fun TopAppBarState.resizeCollapseRange(heightPx: Int) {
    // Material 用取整后的高度反推范围，会有不到一像素的误差
    if (abs(heightOffsetLimit + heightPx) < 1f) return
    val fraction = collapsedFraction.coerceIn(0f, 1f)
    heightOffsetLimit = -heightPx.toFloat()
    heightOffset = heightOffsetLimit * fraction
}
