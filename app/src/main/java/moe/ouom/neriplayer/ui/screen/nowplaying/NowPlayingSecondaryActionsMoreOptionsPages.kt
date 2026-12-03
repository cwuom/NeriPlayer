package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.data.identity.stableKey
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.bilibili.skip.resolver.resolveBiliVideoSkipTargetOptions
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTargetOption
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.SongMetadataApplyOptions
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.component.playback.SongMetadataSearchContent
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.component.playback.ListenTogetherPanel
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.BiliCcSubtitleContent
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.BiliVideoSkipIntervalsContent
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsMainContent
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.SongEncyclopediaContent
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.EditSongInfoSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LyricBehaviorSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LyricFontSizeSheet
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary

private class MoreOptionsSearchActions(
    private val viewModel: NowPlayingViewModel,
    private val song: SongItem,
    private val owner: MoreOptionsSheetOwner
) {
    val onSongSelected: (SongSearchInfo, SongMetadataApplyOptions) -> Unit = { result, options ->
        if (viewModel.onSongSelected(song, result, options = options)) owner.setMetadataApplying(true)
    }
    val onApplied: () -> Unit = { owner.dismiss() }
    val onDone: () -> Unit = { owner.open(MoreOptionsPage.MAIN) }
}

private class MoreOptionsBiliSkipActions(
    private val song: SongItem,
    private val owner: MoreOptionsSheetOwner,
    private val biliClient: BiliClient
) {
    val loadTargetOptions: suspend () -> List<BiliVideoSkipTargetOption> = {
        resolveBiliVideoSkipTargetOptions(song, biliClient)
    }
    val onTogglePlayback: () -> Unit = PlayerManager::togglePlayPauseWithoutFade
    val onSeekToPlaybackPosition: (Long) -> Unit = { PlayerManager.seekTo(it) }
    val onDismiss: () -> Unit = { owner.open(MoreOptionsPage.MAIN) }
}

private class MoreOptionsFontScaleActions(
    lyricTarget: LyricFontScaleTarget,
    translationTarget: LyricFontScaleTarget,
    onChange: (LyricFontScaleTarget, Float) -> Unit,
    owner: MoreOptionsSheetOwner
) {
    val onLyricScaleCommit: (Float) -> Unit = { scale -> onChange(lyricTarget, scale) }
    val onTranslationScaleCommit: (Float) -> Unit = { scale -> onChange(translationTarget, scale) }
    val onDismiss: () -> Unit = { owner.open(MoreOptionsPage.MAIN) }
}

internal class MoreOptionsMainActions(
    private val owner: MoreOptionsSheetOwner,
    private val originalSong: SongItem,
    private val onShowSongDetails: (SongItem) -> Unit,
    private val onShowQualitySwitch: () -> Unit,
    private val onEnterAlbum: (AlbumSummary) -> Unit,
    private val onNavigateUp: () -> Unit
) {
    val onOpenSearch: () -> Unit = { owner.open(MoreOptionsPage.SEARCH) }
    val onOpenEditInfo: () -> Unit = { owner.open(MoreOptionsPage.EDIT_INFO) }
    val onOpenLyricBehavior: () -> Unit = { owner.open(MoreOptionsPage.LYRIC_BEHAVIOR) }
    val onOpenFontSize: () -> Unit = { owner.open(MoreOptionsPage.FONT_SIZE) }
    val onOpenBiliVideoSkip: () -> Unit = { owner.open(MoreOptionsPage.BILI_VIDEO_SKIP) }
    val onOpenBiliCcSubtitle: () -> Unit = { owner.open(MoreOptionsPage.BILI_CC_SUBTITLE) }
    val onOpenListenTogether: () -> Unit = { owner.open(MoreOptionsPage.LISTEN_TOGETHER) }
    val onOpenEncyclopedia: () -> Unit = { owner.open(MoreOptionsPage.ENCYCLOPEDIA) }
    val onShowDetails: () -> Unit = { owner.dismiss { onShowSongDetails(originalSong) } }
    val onShowQuality: () -> Unit = { owner.dismiss(onShowQualitySwitch) }
    val onAlbum: (AlbumSummary) -> Unit = { album ->
        owner.dismiss {
            onEnterAlbum(album)
            onNavigateUp()
        }
    }
    val onDismissSheet: (() -> Unit) -> Unit = owner::dismiss
}

