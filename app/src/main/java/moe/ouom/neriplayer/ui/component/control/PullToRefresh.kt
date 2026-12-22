package moe.ouom.neriplayer.ui.component.control

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign

private val CleanPullGap = 60.dp
private val CleanPullSpinner = 24.dp
private const val CleanPullOverscroll = 0.35f

/** How far the page has slid, in gaps: follows the finger up to one gap, then gives way slowly. */
internal fun cleanPullOffset(distanceFraction: Float): Float {
    val pull = distanceFraction.coerceAtLeast(0f)
    return if (pull <= 1f) pull else 1f + (pull - 1f) * CleanPullOverscroll
}

/**
 * Pull-to-refresh in the style of the current theme. Material floats its disc over the page.
 * Clean slides the page down and lets a ring fill in the gap it leaves, which then keeps spinning
 * until the refresh is done; the page is moved as a layer, so nothing is laid out again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    state: PullToRefreshState = rememberPullToRefreshState(),
    content: @Composable BoxScope.() -> Unit
) {
    val clean = NeriDesign.isClean
    Box(
        modifier = modifier
            .clipToBounds()
            .pullToRefresh(
                isRefreshing = isRefreshing,
                state = state,
                enabled = enabled,
                threshold = if (clean) CleanPullGap else PullToRefreshDefaults.PositionalThreshold,
                onRefresh = onRefresh
            )
    ) {
        if (clean) CleanPullRing(state, isRefreshing, Modifier.align(Alignment.TopCenter))
        Box(
            // 两种风格共用同一层，切换风格时列表不会被重新挂载
            modifier = Modifier.fillMaxSize().graphicsLayer {
                translationY = if (clean) cleanPullOffset(state.distanceFraction) * CleanPullGap.toPx() else 0f
            },
            content = content
        )
        if (!clean) {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = isRefreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanPullRing(state: PullToRefreshState, isRefreshing: Boolean, modifier: Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(CleanPullGap)
            .graphicsLayer {
                val shown = state.distanceFraction.coerceIn(0f, 1f)
                alpha = ((shown - 0.25f) / 0.5f).coerceIn(0f, 1f)
                scaleX = 0.7f + 0.3f * shown
                scaleY = scaleX
                // 跟着页面一起往下走，始终在让出来的空隙正中
                translationY = (cleanPullOffset(state.distanceFraction) - 1f) * CleanPullGap.toPx() / 2f
            },
        contentAlignment = Alignment.Center
    ) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        if (isRefreshing) {
            CircularProgressIndicator(Modifier.size(CleanPullSpinner), color = color)
        } else {
            CircularProgressIndicator(
                progress = { state.distanceFraction },
                modifier = Modifier.size(CleanPullSpinner),
                color = color
            )
        }
    }
}
