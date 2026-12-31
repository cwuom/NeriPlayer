package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayHost
import moe.ouom.neriplayer.ui.component.playlist.selection.aboveSelectionTray
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticFloatingActionButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.playlist.LOCAL_PLAYLIST_ACTIONS_KEY
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernActionSheet
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernDockedSearchSlotHeight
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroHeader
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroHeight
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroSearchField
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernHeroSearchHeight
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernStableSearchField
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernVisualColorsProvider
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistTwoPaneBody
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistTwoPaneListTopGap
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistTwoPaneAllowed
import moe.ouom.neriplayer.ui.screen.playlist.isPlaylistTwoPaneWindow
import moe.ouom.neriplayer.ui.screen.playlist.interpolatePlaylistDp
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernDockedSearchGlassColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernSearchVisibilityProgress
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistModernHeroBackgroundColor
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistDockedSearchRevealProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistDockedSearchSlotProgress
import moe.ouom.neriplayer.ui.screen.playlist.shouldComposePlaylistSearchSlot
import moe.ouom.neriplayer.ui.screen.playlist.shouldRequestPlaylistSearchFocus
import moe.ouom.neriplayer.ui.screen.playlist.shouldShowPlaylistSearch
import moe.ouom.neriplayer.ui.screen.playlist.shouldTransferPlaylistSearchFocus
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectActions

internal data class PlaylistModernDetailHeader(
    val key: Any,
    val headerKey: String,
    val title: String,
    val coverUrl: String?,
    val subtitle: String,
    val offlineMode: Boolean,
    val hasCustomBackground: Boolean,
    val metaItems: List<PlaylistHeroMeta>? = null,
    /** 这一页是哪个歌单或专辑，模组的按钮、菜单和卡片要用 */
    val subject: ModSubject.Collection? = null
)

internal class PlaylistModernDetailSearch(
    val visible: Boolean,
    val onVisibleChange: (Boolean) -> Unit,
    val query: String,
    val onQueryChange: (String) -> Unit,
    val inputState: MutableState<TextFieldValue>,
    val focusRequester: FocusRequester,
    val autoShowKeyboard: Boolean,
    val headerFocused: Boolean,
    val onHeaderFocusChanged: (Boolean) -> Unit,
    val dockedFocused: Boolean,
    val onDockedFocusChanged: (Boolean) -> Unit,
    /** 页面一出现搜索就已经开着（从下一级返回）时传 true，不去抢焦点、弹键盘 */
    val holdFocus: Boolean = false
)