@Composable
internal fun MoreOptionsPages(
    targetState: MoreOptionsPage,
    owner: MoreOptionsSheetOwner,
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    actualSong: SongItem,
    queue: List<SongItem>,
    isLocalSong: Boolean,
    displayedLyrics: List<LyricEntry>,
    displayedTranslatedLyrics: List<LyricEntry>,
    displayedRomanizedLyrics: List<LyricEntry>,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    currentLyricFontScale: Float,
    currentTranslationFontScale: Float,
    lyricFontScaleTarget: LyricFontScaleTarget,
    translationFontScaleTarget: LyricFontScaleTarget,
    onLyricFontScaleChange: (LyricFontScaleTarget, Float) -> Unit,
    biliClient: BiliClient,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    snackbarHostState: SnackbarHostState,
    offlineMode: Boolean,
    mainActions: MoreOptionsMainActions,
    navigation: MoreOptionsSheetNavigation
) {
    MoreOptionsMainPage(
        targetState, viewModel, originalSong, queue, isLocalSong,
        currentLyricFontScale, currentTranslationFontScale,
        currentPlaybackAudioInfo, snackbarHostState, owner, mainActions, offlineMode
    )
    MoreOptionsListenTogetherPage(targetState)
    MoreOptionsBiliVideoSkipPage(targetState, actualSong, owner, biliClient)
    MoreOptionsBiliCcSubtitlePage(targetState, actualSong, owner, biliClient)
    MoreOptionsSearchPage(targetState, viewModel, actualSong, offlineMode, owner)
    MoreOptionsLyricBehaviorPage(
        targetState, originalSong, hasTranslationLyrics, hasPhoneticLyrics, owner
    )
    MoreOptionsFontSizePage(
        targetState, currentLyricFontScale, currentTranslationFontScale,
        lyricFontScaleTarget, translationFontScaleTarget, onLyricFontScaleChange, owner
    )
    MoreOptionsEditInfoPage(
        targetState, viewModel, actualSong, displayedLyrics, displayedTranslatedLyrics,
        displayedRomanizedLyrics, snackbarHostState, offlineMode, owner
    )
    MoreOptionsEncyclopediaPage(targetState, viewModel, actualSong, offlineMode, owner, navigation)
}

@Composable
private fun MoreOptionsListenTogetherPage(
    targetState: MoreOptionsPage
) {
    if (targetState != MoreOptionsPage.LISTEN_TOGETHER) return
    val listenTogetherScrollState = rememberScrollState()
    Column(
        Modifier
            .fillMaxWidth()
            .bottomSheetScrollGuard()
            .verticalScroll(listenTogetherScrollState)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        ListenTogetherPanel(Modifier.fillMaxWidth())
    }
}

@Composable
private fun MoreOptionsBiliVideoSkipPage(
    targetState: MoreOptionsPage,
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient
) {
    if (targetState != MoreOptionsPage.BILI_VIDEO_SKIP) return
    MoreOptionsBiliVideoSkipState(actualSong, owner, biliClient)
}

@Composable
private fun MoreOptionsBiliVideoSkipState(
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient
) {
    val currentPosition by PlayerManager.playbackPositionFlow
        .collectAsStateWithLifecycle()
    MoreOptionsBiliVideoSkipPlayingState(actualSong, owner, biliClient, currentPosition)
}

@Composable
private fun MoreOptionsBiliVideoSkipPlayingState(
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient,
    currentPosition: Long
) {
    val isPlaying by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    MoreOptionsBiliVideoSkipTargetState(actualSong, owner, biliClient, currentPosition, isPlaying)
}

@Composable
private fun MoreOptionsBiliVideoSkipTargetState(
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient,
    currentPosition: Long,
    isPlaying: Boolean
) {
    val activeBiliTargetGeneration by BiliVideoSkipPlaybackController
        .activeTrackGeneration
        .collectAsStateWithLifecycle()
    MoreOptionsBiliVideoSkipResolvedTarget(
        actualSong, owner, biliClient, currentPosition, isPlaying, activeBiliTargetGeneration
    )
}

