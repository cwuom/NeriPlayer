package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.TextFieldValue
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroHeight
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistModernHeroBackgroundColor
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistTwoPaneLayout
import moe.ouom.neriplayer.ui.screen.playlist.shouldShowPlaylistSearch

/** 远程歌单详情页（B 站、网易云、YouTube Music）共用的头部、顶栏和搜索框呈现参数 */
@Stable
internal data class PlaylistDetailChrome(
    val twoPane: Boolean,
    private val collapse: PlaylistChromeCollapse,
    private val search: PlaylistSearchReveal,
    val headerSearchVisible: Boolean,
    val hasCustomBackground: Boolean
) {
    val visualProgress: Float get() = collapse.visualProgress
    val topBarColor: Color get() = collapse.topBarColor
    val topBarContentColor: Color get() = collapse.topBarContentColor
    val selectionTopBarColor: Color get() = collapse.selectionTopBarColor
    val selectionTopBarContentColor: Color get() = collapse.selectionTopBarContentColor
    val searchVisibility: Float get() = search.visibility
    val searchDockedVisualProgress: Float get() = search.dockedVisualProgress
    val dockedSearchProgress: Float get() = search.dockedSlotProgress
    val holdDockedSearch: Boolean get() = search.holdDocked
    val headerSearchAlpha: Float get() = collapse.headerSearchAlpha(search.visibility)
    val searchFieldFocusInHeader: Boolean get() = search.focusInHeader
}

/**
 * 按封面取色、列表折叠进度和搜索开关算出详情页的头部与顶栏状态，
 * 并照管搜索框的焦点和键盘
 *
 * @param searchInputFocused 头部或吸顶搜索框当前是否持有焦点
 * @param onCloseSearch 没有输入内容的搜索框被滚走，页面应当收起搜索
 */
@Composable
internal fun rememberPlaylistDetailChrome(
    coverUrl: String?,
    offlineMode: Boolean,
    showSearch: Boolean,
    selectionMode: Boolean,
    listState: LazyListState,
    searchInput: State<TextFieldValue>,
    searchInputFocused: () -> Boolean,
    searchFocusRequester: FocusRequester,
    onCloseSearch: () -> Unit
): PlaylistDetailChrome {
    val searchVisible = shouldShowPlaylistSearch(showSearch = showSearch, selectionMode = selectionMode)
    // 横屏平板两栏时头部固定在侧栏, 顶栏不随列表折叠, 搜索框也留在侧栏
    val twoPane = rememberPlaylistTwoPaneLayout()
    val collapse = rememberPlaylistChromeCollapse(
        listState = listState,
        heroHeight = PlaylistModernHeroHeight,
        twoPane = twoPane,
        playlistColor = rememberPlaylistModernHeroBackgroundColor(coverUrl = coverUrl, offlineMode = offlineMode)
    )
    val search = rememberPlaylistSearchReveal(listState, searchVisible, searchInput, twoPane)
    val autoShowKeyboard by AppContainer.settingsRepo.autoShowKeyboardFlow.collectAsState(
        initial = false
    )
    val backgroundImageUri by AppContainer.settingsRepo.backgroundImageUriFlow.collectAsState(
        initial = null
    )
    PlaylistSearchFocusEffects(
        reveal = search,
        showSearch = showSearch,
        selectionMode = selectionMode,
        autoShowKeyboard = autoShowKeyboard,
        inputFocused = searchInputFocused,
        focusRequester = searchFocusRequester,
        onClose = onCloseSearch
    )
    return PlaylistDetailChrome(
        twoPane = twoPane,
        collapse = collapse,
        search = search,
        headerSearchVisible = searchVisible || search.composed,
        hasCustomBackground = backgroundImageUri != null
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
