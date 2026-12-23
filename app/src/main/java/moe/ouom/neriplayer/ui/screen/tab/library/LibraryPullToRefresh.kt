package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import moe.ouom.neriplayer.ui.component.control.PullToRefreshBox

/**
 * Set while a pull is in progress. The collapsing top bar sits outside the refresh gesture in
 * the nested-scroll chain, so it must step aside or it would swallow the upward drag that
 * pushes the indicator back and cancels the refresh.
 */
@Stable
internal class LibraryPullGate {
    var pulling by mutableStateOf(false)
}

internal val LocalLibraryPullGate = staticCompositionLocalOf<LibraryPullGate?> { null }

/**
 * Pull-to-refresh for remote library pages, replacing the old toolbar refresh button.
 * [enabled] only gates the gesture, so toggling it never remounts the list underneath.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryPullToRefresh(
    refreshing: Boolean,
    enabled: Boolean,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit
) {
    val state = rememberPullToRefreshState()
    val gate = LocalLibraryPullGate.current
    val latestRefreshing by rememberUpdatedState(refreshing)
    LaunchedEffect(state, gate) {
        snapshotFlow { state.distanceFraction > 0f && !latestRefreshing }.collect { gate?.pulling = it }
    }
    DisposableEffect(gate) {
        onDispose { gate?.pulling = false }
    }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
        enabled = enabled,
        state = state
    ) {
        content()
    }
}
