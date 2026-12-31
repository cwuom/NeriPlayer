package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.podcast.HomePodcastListScreen
import moe.ouom.neriplayer.ui.screen.podcast.LocalPodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.PodcastDetailScreen
import moe.ouom.neriplayer.ui.screen.podcast.PodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.recordPodcastOpen

/** 首页本身，里面的播客点了交给 [open] */
@Composable
internal fun HomePodcastEntries(modifier: Modifier, open: (HomeSelectedItem) -> Unit, content: @Composable () -> Unit) =
    CompositionLocalProvider(
        LocalPodcastOpener provides PodcastOpener(
            open = { recordPodcastOpen(it); open(HomeSelectedItem.Podcast(it)) },
            openList = { open(HomeSelectedItem.PodcastSection(it)) }
        )
    ) {
        Box(modifier.fillMaxSize()) { content() }
    }

/** 从首页打开的播客页面：完整列表或分区，和一档播客的详情 */
@Composable
internal fun HomePodcastScene(
    page: HomeSelectedItem,
    runtimeState: HomeHostRuntimeState,
    onBack: () -> Unit,
    open: (HomeSelectedItem) -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    when (page) {
        is HomeSelectedItem.PodcastSection -> HomePodcastListScreen(
            source = page.source,
            onBack = onBack,
            onOpen = { recordPodcastOpen(it); open(HomeSelectedItem.Podcast(it, page.source)) },
            gridState = runtimeState.podcastSectionGridStates.getOrPut(page.source.key) { LazyGridState() },
            offlineMode = offlineMode
        )
        is HomeSelectedItem.Podcast -> PodcastDetailScreen(page.radio, onBack, onSongClick, offlineMode)
        else -> Unit
    }
}
