package moe.ouom.neriplayer.ui.tv.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/**
 * 焦点项停在离开头三成左右的位置，前后都能看见还有什么
 *
 * 已经到头或到尾时列表自己会停住，焦点继续往边上走
 */
internal object TvPivotSpec : BringIntoViewSpec {
    private const val Pivot = 0.32f

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        tvPivotDistance(offset, size, containerSize, Pivot)
}

internal fun tvPivotDistance(offset: Float, size: Float, containerSize: Float, pivot: Float): Float {
    val target = containerSize * pivot
    // 比剩余空间还大的项往前挪，保证整项露出来
    val start = if (size <= containerSize && containerSize - target < size) containerSize - size else target
    return offset - start
}

/** 一排横向滚动的内容；从别的排回来时，焦点回到这排上次停的地方 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvShelf(
    title: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    spacing: Dp = 10.dp,
    content: LazyListScope.() -> Unit
) = Column(modifier.fillMaxWidth().tvScrollSection()) {
    TvSectionTitle(title, Modifier.padding(start = TvMetrics.edge, end = TvMetrics.edge))
    CompositionLocalProvider(LocalBringIntoViewSpec provides TvPivotSpec) {
        LazyRow(
            state = state,
            modifier = Modifier.fillMaxWidth().focusRestorer(),
            contentPadding = PaddingValues(start = TvMetrics.edge - 6.dp, end = TvMetrics.edge, top = 8.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

@Composable
internal fun TvSectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = TvText.section,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
    maxLines = 1,
    modifier = modifier.semantics { heading() }
)

/** 快滚到底时取下一页 */
@Composable
internal fun TvLoadMoreEffect(state: LazyListState, enabled: Boolean, onLoadMore: () -> Unit) {
    val load by rememberUpdatedState(onLoadMore)
    LaunchedEffect(state, enabled) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow {
            val info = state.layoutInfo
            info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LoadMoreDistance
        }.distinctUntilChanged().filter { it }.collect { load() }
    }
}

private const val LoadMoreDistance = 8
