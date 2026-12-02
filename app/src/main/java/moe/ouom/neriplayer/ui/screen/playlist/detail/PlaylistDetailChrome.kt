package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroHeight
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroSearchHeight
import moe.ouom.neriplayer.ui.screen.playlist.interpolatePlaylistColor
import moe.ouom.neriplayer.ui.screen.playlist.interpolatePlaylistDp
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernCollapsedTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernSearchVisibilityProgress
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistChromeCollapseProgress
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistDockedSearchRevealProgress
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistModernHeroBackgroundColor
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistTwoPaneLayout
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistDockedSearchSlotProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistEasedProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistHeaderSearchAlpha
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSelectionTopBarColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSelectionTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSolidTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistTranslucentTopBarColor
import moe.ouom.neriplayer.ui.screen.playlist.shouldComposePlaylistSearchSlot
import moe.ouom.neriplayer.ui.screen.playlist.shouldRequestPlaylistSearchFocus
import moe.ouom.neriplayer.ui.screen.playlist.shouldShowPlaylistSearch
import moe.ouom.neriplayer.ui.screen.playlist.shouldTransferPlaylistSearchFocus
import kotlin.time.Duration.Companion.milliseconds

/** 远程歌单详情页（B 站、网易云、YouTube Music）共用的头部、顶栏和搜索框呈现参数 */
internal data class PlaylistDetailChrome(
    val searchVisibilityEased: Float,
    val heroHeight: Dp,
    val twoPane: Boolean,
    val visualProgress: Float,
    val searchDockedVisualProgress: Float,
    val dockedSearchProgress: Float,
    val headerSearchAlpha: Float,
    val headerSearchVisible: Boolean,
    val searchFieldFocusInHeader: Boolean,
    val topBarColor: Color,
    val topBarContentColor: Color,
    val selectionTopBarColor: Color,
    val selectionTopBarContentColor: Color,
    val hasCustomBackground: Boolean
)

/**
 * 按封面取色、列表折叠进度和搜索开关算出详情页的头部与顶栏状态，
 * 并在搜索框出现或在头部与吸顶位置之间切换时转移焦点
 *
 * @param searchInputFocused 协程启动时读取，返回头部或吸顶搜索框当前是否持有焦点
 * @param searchQuery 协程启动时读取的当前搜索词
 */