@Composable
private fun MoreOptionsBiliVideoSkipResolvedTarget(
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient,
    currentPosition: Long,
    isPlaying: Boolean,
    activeBiliTargetGeneration: Long
) {
    val currentBiliTarget = owner.biliTargetOwner.resolve(actualSong, activeBiliTargetGeneration)
    MoreOptionsBiliVideoSkipTargetContent(
        actualSong, owner, biliClient, currentPosition, isPlaying, currentBiliTarget
    )
}

@Composable
private fun MoreOptionsBiliVideoSkipTargetContent(
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient,
    currentPosition: Long,
    isPlaying: Boolean,
    currentBiliTarget: BiliVideoSkipTarget?
) {
    val actions = MoreOptionsBiliSkipActions(actualSong, owner, biliClient)
    MoreOptionsBiliVideoSkipContent(actualSong, currentPosition, isPlaying, currentBiliTarget, actions)
}

@Composable
private fun MoreOptionsBiliVideoSkipContent(
    actualSong: SongItem,
    currentPosition: Long,
    isPlaying: Boolean,
    currentBiliTarget: BiliVideoSkipTarget?,
    actions: MoreOptionsBiliSkipActions
) {
    BiliVideoSkipIntervalsContent(
        title = stringResource(CoreCommonR.string.bili_video_skip_title),
        targetResolverKey = actualSong.stableKey(),
        loadTargetOptions = actions.loadTargetOptions,
        initialTarget = currentBiliTarget,
        currentPlaybackPositionMs = currentPosition,
        currentPlaybackTarget = currentBiliTarget,
        currentPlaybackIsPlaying = isPlaying,
        onTogglePlayback = actions.onTogglePlayback,
        onSeekToPlaybackPosition = actions.onSeekToPlaybackPosition,
        onDismiss = actions.onDismiss
    )
}

@Composable
private fun MoreOptionsBiliCcSubtitlePage(
    targetState: MoreOptionsPage,
    actualSong: SongItem,
    owner: MoreOptionsSheetOwner,
    biliClient: BiliClient
) {
    if (targetState != MoreOptionsPage.BILI_CC_SUBTITLE) return
    BiliCcSubtitleContent(
        song = actualSong,
        biliClient = biliClient,
        onDismiss = { owner.open(MoreOptionsPage.MAIN) }
    )
}

@Composable
private fun MoreOptionsSearchPage(
    targetState: MoreOptionsPage,
    viewModel: NowPlayingViewModel,
    actualSong: SongItem,
    offlineMode: Boolean,
    owner: MoreOptionsSheetOwner
) {
    if (targetState != MoreOptionsPage.SEARCH) return
    MoreOptionsSearchContent(viewModel, actualSong, offlineMode, owner)
}

@Composable
private fun MoreOptionsSearchContent(
    viewModel: NowPlayingViewModel,
    actualSong: SongItem,
    offlineMode: Boolean,
    owner: MoreOptionsSheetOwner
) {
    val actions = MoreOptionsSearchActions(viewModel, actualSong, owner)
    DisposableEffect(owner) {
        onDispose { owner.setMetadataApplying(false) }
    }
    SongMetadataSearchContent(
        viewModel = viewModel,
        song = actualSong,
        offlineMode = offlineMode,
        enabled = !owner.isDismissing,
        onSongSelected = actions.onSongSelected,
        onBusyChanged = owner::setMetadataApplying,
        onApplied = actions.onApplied,
        onDone = actions.onDone
    )
}

@Composable
private fun MoreOptionsLyricBehaviorPage(
    targetState: MoreOptionsPage,
    originalSong: SongItem,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    owner: MoreOptionsSheetOwner
) {
    if (targetState != MoreOptionsPage.LYRIC_BEHAVIOR) return
    MoreOptionsLyricBehaviorContent(originalSong, hasTranslationLyrics, hasPhoneticLyrics, owner)
}

@Composable
private fun MoreOptionsLyricBehaviorContent(
    originalSong: SongItem,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    owner: MoreOptionsSheetOwner
) {
    LyricBehaviorSheet(
        song = originalSong,
        hasTranslationLyrics = hasTranslationLyrics,
        hasPhoneticLyrics = hasPhoneticLyrics,
        onDismiss = owner.onBack
    )
}

