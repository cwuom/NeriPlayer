package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.local.LocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.local.LocalLocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.mod.source.LocalModPlaylistOpener
import moe.ouom.neriplayer.ui.screen.podcast.LocalPodcastOpener
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LocalLyricPlaceOpener
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.after
import moe.ouom.neriplayer.ui.screen.tab.library.roaming.LocalRoamingMixOpener

/**
 * 媒体库的分页。点开条目前先停在它那一页：平台和收藏页共用回调，宿主按选中的标签分辨来源，返回时也回到这一页。
 * 走回调的入口自己调用 [content] 给的 `stay`；本地的专辑、文件夹、模组的歌单、漫游的自动歌单和歌词结果所在的歌单从 CompositionLocal 打开，在这里统一加上。
 */
@Composable
internal fun LibraryPager(
    pagerState: PagerState,
    tabOrder: LibraryTabOrder,
    onTabChange: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (tab: LibraryTab, stay: () -> Unit) -> Unit
) {
    val browser = LocalLocalLibraryBrowser.current
    val openModPlaylist = LocalModPlaylistOpener.current
    val openRoamingMix = LocalRoamingMixOpener.current
    val podcasts = LocalPodcastOpener.current
    val openLyricPlace = LocalLyricPlaceOpener.current
    MiniPlayerRevealOnPageChange { pagerState.currentPage }
    HorizontalPager(pagerState, modifier.fillMaxSize()) { page ->
        val currentStay by rememberUpdatedState { tabOrder.stay(page, pagerState, onTabChange) }
        val stay = remember { { currentStay() } }
        CompositionLocalProvider(
            LocalLocalLibraryBrowser provides remember(browser) { browser?.after(stay) },
            LocalModPlaylistOpener provides remember(openModPlaylist) { openModPlaylist?.let { open -> { stay(); open(it) } } },
            LocalRoamingMixOpener provides remember(openRoamingMix) { { stay(); openRoamingMix(it) } },
            LocalPodcastOpener provides remember(podcasts) { podcasts?.after(stay) },
            LocalLyricPlaceOpener provides remember(openLyricPlace) { openLyricPlace?.after(stay) }
        ) {
            content(tabOrder.tabs[page], stay)
        }
    }
}

/** 选中 [page] 这一页，并让分页就停在这里。打开条目的退出过渡里旧页面还在，动画走完会把别的标签报上去 */
private fun LibraryTabOrder.stay(page: Int, pagerState: PagerState, onTabChange: (LibraryTab) -> Unit) {
    onTabChange(tabs[page])
    if (pagerState.isScrollInProgress) pagerState.requestScrollToPage(page)
}

private fun LocalLibraryBrowser.after(stay: () -> Unit) = LocalLibraryBrowser(
    openAlbum = { stay(); openAlbum(it) },
    openFolder = { stay(); openFolder(it) },
    openImport = { stay(); openImport() }
)
