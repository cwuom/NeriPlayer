package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.screen.tab.library.LocalLibraryPullGate
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

/** 搜索页各个来源的列表。[results] 是搜索结果，几个来源共用；[mod] 只在正在看模组的标签时才有 */
internal class ExploreListStates(
    private val playlists: LazyGridState,
    private val youtube: LazyGridState,
    private val server: LazyListState,
    private val podcasts: LazyListState,
    private val results: LazyListState,
    private val mod: LazyListState?
) {
    /** 正在显示的那一个，顶栏跟着它收起。没有列表可滑时为空 */
    fun shown(source: SearchSource, query: String): ScrollableState? = when {
        source == SearchSource.MUSIC_SERVER -> server
        mod != null -> mod
        // 只打了空格也还是在看推荐和热门
        source == SearchSource.NETEASE_PODCAST && query.isBlank() -> podcasts
        query.isNotEmpty() -> results
        source == SearchSource.NETEASE -> playlists
        source == SearchSource.YOUTUBE_MUSIC -> youtube
        else -> null
    }

    suspend fun scrollToTop(source: SearchSource, query: String) = when (val list = shown(source, query)) {
        is LazyListState -> list.scrollToTopForReselect()
        is LazyGridState -> list.scrollToTopForReselect()
        else -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
internal fun TopAppBarState.canCollapseOver(list: ScrollableState?): Boolean =
    shouldAllowCollapsingTopAppBar(list?.canScrollForward == true, list?.canScrollBackward == true, collapsedFraction)

/** 顶栏和搜索框下面那些都展开以后，再往下拉才是刷新；拉着的时候它们也不会抢着收起来 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExplorePullArea(bar: TopAppBarState, header: ExploreCollapsingHeaderState, content: @Composable (canPull: Boolean) -> Unit) {
    val expanded by remember(bar, header) { derivedStateOf { bar.collapsedFraction <= 0.01f && header.offsetPx == 0f } }
    CompositionLocalProvider(LocalLibraryPullGate provides header.pullGate) { content(expanded) }
}