/** 歌单、专辑这类歌曲列表页共用的框架，多选时底部升起处理选中歌曲的托盘 */
@Composable
internal fun PlaylistModernDetailFrame(
    header: PlaylistModernDetailHeader,
    search: PlaylistModernDetailSearch,
    listState: LazyListState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    selectionCount: Int?,
    /** 选中的歌，按页面上的先后 */
    selectedSongs: () -> List<SongItem>,
    onExitSelection: () -> Unit,
    selectionTools: SelectionTools,
    onLocatePlaying: (() -> Unit)?,
    searchPlaceholder: String? = null,
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
    normalActions: @Composable RowScope.(Color) -> Unit = {},
    selectionActions: @Composable RowScope.() -> Unit = {},
    beforeList: @Composable ColumnScope.(Color) -> Unit = {},
    playbackActions: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
    overlays: @Composable () -> Unit = {}
) {
    val selecting = selectionCount != null
    PlaylistDetailPalette(header.coverUrl, header.offlineMode, selecting) {
        SelectionTrayHost(selecting, selectedSongs, onDone = onExitSelection, selectionTools, modifier) {
            PlaylistModernDetailFrame(
                header, search, listState, snackbarHostState, onBack, selectionCount, onExitSelection, onLocatePlaying,
                searchPlaceholder, Modifier, listModifier, normalActions, selectionActions, beforeList, playbackActions, content, overlays
            )
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PlaylistModernDetailFrame(
    header: PlaylistModernDetailHeader,
    search: PlaylistModernDetailSearch,
    listState: LazyListState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    selectionCount: Int?,
    onExitSelection: () -> Unit,
    onLocatePlaying: (() -> Unit)?,
    searchPlaceholder: String?,
    modifier: Modifier,
    listModifier: Modifier,
    normalActions: @Composable RowScope.(Color) -> Unit,
    selectionActions: @Composable RowScope.() -> Unit,
    beforeList: @Composable ColumnScope.(Color) -> Unit,
    playbackActions: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
    overlays: @Composable () -> Unit
) {
    val headerCover = header.coverUrl
    val offlineMode = header.offlineMode
    val showSearch = search.visible
    val searchQuery = search.query
    MiniPlayerRevealOnPageChange { searchQuery }
    val searchInputState = search.inputState
    val searchFocusRequester = search.focusRequester
    val autoShowKeyboard = search.autoShowKeyboard
    val headerSearchFocused = search.headerFocused
    val dockedSearchFocused = search.dockedFocused
    val selectionMode = selectionCount != null
    val searchPlaceholderText = searchPlaceholder ?: stringResource(CoreCommonR.string.search_playlist)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // 按框架实际可用尺寸判断两栏, 分屏或嵌在小容器里时自动回到单列
    BoxWithConstraints(modifier) {
        val twoPane = LocalPlaylistTwoPaneAllowed.current &&
            isPlaylistTwoPaneWindow(DpSize(maxWidth, maxHeight))
        PlaylistModernVisualColorsProvider(
            coverUrl = headerCover,
            offlineMode = offlineMode
        ) {
            val playlistChromeColor = rememberPlaylistModernHeroBackgroundColor(
                coverUrl = headerCover,
                offlineMode = offlineMode
            )
            val density = LocalDensity.current
            val searchVisible = shouldShowPlaylistSearch(
                showSearch = showSearch,
                selectionMode = selectionMode
            )
            val searchVisibilityProgress = playlistModernSearchVisibilityProgress(
                searchVisible = searchVisible,
                label = "playlist-search-visibility"
            )
            val searchSlotProgress = searchVisibilityProgress.coerceIn(0f, 1f)
            val searchVisibilityEased = FastOutSlowInEasing.transform(searchSlotProgress)
            val searchDockedRevealProgress = rememberPlaylistDockedSearchRevealProgress(
                listState = listState,
                enabled = !twoPane && (searchVisible || searchVisibilityProgress > 0f)
            )
            val searchDockedVisualProgress = FastOutSlowInEasing.transform(
                searchDockedRevealProgress
            )
            val dockedSearchProgress = resolvePlaylistDockedSearchSlotProgress(
                searchVisibilityProgress = searchSlotProgress,
                dockedRevealProgress = searchDockedRevealProgress
            )
            val searchSlotVisible = shouldComposePlaylistSearchSlot(
                searchVisible = searchVisible,
                visibilityProgress = dockedSearchProgress
            )
            val searchSlotHeight = interpolatePlaylistDp(
                start = 0.dp,
                end = PlaylistModernDockedSearchSlotHeight,
                fraction = dockedSearchProgress
            )
            val searchSlotAlpha = FastOutSlowInEasing.transform(dockedSearchProgress)
            val playlistHeroHeight = interpolatePlaylistDp(
                start = PlaylistModernHeroHeight,
                end = PlaylistModernHeroSearchHeight,
                fraction = searchVisibilityEased
            )
            val collapse = rememberPlaylistChromeCollapse(
                listState = listState,
                heroHeight = playlistHeroHeight,
                twoPane = twoPane,
                playlistColor = playlistChromeColor
            )
            val headerSearchAlpha = collapse.headerSearchAlpha(searchSlotProgress)
            val headerSearchVisible = shouldComposePlaylistSearchSlot(
                searchVisible = searchVisible,
                visibilityProgress = headerSearchAlpha
            )
            val dockedSearchGlassColor = playlistModernDockedSearchGlassColor(
                playlistColor = playlistChromeColor
            )
            val searchFieldFocusInHeader =
                headerSearchVisible && searchDockedRevealProgress < 0.5f
            val searchFieldComposed = headerSearchVisible || searchSlotVisible
            LaunchedEffect(
                showSearch,
                selectionMode,
                autoShowKeyboard,
                searchFieldComposed,
                searchFieldFocusInHeader
            ) {
                if (!searchFieldComposed || search.holdFocus) return@LaunchedEffect
                val shouldAutoFocus = shouldRequestPlaylistSearchFocus(
                    showSearch,
                    selectionMode,
                    autoShowKeyboard
                )
                val shouldTransferFocus = shouldTransferPlaylistSearchFocus(
                    showSearch = showSearch,
                    selectionMode = selectionMode,
                    searchFieldComposed = searchFieldComposed,
                    searchInputFocused = headerSearchFocused || dockedSearchFocused,
                    searchQuery = searchQuery
                )
                if (!shouldAutoFocus && !shouldTransferFocus) return@LaunchedEffect
                if (shouldAutoFocus) delay(120.milliseconds)
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            }
            Scaffold(
                contentWindowInsets = NavigationHostPageContentWindowInsets,
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                snackbarHost = {
                    NeriSnackbarHost(hostState = snackbarHostState, bottomPadding = LocalMiniPlayerHeight.current)
                },
                topBar = {
                    if (!selectionMode) {
                        TopAppBar(
                            title = {
                                Text(
                                    header.title,
                                    // 标题已在头部大字展示, 顶栏只在头部滚走后淡入, 避免同屏出现两遍
                                    modifier = Modifier.graphicsLayer {
                                        alpha = if (twoPane) 0f else collapse.visualProgress
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                HapticIconButton(onClick = onBack) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(CoreCommonR.string.action_back)
                                    )
                                }
                            },
                            actions = {
                                HapticIconButton(onClick = {
                                    val openingSearch = !showSearch
                                    if (!openingSearch) {
                                        search.onQueryChange("")
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                    }
                                    search.onVisibleChange(openingSearch)
                                }) {
                                    Icon(
                                        Icons.Filled.Search,
                                        contentDescription = stringResource(CoreCommonR.string.cd_search_songs)
                                    )
                                }

                                normalActions(collapse.topBarContentColor)
                                ModSubjectActions(header.subject)
                            },
                            modifier = Modifier.scrollToTopOnTitleBarTap {
                                listState.scrollToTopForReselect()
                            },
                            windowInsets = WindowInsets.statusBars,
                            colors = playlistDetailTopBarColors(collapse.topBarColor, collapse.topBarContentColor)
                        )
                    } else {
                        TopAppBar(
                            title = {
                                Text(
                                    pluralStringResource(
                                        AppR.plurals.common_selected_count,
                                        selectionCount,
                                        selectionCount
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                HapticIconButton(onClick = onExitSelection) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = stringResource(CoreCommonR.string.cd_exit_select)
                                    )
                                }
                            },
                            actions = {
                                selectionActions()
                            },
                            windowInsets = WindowInsets.statusBars,
                            colors = playlistDetailTopBarColors(collapse.selectionTopBarColor, collapse.selectionTopBarContentColor)
                        )
                    }
                }
            ) { padding ->
                val miniPlayerHeight = LocalMiniPlayerHeight.current
                Column(
                    Modifier
                        .padding(padding)
                        .fillMaxSize()
                ) {
                    PlaylistChromeSlot(collapse, beforeList)
                    if (searchSlotVisible) {
                        PlaylistModernVisualColorsProvider(
                            coverUrl = headerCover,
                            offlineMode = offlineMode
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(searchSlotHeight)
                                    .clipToBounds()
                                    .graphicsLayer {
                                        alpha = searchSlotAlpha
                                    }
                            ) {
                                PlaylistModernStableSearchField(
                                    query = searchQuery,
                                    onQueryChange = search.onQueryChange,
                                    placeholder = searchPlaceholderText,
                                    inputState = searchInputState,
                                    onFocusChanged = search.onDockedFocusChanged,
                                    focusRequester = if (searchFieldFocusInHeader) {
                                        null
                                    } else {
                                        searchFocusRequester
                                    },
                                    dockedProgress = searchDockedVisualProgress,
                                    glassColor = dockedSearchGlassColor,
                                    modifier = Modifier.graphicsLayer {
                                        translationY = with(density) {
                                            ((1f - searchSlotAlpha) * -8.dp.toPx())
                                        }
                                    }
                                )
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        key(header.key) {
                            PlaylistModernVisualColorsProvider(
                                coverUrl = headerCover,
                                offlineMode = offlineMode
                            ) {
                                val heroBlock: @Composable () -> Unit = {
                                    PlaylistModernHeroHeader(
                                        displayName = header.title,
                                        coverUrl = headerCover,
                                        subtitle = header.subtitle,
                                        offlineMode = offlineMode,
                                        height = playlistHeroHeight,
                                        metaItems = header.metaItems,
                                        actionsRevealProgress = searchVisibilityEased,
                                        actions = if (headerSearchVisible) {
                                            {
                                                Box(
                                                    modifier = Modifier.graphicsLayer {
                                                        alpha = headerSearchAlpha
                                                    }
                                                ) {
                                                    PlaylistModernHeroSearchField(
                                                        query = searchQuery,
                                                        onQueryChange = search.onQueryChange,
                                                        placeholder = searchPlaceholderText,
                                                        inputState = searchInputState,
                                                        onFocusChanged = {
                                                            search.onHeaderFocusChanged(it)
                                                        },
                                                        focusRequester = if (searchFieldFocusInHeader) {
                                                            searchFocusRequester
                                                        } else {
                                                            null
                                                        }
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        }
                                    )
                                }
                                val actionsBlock: @Composable () -> Unit = {
                                    PlaylistModernActionSheet(
                                        coverUrl = headerCover,
                                        offlineMode = offlineMode, subject = header.subject,
                                        hasCustomBackground = header.hasCustomBackground
                                    ) {
                                        playbackActions()
                                    }
                                }
                                PlaylistTwoPaneBody(
                                    twoPane = twoPane,
                                    modifier = Modifier.fillMaxSize(),
                                    pane = {
                                        heroBlock()
                                        actionsBlock()
                                    }
                                ) {
                                    LazyColumn(
                                        state = listState,
                                        contentPadding = PaddingValues(bottom = 24.dp + miniPlayerHeight).aboveSelectionTray(listState),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .then(listModifier)
                                    ) {
                                        // 两栏时头部和操作区搬进侧栏, 这里留空位保住索引, 定位和恢复滚动仍按固定偏移计算
                                        item(
                                            key = header.headerKey,
                                            contentType = "playlist_header"
                                        ) {
                                            if (twoPane) PlaylistTwoPaneListTopGap() else heroBlock()
                                        }

                                        item(
                                            key = LOCAL_PLAYLIST_ACTIONS_KEY,
                                            contentType = "playlist_actions"
                                        ) {
                                            if (!twoPane) actionsBlock()
                                        }

                                        content()
                                    }
                                }
                            }
                        }
                        // 多选时行尾留给拖动手柄，定位按钮即使抬到托盘上方也会挡住它
                        if (!selectionMode && onLocatePlaying != null) {
                            HapticFloatingActionButton(
                                onClick = onLocatePlaying,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(bottom = 16.dp + miniPlayerHeight, end = 16.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.PlaylistPlay,
                                    contentDescription = stringResource(CoreCommonR.string.cd_locate_playing)
                                )
                            }
                        }
                    }
                }

                overlays()
            }
        }
    }
}

/** 顶栏颜色只在这个插槽内读取，折叠时下面的列表不必重组 */
@Composable
private fun ColumnScope.PlaylistChromeSlot(
    collapse: PlaylistChromeCollapse,
    content: @Composable ColumnScope.(Color) -> Unit
) {
    content(collapse.topBarColor)
}
