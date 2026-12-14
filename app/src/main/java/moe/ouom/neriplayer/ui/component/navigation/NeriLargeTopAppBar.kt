package moe.ouom.neriplayer.ui.component.navigation

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.util.platform.isCarUiMode

private val ShortCarWindowHeight = 400.dp
private val CarTitleRowHeight = 48.dp

@Composable
internal fun useCompactCarHeader(): Boolean =
    isCarUiMode(LocalConfiguration.current.uiMode) && with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp() <= ShortCarWindowHeight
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
    // 矮车机上两行标题各留一个触控区，避免搜索框和列表被迷你播放器挡住
    val compactCar = useCompactCarHeader()
    if (compactCar) {
        val state = scrollBehavior.state
        val density = LocalDensity.current
        val normalRange = TopAppBarDefaults.LargeAppBarExpandedHeight - TopAppBarDefaults.LargeAppBarCollapsedHeight
        // 列表状态会跨窗口复用，旧偏移超过新标题行高度时，首次下拉会被吞掉
        DisposableEffect(state, density) {
            state.resizeCollapseRange(with(density) { CarTitleRowHeight.roundToPx() })
            onDispose { state.resizeCollapseRange(with(density) { normalRange.roundToPx() }) }
        }
    }
    LargeTopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        windowInsets = windowInsets,
        collapsedHeight = if (compactCar) CarTitleRowHeight else TopAppBarDefaults.LargeAppBarCollapsedHeight,
        expandedHeight = if (compactCar) CarTitleRowHeight * 2 else TopAppBarDefaults.LargeAppBarExpandedHeight,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
private fun TopAppBarState.resizeCollapseRange(heightPx: Int) {
    val fraction = collapsedFraction.coerceIn(0f, 1f)
    heightOffsetLimit = -heightPx.toFloat()
    heightOffset = heightOffsetLimit * fraction
}