@Composable
internal fun rememberPlaylistDetailChrome(
    coverUrl: String?,
    offlineMode: Boolean,
    showSearch: Boolean,
    selectionMode: Boolean,
    listState: LazyListState,
    searchVisibilityLabel: String,
    searchInputFocused: () -> Boolean,
    searchQuery: () -> String,
    searchFocusRequester: FocusRequester,
    keyboardController: SoftwareKeyboardController?
): PlaylistDetailChrome {
    val playlistChromeColor = rememberPlaylistModernHeroBackgroundColor(
        coverUrl = coverUrl,
        offlineMode = offlineMode
    )
    val searchVisible = shouldShowPlaylistSearch(
        showSearch = showSearch,
        selectionMode = selectionMode
    )
    val searchVisibilityProgress = playlistModernSearchVisibilityProgress(
        searchVisible = searchVisible,
        label = searchVisibilityLabel
    )
    val searchVisibilityEased = resolvePlaylistEasedProgress(searchVisibilityProgress)
    val playlistHeroHeight = interpolatePlaylistDp(
        start = PlaylistModernHeroHeight,
        end = PlaylistModernHeroSearchHeight,
        fraction = searchVisibilityEased
    )
    // 横屏平板两栏时头部固定在侧栏, 顶栏不随列表折叠, 搜索框也留在侧栏
    val twoPane = rememberPlaylistTwoPaneLayout()
    val playlistChromeCollapseProgress = rememberPlaylistChromeCollapseProgress(
        listState = listState,
        heroHeight = playlistHeroHeight,
        twoPane = twoPane
    )
    val playlistChromeVisualProgress = resolvePlaylistEasedProgress(
        playlistChromeCollapseProgress
    )
    val dockedSearchRevealProgress = rememberPlaylistDockedSearchRevealProgress(
        listState = listState,
        enabled = !twoPane && (searchVisible || searchVisibilityProgress > 0f)
    )
    val searchDockedVisualProgress = resolvePlaylistEasedProgress(
        dockedSearchRevealProgress
    )
    val dockedSearchProgress = resolvePlaylistDockedSearchSlotProgress(
        searchVisibilityProgress = searchVisibilityProgress,
        dockedRevealProgress = dockedSearchRevealProgress
    )
    val searchSlotVisible = shouldComposePlaylistSearchSlot(
        searchVisible = searchVisible,
        visibilityProgress = dockedSearchProgress
    )
    val headerSearchAlpha = resolvePlaylistHeaderSearchAlpha(
        searchVisibilityProgress = searchVisibilityProgress,
        chromeCollapseProgress = if (twoPane) 0f else playlistChromeCollapseProgress
    )
    val headerSearchVisible = shouldComposePlaylistSearchSlot(
        searchVisible = searchVisible,
        visibilityProgress = headerSearchAlpha
    )
    val searchFieldFocusInHeader =
        headerSearchVisible && dockedSearchRevealProgress < 0.5f
    val searchFieldComposed = headerSearchVisible || searchSlotVisible
    val playlistTopBarColor = resolvePlaylistTranslucentTopBarColor(
        playlistColor = playlistChromeColor,
        collapseProgress = playlistChromeVisualProgress
    )
    val playlistTopBarContentColor = interpolatePlaylistColor(
        start = resolvePlaylistSolidTopBarContentColor(playlistChromeColor),
        end = playlistModernCollapsedTopBarContentColor(),
        fraction = playlistChromeVisualProgress
    )
    val playlistSelectionTopBarColor = resolvePlaylistSelectionTopBarColor(
        playlistColor = playlistChromeColor,
        collapseProgress = playlistChromeCollapseProgress
    )
    val playlistSelectionTopBarContentColor = resolvePlaylistSelectionTopBarContentColor(
        playlistColor = playlistChromeColor,
        collapsedContentColor = playlistModernCollapsedTopBarContentColor(),
        collapseProgress = playlistChromeCollapseProgress
    )
    val autoShowKeyboard by AppContainer.settingsRepo.autoShowKeyboardFlow.collectAsState(
        initial = false
    )
    val backgroundImageUri by AppContainer.settingsRepo.backgroundImageUriFlow.collectAsState(
        initial = null
    )
    val hasCustomBackground = backgroundImageUri != null
    LaunchedEffect(
        showSearch,
        selectionMode,
        searchFieldComposed,
        autoShowKeyboard,
        searchFieldFocusInHeader
    ) {
        if (!searchFieldComposed) return@LaunchedEffect
        val shouldAutoFocus = shouldRequestPlaylistSearchFocus(
            showSearch,
            selectionMode,
            autoShowKeyboard
        )
        val shouldTransferFocus = shouldTransferPlaylistSearchFocus(
            showSearch = showSearch,
            selectionMode = selectionMode,
            searchFieldComposed = searchFieldComposed,
            searchInputFocused = searchInputFocused(),
            searchQuery = searchQuery()
        )
        if (!shouldAutoFocus && !shouldTransferFocus) return@LaunchedEffect
        if (shouldAutoFocus) delay(120.milliseconds)
        searchFocusRequester.requestFocus()
        keyboardController?.show()
    }
    return PlaylistDetailChrome(
        searchVisibilityEased = searchVisibilityEased,
        heroHeight = playlistHeroHeight,
        twoPane = twoPane,
        visualProgress = playlistChromeVisualProgress,
        searchDockedVisualProgress = searchDockedVisualProgress,
        dockedSearchProgress = dockedSearchProgress,
        headerSearchAlpha = headerSearchAlpha,
        headerSearchVisible = headerSearchVisible,
        searchFieldFocusInHeader = searchFieldFocusInHeader,
        topBarColor = playlistTopBarColor,
        topBarContentColor = playlistTopBarContentColor,
        selectionTopBarColor = playlistSelectionTopBarColor,
        selectionTopBarContentColor = playlistSelectionTopBarContentColor,
        hasCustomBackground = hasCustomBackground
    )
}

/** 顶栏滚动前后同色，标题、导航和操作图标共用一种内容色 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun playlistDetailTopBarColors(
    containerColor: Color,
    contentColor: Color
): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = containerColor,
    scrolledContainerColor = containerColor,
    titleContentColor = contentColor,
    navigationIconContentColor = contentColor,
    actionIconContentColor = contentColor
)
