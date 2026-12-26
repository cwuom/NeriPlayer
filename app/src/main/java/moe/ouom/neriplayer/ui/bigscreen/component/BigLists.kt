package moe.ouom.neriplayer.ui.bigscreen.component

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 焦点项停在离开头三成左右的位置，前后都能看见还有什么
 *
 * 已经到头或到尾时列表自己会停住，焦点继续往边上走
 */
internal object BigPivotSpec : BringIntoViewSpec {
    private const val Pivot = 0.32f

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        bigPivotDistance(offset, size, containerSize, Pivot)
}

internal fun bigPivotDistance(offset: Float, size: Float, containerSize: Float, pivot: Float): Float {
    val target = containerSize * pivot
    // 比剩余空间还大的项往前挪，保证整项露出来
    val start = if (size <= containerSize && containerSize - target < size) containerSize - size else target
    return offset - start
}

/** 一排横向滚动的内容；从别的排回来时，焦点回到这排上次停的地方 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BigShelf(
    title: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    spacing: Dp = 10.dp,
    content: LazyListScope.() -> Unit
) = Column(modifier.fillMaxWidth().bigScrollSection()) {
    BigSectionTitle(title, Modifier.padding(start = BigMetrics.edge, end = BigMetrics.edge))
    CompositionLocalProvider(LocalBringIntoViewSpec provides BigPivotSpec) {
        LazyRow(
            state = state,
            modifier = Modifier.fillMaxWidth().focusRestorer(),
            contentPadding = PaddingValues(start = BigMetrics.edge - 6.dp, end = BigMetrics.edge, top = 8.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

@Composable
internal fun BigSectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = BigText.section,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
    maxLines = 1,
    modifier = modifier.semantics { heading() }
)