@Composable
private fun MoreOptionsFontSizePage(
    targetState: MoreOptionsPage,
    currentLyricFontScale: Float,
    currentTranslationFontScale: Float,
    lyricFontScaleTarget: LyricFontScaleTarget,
    translationFontScaleTarget: LyricFontScaleTarget,
    onLyricFontScaleChange: (LyricFontScaleTarget, Float) -> Unit,
    owner: MoreOptionsSheetOwner
) {
    if (targetState != MoreOptionsPage.FONT_SIZE) return
    MoreOptionsFontSizeContent(
        currentLyricFontScale, currentTranslationFontScale, lyricFontScaleTarget,
        translationFontScaleTarget, onLyricFontScaleChange, owner
    )
}

@Composable
private fun MoreOptionsFontSizeContent(
    currentLyricFontScale: Float,
    currentTranslationFontScale: Float,
    lyricFontScaleTarget: LyricFontScaleTarget,
    translationFontScaleTarget: LyricFontScaleTarget,
    onLyricFontScaleChange: (LyricFontScaleTarget, Float) -> Unit,
    owner: MoreOptionsSheetOwner
) {
    val actions = MoreOptionsFontScaleActions(
        lyricFontScaleTarget, translationFontScaleTarget, onLyricFontScaleChange, owner
    )
    LyricFontSizeSheet(
        currentLyricScale = currentLyricFontScale,
        currentTranslationScale = currentTranslationFontScale,
        onLyricScaleCommit = actions.onLyricScaleCommit,
        onTranslationScaleCommit = actions.onTranslationScaleCommit,
        onDismiss = actions.onDismiss
    )
}

@Composable
private fun MoreOptionsEditInfoPage(
    targetState: MoreOptionsPage,
    viewModel: NowPlayingViewModel,
    actualSong: SongItem,
    displayedLyrics: List<LyricEntry>,
    displayedTranslatedLyrics: List<LyricEntry>,
    displayedRomanizedLyrics: List<LyricEntry>,
    snackbarHostState: SnackbarHostState,
    offlineMode: Boolean,
    owner: MoreOptionsSheetOwner
) {
    if (targetState != MoreOptionsPage.EDIT_INFO) return
    MoreOptionsEditInfoContent(
        viewModel, actualSong, displayedLyrics, displayedTranslatedLyrics,
        displayedRomanizedLyrics, snackbarHostState, offlineMode, owner
    )
}

@Composable
private fun MoreOptionsEditInfoContent(
    viewModel: NowPlayingViewModel,
    actualSong: SongItem,
    displayedLyrics: List<LyricEntry>,
    displayedTranslatedLyrics: List<LyricEntry>,
    displayedRomanizedLyrics: List<LyricEntry>,
    snackbarHostState: SnackbarHostState,
    offlineMode: Boolean,
    owner: MoreOptionsSheetOwner
) {
    EditSongInfoSheet(
        viewModel = viewModel,
        originalSong = actualSong,
        displayedLyrics = displayedLyrics,
        displayedTranslatedLyrics = displayedTranslatedLyrics,
        displayedRomanizedLyrics = displayedRomanizedLyrics,
        onDismiss = owner.onBack,
        onSavingChanged = owner.onSavingChanged,
        snackbarHostState = snackbarHostState,
        offlineMode = offlineMode
    )
}

@Composable
private fun MoreOptionsEncyclopediaPage(
    targetState: MoreOptionsPage,
    viewModel: NowPlayingViewModel,
    actualSong: SongItem,
    offlineMode: Boolean,
    owner: MoreOptionsSheetOwner,
    navigation: MoreOptionsSheetNavigation
) {
    if (targetState != MoreOptionsPage.ENCYCLOPEDIA) return
    val actions = MoreOptionsEncyclopediaActions(owner, navigation)
    SongEncyclopediaContent(
        viewModel = viewModel,
        song = actualSong,
        offlineMode = offlineMode,
        onDismiss = owner.onBack,
        // 半屏面板继续下拉超过阈值时，直接收起整个更多面板。
        onCloseSheet = owner.onDismissRequest,
        onEnterPlaylist = actions.onEnterPlaylist,
        onEnterArtist = actions.onEnterArtist,
        onPlaySong = actions.onPlaySong,
        onPlaySongs = actions.onPlaySongs,
        // 先收起更多面板，再由宿主打开原生评论面板：不在百科之上再叠一层评论弹层。
        onOpenComments = actions.onOpenComments
    )
}

/**
 * 百科页对外的导航、播放和评论回调
 *
 * 之所以把它们提成类字段、而不是直接写成 [MoreOptionsEncyclopediaPage] 里的 lambda 字面量：
 * 字面量会捕获 owner / navigation，Compose 编译器会为它们生成记忆化分支，把该 composable
 * 的圈复杂度推高到 CRAP 门禁之上；引用字段则不产生额外分支。
 */
private class MoreOptionsEncyclopediaActions(
    private val owner: MoreOptionsSheetOwner,
    private val navigation: MoreOptionsSheetNavigation
) {
    // 百科页跳转艺人 / 歌单：导航发生在播放页覆盖层之下，必须先把更多面板收起、
    // 再退出播放页，否则用户看不到任何变化。与 MoreOptionsMainActions.onAlbum 保持一致。
    val onEnterPlaylist: (PlaylistSummary) -> Unit = { playlist ->
        owner.dismiss {
            navigation.onEnterPlaylist(playlist)
            navigation.onNavigateUp()
        }
    }
    val onEnterArtist: (NeteaseArtistSummary) -> Unit = { artist ->
        owner.dismiss {
            navigation.onEnterArtist(artist)
            navigation.onNavigateUp()
        }
    }
    val onPlaySong: (SongItem) -> Unit = { song ->
        PlayerManager.replaceCurrentInQueueAndPlay(song)
    }
    val onPlaySongs: (List<SongItem>, Int) -> Unit = { songs, index ->
        PlayerManager.playPlaylist(songs, index)
    }
    // 先收起更多面板，再由宿主打开原生评论面板：不在百科之上再叠一层评论弹层。
    val onOpenComments: (CommentSource) -> Unit = { source ->
        owner.dismiss { navigation.onOpenComments(source) }
    }
}

@Composable
private fun MoreOptionsMainPage(
    targetState: MoreOptionsPage,
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    queue: List<SongItem>,
    isLocalSong: Boolean,
    lyricFontScale: Float,
    translationFontScale: Float,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    snackbarHostState: SnackbarHostState,
    owner: MoreOptionsSheetOwner,
    actions: MoreOptionsMainActions,
    offlineMode: Boolean
) {
    if (targetState != MoreOptionsPage.MAIN) return
    MoreOptionsMainPageContent(
        viewModel, originalSong, queue, isLocalSong, lyricFontScale,
        translationFontScale, currentPlaybackAudioInfo, snackbarHostState, owner, actions, offlineMode
    )
}

@Composable
private fun MoreOptionsMainPageContent(
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    queue: List<SongItem>,
    isLocalSong: Boolean,
    lyricFontScale: Float,
    translationFontScale: Float,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    snackbarHostState: SnackbarHostState,
    owner: MoreOptionsSheetOwner,
    actions: MoreOptionsMainActions,
    offlineMode: Boolean
) {
    MoreOptionsMainContent(
        viewModel = viewModel,
        originalSong = originalSong,
        queue = queue,
        isLocalSong = isLocalSong,
        lyricFontScale = lyricFontScale,
        translationFontScale = translationFontScale,
        currentPlaybackAudioInfo = currentPlaybackAudioInfo,
        isDismissing = owner.isDismissing,
        snackbarHostState = snackbarHostState,
        onOpenSearch = actions.onOpenSearch,
        onOpenEditInfo = actions.onOpenEditInfo,
        onOpenLyricBehavior = actions.onOpenLyricBehavior,
        onOpenFontSize = actions.onOpenFontSize,
        onOpenBiliVideoSkip = actions.onOpenBiliVideoSkip,
        onOpenBiliCcSubtitle = actions.onOpenBiliCcSubtitle,
        onOpenListenTogether = actions.onOpenListenTogether,
        onOpenEncyclopedia = actions.onOpenEncyclopedia,
        onShowSongDetails = actions.onShowDetails,
        onShowQualitySwitch = actions.onShowQuality,
        onEnterAlbum = actions.onAlbum,
        onDismissSheet = actions.onDismissSheet,
        offlineMode = offlineMode
    )
}
