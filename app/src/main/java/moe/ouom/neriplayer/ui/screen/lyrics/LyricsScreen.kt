package moe.ouom.neriplayer.ui.screen.lyrics

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.lyrics/LyricsScreen
 * Created: 2025/8/13
 */

import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.rememberPlaybackToolbarActions
import moe.ouom.neriplayer.data.identity.stableKey
import android.content.ClipData
import android.content.res.Configuration
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScalePage
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.settings.lyrics.scaledLyricFontSize
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.identity.isSyncableRemoteSong
import moe.ouom.neriplayer.ui.screen.playback.shouldConfirmFavoriteSync
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingFavorite
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberLocalOnlyNowPlayingFavorite
import moe.ouom.neriplayer.ui.screen.nowplaying.previewNoticeBottomPadding
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberPreviewNotice
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.ui.component.common.appearLate
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsView
import moe.ouom.neriplayer.ui.component.lyrics.resolveLyricEdgeFadeHeight
import moe.ouom.neriplayer.ui.component.lyrics.SyncedLyricsView
import moe.ouom.neriplayer.ui.component.lyrics.buildPhoneticLyricEntries
import moe.ouom.neriplayer.lyrics.parser.flattenWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.hasWordTimedEntries
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLrcExporter
import moe.ouom.neriplayer.ui.component.lyrics.SavedStyleLyricShareSheet
import moe.ouom.neriplayer.ui.component.lyrics.rememberAttachedLyricLrcExporter
import moe.ouom.neriplayer.ui.component.local.LocalSongDetailsDialog
import moe.ouom.neriplayer.ui.component.local.LocalSongSyncConfirmDialog
import moe.ouom.neriplayer.ui.component.lyrics.LyricVisualSpec
import moe.ouom.neriplayer.ui.component.playback.NowPlayingSongTitle
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.component.playback.scaleButtonSize
import moe.ouom.neriplayer.ui.component.playback.scaleIconSize
import moe.ouom.neriplayer.ui.component.playback.rememberDelayedPlaybackWaiting
import moe.ouom.neriplayer.ui.component.playback.WaveformSlider
import moe.ouom.neriplayer.ui.component.playback.resolvePlaybackWaiting
import moe.ouom.neriplayer.ui.component.playlist.AddToPlaylistSheet
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricSeekHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.server.isServerRadio
import moe.ouom.neriplayer.ui.component.playback.SleepTimerSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsBoundsTransform
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsEnterTransition
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsExitTransition
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingLyricsSharedTransitionElement
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsFontSettings
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheetNavigation
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingFavoriteIconColor
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingQueueSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.PlaybackOutputSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.QueueExportFeedback
import moe.ouom.neriplayer.ui.screen.nowplaying.collectPlaybackPosition
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LocalShownLyrics
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingPagePlayback
import moe.ouom.neriplayer.ui.screen.playback.resolveLyricPreviewTimeMs
import moe.ouom.neriplayer.ui.screen.playback.shouldReleaseLyricSeekPreview
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPageSwipeDirection
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingPageSwipe
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingLyricsCoverFlight
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.nowPlayingLyricsCoverFlightEndpoint
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.nowPlayingLyricsCoverFlightRow
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import moe.ouom.neriplayer.ui.playback.gesture.modGestures
import moe.ouom.neriplayer.ui.playback.gesture.modLyricHold
import moe.ouom.neriplayer.ui.playback.gesture.modLyricTap
import moe.ouom.neriplayer.mod.manifest.GestureArea

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun LyricsScreen(
    lyrics: List<LyricEntry>,
    rawLyrics: String? = null,
    rawTranslatedLyrics: String? = null,
    rawPhoneticLyrics: String? = null,
    lyricBlurEnabled: Boolean,
    lyricBlurAmount: Float,
    lyricFontScales: LyricFontScales,
    onLyricFontScaleChange: (LyricFontScaleTarget, Float) -> Unit,
    onEnterAlbum: (AlbumSummary) -> Unit,
    onExitNowPlaying: () -> Unit,
    onOpenCurrentArtist: () -> Unit = {},
    onOpenCurrentPlaybackSource: (() -> Unit)? = null,
    onNavigateBack: () -> Unit,
    onSeekTo: (Long) -> Unit,
    progressSeekEnabled: Boolean = true,
    advancedLyricsEnabled: Boolean = true,
    translatedLyrics: List<LyricEntry>? = null,
    phoneticLyrics: List<LyricEntry> = emptyList(),
    lyricSourceKey: String?,
    secondaryLyricsResolved: Boolean,
    lyricOffsetMs: Long,
    showLyricTranslation: Boolean = true,
    lyricTranslationUsePhonetic: Boolean = false,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedContentScope: AnimatedContentScope? = null,
    offlineMode: Boolean = false,
    menu: LyricsPageMenu = LyricsPageMenu(),
    toolbarItems: List<PlaybackToolbarItem> = PlaybackToolbarItem.defaults,
    coverArtwork: (@Composable (Modifier) -> Unit)? = null,
    coverFlight: NowPlayingLyricsCoverFlight? = null,
) {
    val lyricFontScale = lyricFontScales.lyricsPageLyric
    val translationFontScale = lyricFontScales.lyricsPageTranslation
    val latestOnNavigateBack by rememberUpdatedState(onNavigateBack)
    val playbackSource = LocalNowPlayingPlaybackSource.current

    val pagePlayback = rememberNowPlayingPagePlayback(playbackSource)
    val currentSong by pagePlayback.currentSong
    val settingsRepo = remember { AppContainer.settingsRepo }
    val nowPlayingSongTitleMarqueeEnabled by pagePlayback.marquee
    val playbackControlLayoutPreferences by pagePlayback.controlLayout
    val isPlaying by pagePlayback.isPlaying
    val isPlaybackControlPlaying by pagePlayback.controlPlaying
    val isAudioRouteMuted by pagePlayback.routeMuted
    val lanControls = moe.ouom.neriplayer.ui.component.playback.lan.rememberLanPlaybackControls()
    val usbPlaybackPreparing by pagePlayback.usbPreparing
    val isPlaybackWaiting = resolvePlaybackWaiting(
        playbackRequested = isPlaybackControlPlaying,
        isPlaying = isPlaying,
        usbPlaybackPreparing = usbPlaybackPreparing,
        lanPreparing = lanControls.preparing
    )
    val lyricsPlaybackSoundState by pagePlayback.sound
    // 两页共用同一批歌词时直接使用加载阶段的结果，切换途中的旧页面仍可独立显示
    val loaded = LocalShownLyrics.current?.state
    val plainLyrics = loaded?.takeIf { it.lyrics === lyrics }?.plainLyrics
        ?: remember(lyrics) { lyrics.flattenWordTimedEntries() }
    val plainTranslatedLyrics = loaded?.takeIf { it.translatedLyrics === translatedLyrics }?.plainTranslatedLyrics
        ?: remember(translatedLyrics) { translatedLyrics.orEmpty().flattenWordTimedEntries() }
    val embeddedPhoneticLyrics = loaded?.takeIf { it.lyrics === lyrics && it.rawLyrics == rawLyrics }
        ?.embeddedPhoneticLyrics ?: remember(rawLyrics, lyrics) { buildPhoneticLyricEntries(rawLyrics, lyrics) }
    val effectivePhoneticLyrics = resolveEffectivePhoneticLyrics(rawPhoneticLyrics, phoneticLyrics, embeddedPhoneticLyrics)
    val hasTranslation = remember(rawTranslatedLyrics, translatedLyrics, lyrics) {
        hasDisplayableLyricTranslation(rawTranslatedLyrics, translatedLyrics.orEmpty(), lyrics)
    }
    val hasPhonetic = effectivePhoneticLyrics.any { it.text.isNotBlank() }
    val persistedSecondaryMode = resolveLyricsSecondaryLineMode(
        showSecondaryLine = showLyricTranslation,
        preferPhonetic = lyricTranslationUsePhonetic,
        hasTranslation = hasTranslation,
        hasPhonetic = hasPhonetic
    )
    val secondaryLine = rememberLyricsSecondaryLineState(
        songKey = currentSong?.stableKey(),
        persistedMode = persistedSecondaryMode,
        hasTranslation = hasTranslation,
        hasPhonetic = hasPhonetic,
        settings = settingsRepo
    )
    val secondaryMode = secondaryLine.mode
    val durationMs = currentSong?.durationMs ?: 0L

    val context = LocalContext.current
    val lowPowerLyricsRendering = rememberSystemPowerPressure().reduceOptionalEffects
    val currentCoverUrl = rememberSongDisplayCoverUrl(currentSong)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var showSongNameMenu by remember { mutableStateOf(false) }
    var showArtistMenu by remember { mutableStateOf(false) }
    var showMoreOptions by remember { mutableStateOf(false) }
    var detailSong by remember { mutableStateOf<SongItem?>(null) }
    var pendingSyncConfirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingSyncConfirmLabel by remember { mutableIntStateOf(CoreCommonR.string.favorite_add) }
    var lyricShareInitialLine by remember(currentSong?.stableKey()) {
        mutableStateOf<LyricEntry?>(null)
    }

    // 动画状态
    var isLyricsMode by remember { mutableStateOf(false) }
    var previewPositionOverrideMs by remember(currentSong?.id) { mutableStateOf<Long?>(null) }
    val configuration = LocalConfiguration.current
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val layout = with(density) {
        resolveLyricsPageLayout(
            windowWidth = windowInfo.containerSize.width.toDp(),
            windowHeight = windowInfo.containerSize.height.toDp(),
            landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            smallestScreenWidthDp = configuration.smallestScreenWidthDp
        )
    }
    val lyricsControlSize = playbackControlLayoutPreferences.lyricsSize
    val lyricsTopActionButtonSize = lyricsControlSize.scaleButtonSize(48.dp)
    val lyricsTopActionIconSize = lyricsControlSize.scaleIconSize(24.dp)
    val lyricsTopBarHeight = maxOf(layout.headerHeight, lyricsTopActionButtonSize)
    val snackbarHostState = remember { SnackbarHostState() }
    // 引导预览不开放会改动真实数据的二级入口
    val previewNotice = rememberPreviewNotice(snackbarHostState)
    var showQueueSheet by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showVolumeSheet by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    val toolbarActions = rememberPlaybackToolbarActions(
        items = toolbarItems,
        previewNotice = previewNotice,
        playback = pagePlayback,
        snackbar = snackbarHostState,
        onQueue = { showQueueSheet = true },
        onSleepTimer = { showSleepTimer = true },
        onVolume = { showVolumeSheet = true },
        onAddToPlaylist = { showAddSheet = true },
        onLyrics = onNavigateBack,
        lyricsShown = true
    )

    // 启动进入动画
    LaunchedEffect(Unit) {
        isLyricsMode = true
    }

    fun launchWithLocalSyncWarning(
        song: SongItem?,
        actionLabel: Int,
        warnForLocalSync: Boolean = true,
        action: () -> Unit
    ) {
        if (warnForLocalSync && song?.isSyncableRemoteSong(context) == false) {
            pendingSyncConfirmLabel = actionLabel
            pendingSyncConfirmAction = action
        } else {
            action()
        }
    }

    val effectiveLrcExporter = rememberAttachedLyricLrcExporter(LocalLyricLrcExporter.current) { message ->
        scope.launch { snackbarHostState.showNeriSnackbar(message) }
    }
    lyricShareInitialLine?.let { initialLine ->
        val song = currentSong
        if (song != null) {
            val queue by playbackSource.currentQueueFlow.collectAsStateWithLifecycle()
            SavedStyleLyricShareSheet(
                song = song,
                lyrics = plainLyrics, exportLyrics = loaded?.takeIf { it.lyrics === lyrics }?.originalLyrics ?: lyrics,
                translatedLyrics = plainTranslatedLyrics, lyricOffsetMs = lyricOffsetMs,
                initialLine = initialLine,
                queue = queue,
                onDismiss = { lyricShareInitialLine = null },
                onShowMessage = { message -> scope.launch { snackbarHostState.showNeriSnackbar(message) } },
                lrcExporter = effectiveLrcExporter
            )
        }
    }

    // 封面动画
    val coverScale = animateFloatAsState(
        targetValue = if (isLyricsMode) 0.6f else 1f,
        animationSpec = spring(dampingRatio = 0.8f),
        label = "cover_scale"
    )

    // 播放控件动画 - 轻微上浮/下沉, 保持常驻在安全区域内

    BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag("lyricsScreen")) {
        val portraitWidths = resolveLyricsTabletPortraitWidths(maxWidth - layout.horizontalPadding * 2)
        // 使用填充整个屏幕, 不创建新背景, 复用现有背景
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .nowPlayingPageSwipe(
                    key = Unit,
                    direction = NowPlayingPageSwipeDirection.Right
                ) { latestOnNavigateBack() }
                .padding(horizontal = layout.horizontalPadding, vertical = layout.verticalPadding)
                .testTag("lyricsScreenContent"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
        // 顶部区域 - 包含缩小的封面 + 收藏 + 更多
        Row(
            modifier = Modifier
                .then(if (layout.tabletPortrait) Modifier.width(portraitWidths.header) else Modifier)
                .fillMaxWidth(layout.contentWidthFraction)
                .widthIn(max = 1320.dp)
                // 大字号下两行字比默认高度高，顶栏跟着变高，歌手名才不会被切掉
                .heightIn(min = lyricsTopBarHeight)
                .then(
                    if (coverFlight != null) {
                        Modifier.nowPlayingLyricsCoverFlightRow(coverFlight)
                    } else Modifier
                )
                .testTag("lyricsScreenHeader"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            HapticIconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(lyricsTopActionButtonSize)
                    .then(
                        if (sharedTransitionScope != null && animatedContentScope != null) {
                            with(sharedTransitionScope) {
                                Modifier.sharedBounds(
                                    rememberSharedContentState(
                                        key = NowPlayingLyricsSharedTransitionElement.BACK.key
                                    ),
                                    boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                    animatedVisibilityScope = animatedContentScope,
                                    enter = EnterTransition.None,
                                    exit = ExitTransition.None
                                ).zIndex(1f)
                            }
                        } else Modifier
                    )
            ) {
                Icon(
                    Icons.Outlined.KeyboardArrowDown,
                    contentDescription = stringResource(CoreCommonR.string.cd_back),
                    modifier = Modifier.size(lyricsTopActionIconSize)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // 封面 - 紧邻返回键, 缩小时约48dp
            Box(
                modifier = Modifier
                    .size((64 * coverScale.value).dp)
                    .then(
                        if (coverFlight != null) {
                            Modifier.nowPlayingLyricsCoverFlightEndpoint(coverFlight, coverScale)
                        } else if (sharedTransitionScope != null && animatedContentScope != null) {
                            with(sharedTransitionScope) {
                                Modifier.sharedElement(
                                    rememberSharedContentState(
                                        key = NowPlayingLyricsSharedTransitionElement.COVER.key
                                    ),
                                    boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                    animatedVisibilityScope = animatedContentScope
                                )
                            }
                        } else Modifier
                    )
                    .clip(RoundedCornerShape(10.dp))
                    .testTag("lyricsScreenHeaderCover")
            ) {
                if (coverArtwork != null) {
                    // 两端共用已解码封面，避免共享层接管时等待新的图片请求
                    coverArtwork(Modifier.fillMaxSize())
                } else currentCoverUrl?.let { cover ->
                    AsyncImage(
                        model = remember(context, cover, offlineMode) {
                            offlineCachedImageRequest(
                                context = context,
                                data = cover,
                                sizePx = 192,
                                allowHardware = false,
                                offlineMode = offlineMode
                            )
                        },
                        contentDescription = currentSong?.displayName() ?: "",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            // 标题区始终占用剩余空间, 避免挤出边界
            Column(
                modifier = Modifier.weight(1f).testTag("lyricsScreenHeaderText"),
                horizontalAlignment = Alignment.Start
            ) {
                BoxWithConstraints {
                    NowPlayingSongTitle(
                        text = currentSong?.displayName() ?: stringResource(CoreCommonR.string.lyrics_unknown_song),
                        subtitle = currentSong?.subtitle,
                        marqueeEnabled = nowPlayingSongTitleMarqueeEnabled,
                        style = MaterialTheme.typography.titleMedium,
                        color = LocalNeriTargetColorScheme.current.onSurface,
                        modifier = Modifier
                            .widthIn(max = maxWidth)
                            .clip(RoundedCornerShape(6.dp))
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { showSongNameMenu = true }
                            )
                    )
                    DropdownMenu(
                        expanded = showSongNameMenu,
                        onDismissRequest = { showSongNameMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(CoreCommonR.string.action_copy_song_name)) },
                            onClick = {
                                currentSong?.displayName()?.let { text ->
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("text", text)))
                                    }
                                }
                                showSongNameMenu = false
                            }
                        )
                    }
                }
                Box {
                    Text(
                        text = currentSong?.displayArtist() ?: stringResource(CoreCommonR.string.lyrics_unknown_artist),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .then(
                                if (sharedTransitionScope != null && animatedContentScope != null) {
                                    with(sharedTransitionScope) {
                                        Modifier.sharedElement(
                                            rememberSharedContentState(
                                                key = NowPlayingLyricsSharedTransitionElement.ARTIST.key
                                            ),
                                            boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                            animatedVisibilityScope = animatedContentScope
                                        )
                                    }
                                } else Modifier
                            )
                            .clip(RoundedCornerShape(6.dp))
                            .combinedClickable(
                                onClick = onOpenCurrentArtist,
                                onLongClick = { showArtistMenu = true }
                            )
                    )
                    DropdownMenu(
                        expanded = showArtistMenu,
                        onDismissRequest = { showArtistMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(CoreCommonR.string.action_copy_artist)) },
                            onClick = {
                                currentSong?.displayArtist()?.let { text ->
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("text", text)))
                                    }
                                }
                                showArtistMenu = false
                            }
                        )
                    }
                }
            }

            // 收藏按钮 (与 NowPlaying 共用收藏目标和状态)
            val favoriteState = LocalNowPlayingFavorite.current
                ?: rememberLocalOnlyNowPlayingFavorite(currentSong, playbackSource)
            val isFavorite = favoriteState.liked

            HapticIconButton(
                onClick = favoriteState.onClick(
                    currentSong, context, ::launchWithLocalSyncWarning, playbackSource::toggleCurrentFavorite
                ),
                enabled = favoriteState.enabled,
                modifier = Modifier.size(lyricsTopActionButtonSize)
                    .then(
                        if (sharedTransitionScope != null && animatedContentScope != null) {
                            with(sharedTransitionScope) {
                                Modifier.sharedElement(
                                    rememberSharedContentState(key = "btn_favorite"),
                                    boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                    animatedVisibilityScope = animatedContentScope
                                ).zIndex(1f)
                            }
                        } else Modifier
                    )
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = if (isFavorite) stringResource(CoreCommonR.string.lyrics_favorited) else stringResource(CoreCommonR.string.lyrics_favorite),
                    modifier = Modifier.size(lyricsTopActionIconSize),
                    tint = if (isFavorite) {
                        NowPlayingFavoriteIconColor
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }

            // 更多按钮
            HapticIconButton(
                onClick = {
                    if (previewNotice == null) showMoreOptions = true else previewNotice(CoreCommonR.string.lyrics_more_options)
                },
                modifier = Modifier.size(lyricsTopActionButtonSize)
                    .then(
                        if (sharedTransitionScope != null && animatedContentScope != null) {
                            with(sharedTransitionScope) {
                                Modifier.sharedBounds(
                                    rememberSharedContentState(key = "btn_more"),
                                    boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                    animatedVisibilityScope = animatedContentScope,
                                    enter = EnterTransition.None,
                                    exit = ExitTransition.None,
                                ).zIndex(1f)
                            }
                        } else Modifier
                    )
            ) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = stringResource(CoreCommonR.string.lyrics_more_options),
                    modifier = Modifier.size(lyricsTopActionIconSize)
                )
            }
            if (showMoreOptions && currentSong != null) {
                val queue by playbackSource.currentQueueFlow.collectAsStateWithLifecycle()
                val nowPlayingViewModel: NowPlayingViewModel = viewModel()
                MoreOptionsSheet(
                    viewModel = nowPlayingViewModel,
                    originalSong = currentSong!!,
                    queue = queue,
                    lyricContent = menu.lyricContent(),
                    navigation = MoreOptionsSheetNavigation(
                        onDismiss = {
                            showMoreOptions = false
                            secondaryLine.clearRequest()
                        },
                        onShowSongDetails = { detailSong = it },
                        onEnterAlbum = onEnterAlbum,
                        onNavigateUp = onExitNowPlaying,
                        onShowQualitySwitch = menu.onShowQualitySwitch,
                        toolbar = if (layout.short) toolbarActions.withoutItems() else toolbarActions,
                        onEnterArtist = menu.onEnterArtist,
                        onEnterPlaylist = menu.onEnterPlaylist,
                        onOpenComments = { menu.onOpenComments() }
                    ),
                    snackbarHostState = snackbarHostState,
                    fontSettings = MoreOptionsFontSettings(
                        page = LyricFontScalePage.LYRICS,
                        scales = lyricFontScales,
                        onChange = onLyricFontScaleChange
                    ),
                    biliClient = AppContainer.biliClient,
                    currentPlaybackAudioInfo = menu.audioInfo,
                    offlineMode = offlineMode
                )
            }
        }

        Spacer(modifier = Modifier.height(layout.headerSpacing))

        // 歌词区域
        Box(
            modifier = Modifier
                .weight(1f)
                .then(if (layout.tabletPortrait) Modifier.width(portraitWidths.lyrics) else Modifier)
                .fillMaxWidth(layout.lyricsWidthFraction)
                .widthIn(max = 860.dp)
                .testTag("lyricsScreenReadingPane")
        ) {
            LyricsContentPane(
                playbackPosition = pagePlayback.position,
                lyrics = lyrics,
                plainLyrics = plainLyrics,
                plainTranslatedLyrics = plainTranslatedLyrics,
                translatedLyrics = translatedLyrics.orEmpty(),
                phoneticLyrics = effectivePhoneticLyrics,
                playbackSessionKey = currentSong?.stableKey(),
                previewPositionOverrideMs = previewPositionOverrideMs,
                advancedLyricsEnabled = advancedLyricsEnabled,
                showLyricTranslation = secondaryMode != LyricsSecondaryLineMode.NONE,
                lyricTranslationUsePhonetic = secondaryMode == LyricsSecondaryLineMode.PHONETIC,
                lyricFontScale = lyricFontScale,
                translationFontScale = translationFontScale,
                lyricOffsetMs = lyricOffsetMs,
                lyricBlurEnabled = lyricBlurEnabled,
                lyricBlurAmount = lyricBlurAmount,
                textColor = MaterialTheme.colorScheme.onBackground,
                rawLyrics = rawLyrics,
                rawTranslatedLyrics = rawTranslatedLyrics,
                playbackSpeed = lyricsPlaybackSoundState.speed,
                isPlaying = isPlaying,
                lowPowerRendering = lowPowerLyricsRendering,
                useTabletLayout = layout.tabletLandscape,
                onLyricLongClick = { line -> if (previewNotice == null) lyricShareInitialLine = line },
                onSeekTo = onSeekTo
            )
        }

        // 底部控件 - 使用共享元素动画
        Column(
            modifier = Modifier
                .then(if (layout.tabletPortrait) Modifier.width(portraitWidths.controls) else Modifier)
                .fillMaxWidth(layout.controlWidthFraction)
                .widthIn(max = 980.dp)
                .testTag("lyricsScreenControlPanel")
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(
                    horizontal = if (layout.tabletLandscape || layout.tabletPortrait) 8.dp else 20.dp,
                    vertical = layout.controlPanelVerticalPadding
                )
        ) {
            LyricsSecondaryLineCapsule(
                visible = secondaryLyricsResolved &&
                    lyricSourceKey != null &&
                    currentSong?.stableKey() == lyricSourceKey &&
                    (hasTranslation || hasPhonetic),
                sourceKey = lyricSourceKey,
                state = secondaryLine
            )

            // 进度条
            LyricsProgressSection(
                playbackPosition = pagePlayback.position,
                songKey = currentSong?.stableKey(),
                durationMs = durationMs,
                lyrics = plainLyrics,
                lyricOffsetMs = lyricOffsetMs,
                isPlaying = isPlaying,
                isPlaybackWaiting = isPlaybackWaiting,
                playbackSpeed = lyricsPlaybackSoundState.speed,
                onSeekTo = onSeekTo,
                seekEnabled = progressSeekEnabled && lanControls.permissions.seek && currentSong?.isServerRadio() != true,
                onPreviewPositionChange = { previewPositionOverrideMs = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lyricsScreenProgress")
                    .then(
                        if (sharedTransitionScope != null && animatedContentScope != null) {
                            with(sharedTransitionScope) {
                                Modifier.sharedBounds(
                                    rememberSharedContentState(
                                        key = NowPlayingLyricsSharedTransitionElement.PROGRESS.key
                                    ),
                                    boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                    animatedVisibilityScope = animatedContentScope,
                                    enter = LocalNowPlayingLyricsEnterTransition.current,
                                    exit = LocalNowPlayingLyricsExitTransition.current
                                ).zIndex(1f)
                            }
                        } else Modifier
                    )
            )

            Spacer(modifier = Modifier.height(4.dp))

            LyricsTransportControls(
                playbackSource = playbackSource,
                state = LyricsTransportState(
                    playing = isPlaybackControlPlaying,
                    waiting = isPlaybackWaiting,
                    routeMuted = isAudioRouteMuted,
                    usbPreparing = usbPlaybackPreparing
                ),
                lanControls = lanControls,
                controlSize = lyricsControlSize,
                tabletLandscape = layout.tabletLandscape,
                sharedTransitionScope = sharedTransitionScope,
                animatedContentScope = animatedContentScope
            )

            Spacer(modifier = Modifier.height(layout.controlPanelBottomGap))
        }

        // 矮窗口把高度让给歌词，这些操作改从更多菜单进入
        if (!layout.short) {
            LyricsActionToolbar(
                actions = toolbarActions,
                layout = layout,
                controlSize = lyricsControlSize,
                modifier = Modifier
                    .then(if (layout.tabletPortrait) Modifier.width(portraitWidths.toolbar) else Modifier)
                    .fillMaxWidth(layout.toolbarWidthFraction),
                sharedTransitionScope = sharedTransitionScope,
                animatedContentScope = animatedContentScope
            )
        }

        // 定时器对话框
        if (showSleepTimer) {
            SleepTimerSheet(
                onDismiss = { showSleepTimer = false }
            )
        }

        if (showVolumeSheet) {
            PlaybackOutputSheet(onDismiss = { showVolumeSheet = false })
        }

        // 播放队列弹窗
        if (showQueueSheet) {
            val queue by playbackSource.currentQueueFlow.collectAsStateWithLifecycle()
            val revision by playbackSource.currentQueueDisplayRevisionFlow.collectAsStateWithLifecycle()
            val display = remember(playbackSource, queue, currentSong, revision) {
                playbackSource.currentQueueDisplaySnapshot()
            }
            NowPlayingQueueSheet(
                displayedQueueItems = display.items,
                currentIndexInDisplay = display.currentDisplayIndex,
                offlineMode = offlineMode, allowQueueReorder = progressSeekEnabled,
                onDismissRequest = { showQueueSheet = false },
                onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
                exportFeedback = QueueExportFeedback(scope, snackbarHostState)
            )
        }

        // 添加到歌单弹窗
        if (showAddSheet && currentSong != null) {
            val playlists by playbackSource.playlistsFlow.collectAsStateWithLifecycle()
            AddToPlaylistSheet(
                song = currentSong,
                playlists = playlists,
                onDismissRequest = { showAddSheet = false },
                onPlaylistClick = { playlist ->
                    launchWithLocalSyncWarning(
                        song = currentSong,
                        actionLabel = CoreCommonR.string.playlist_add_to,
                        warnForLocalSync = !FavoritesPlaylist.isSystemPlaylist(playlist, context) ||
                            shouldConfirmFavoriteSync(currentSong, adding = true, context = context)
                    ) {
                        playbackSource.addCurrentToPlaylist(playlist.id)
                        showAddSheet = false
                    }
                }
            )
        }
        }

        NeriOverlaySnackbarHost(hostState = snackbarHostState, bottomPadding = previewNoticeBottomPadding())

        detailSong?.let { song ->
            LocalSongDetailsDialog(
                song = song,
                onDismiss = { detailSong = null }
            )
        }

        pendingSyncConfirmAction?.let { action ->
            LocalSongSyncConfirmDialog(
                actionLabel = stringResource(pendingSyncConfirmLabel),
                onConfirm = {
                    pendingSyncConfirmAction = null
                    action()
                },
                onDismiss = {
                    pendingSyncConfirmAction = null
                }
            )
        }
    }
}

internal data class LyricsContentViewport(
    val baseFontSizeSp: Float,
    val offset: Dp,
    val topFadeLength: Dp,
    val bottomFadeLength: Dp,
    val bottomContentInset: Dp
)

@Composable
internal fun LyricsContentPane(
    lyrics: List<LyricEntry>,
    plainLyrics: List<LyricEntry>,
    plainTranslatedLyrics: List<LyricEntry>,
    translatedLyrics: List<LyricEntry>,
    phoneticLyrics: List<LyricEntry>,
    playbackSessionKey: String?,
    previewPositionOverrideMs: Long?,
    advancedLyricsEnabled: Boolean,
    showLyricTranslation: Boolean,
    lyricTranslationUsePhonetic: Boolean,
    lyricFontScale: Float,
    translationFontScale: Float,
    lyricOffsetMs: Long,
    lyricBlurEnabled: Boolean,
    lyricBlurAmount: Float,
    textColor: Color,
    rawLyrics: String?,
    rawTranslatedLyrics: String?,
    playbackSpeed: Float,
    isPlaying: Boolean,
    lowPowerRendering: Boolean,
    useTabletLayout: Boolean = false,
    onLyricLongClick: (LyricEntry) -> Unit,
    onSeekTo: (Long) -> Unit,
    viewport: LyricsContentViewport? = null,
    playbackPosition: State<Long> = LocalNowPlayingPlaybackSource.current.playbackPositionFlow.collectPlaybackPosition()
) {
    if (lyrics.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                stringResource(CoreCommonR.string.lyrics_no_lyrics),
                modifier = Modifier.appearLate(playbackSessionKey),
                style = MaterialTheme.typography.headlineSmall
            )
        }
        return
    }

    val currentPosition by playbackPosition
    val effectiveLyricTimeMs = previewPositionOverrideMs ?: currentPosition
    val isPreviewingSeek = previewPositionOverrideMs != null
    val shouldAnimateFromPlayback = isPlaying && !isPreviewingSeek
    val usePhoneticTranslation = showLyricTranslation &&
        lyricTranslationUsePhonetic &&
        phoneticLyrics.isNotEmpty()
    val effectivePlainTranslatedLyrics = if (usePhoneticTranslation) {
        phoneticLyrics
    } else {
        plainTranslatedLyrics
    }
    val effectiveTranslatedLyrics = if (usePhoneticTranslation) {
        phoneticLyrics
    } else {
        translatedLyrics
    }
    val effectiveRawTranslatedLyrics = if (usePhoneticTranslation) null else rawTranslatedLyrics

    val gestureModifier = Modifier.fillMaxSize().modGestures(GestureArea.Lyrics)
    val longClick = modLyricHold(onLyricLongClick)
    val seekTo = modLyricTap(onSeekTo)
    if (advancedLyricsEnabled) {
        AdvancedLyricsView(
            lyrics = lyrics,
            currentTimeMs = effectiveLyricTimeMs,
            modifier = gestureModifier,
            textColor = textColor,
            lyricFontScale = lyricFontScale,
            translationFontScale = translationFontScale,
            lyricOffsetMs = lyricOffsetMs,
            lyricBlurEnabled = lyricBlurEnabled,
            lyricBlurAmount = lyricBlurAmount,
            translatedLyrics = effectiveTranslatedLyrics,
            showLyricTranslation = showLyricTranslation,
            showPhoneticAsTranslation = usePhoneticTranslation,
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = effectiveRawTranslatedLyrics,
            isPlaying = shouldAnimateFromPlayback,
            animateViewportScroll = isPreviewingSeek,
            playbackSpeed = playbackSpeed,
            lowPowerRendering = lowPowerRendering,
            baseFontSizeSp = viewport?.baseFontSizeSp ?: if (useTabletLayout) 22f else 20f,
            offset = viewport?.offset ?: if (useTabletLayout) 72.dp else 48.dp,
            keepAliveZone = if (useTabletLayout) 128.dp else 108.dp,
            playedLyricViewportFraction = if (useTabletLayout) 0.36f else 0.30f,
            topFadeLength = viewport?.topFadeLength ?: if (useTabletLayout) 132.dp else 80.dp,
            bottomFadeLength = viewport?.bottomFadeLength ?: if (useTabletLayout) 220.dp else 196.dp,
            bottomContentInset = viewport?.bottomContentInset ?: if (useTabletLayout) 40.dp else 0.dp,
            onLyricLongClick = longClick,
            onSeekTo = seekTo
        )
        return
    }

    val bilingualDisplayEnabled = remember(lyrics) { !lyrics.hasWordTimedEntries() }
    SyncedLyricsView(
        lyrics = plainLyrics,
        bilingualDisplayEnabled = bilingualDisplayEnabled,
        currentTimeMs = effectiveLyricTimeMs,
        modifier = gestureModifier,
        textColor = textColor,
        fontSize = scaledLyricFontSize(viewport?.baseFontSizeSp ?: 20f, lyricFontScale).sp,
        centerPadding = 24.dp,
        visualSpec = LyricVisualSpec(
            activeScale = 1.06f,
            nearScale = 0.95f,
            farScale = 0.88f,
            inactiveBlurNear = 0.dp,
            inactiveBlurFar = 0.dp
        ),
        lyricOffsetMs = lyricOffsetMs,
        lyricBlurEnabled = lyricBlurEnabled,
        lyricBlurAmount = lyricBlurAmount,
        onLyricClick = { lyricEntry ->
            seekTo(lyricEntry.startTimeMs)
        },
        onLyricLongClick = longClick,
        translatedLyrics = if (showLyricTranslation) effectivePlainTranslatedLyrics else null,
        showEmbeddedTranslations = showLyricTranslation && !usePhoneticTranslation,
        translationFontSize = scaledLyricFontSize(16f, translationFontScale).sp,
        isPlaying = shouldAnimateFromPlayback,
        playbackSpeed = playbackSpeed,
        interpolatePlaybackPosition = !lowPowerRendering,
        edgeFadeHeight = viewport?.let { minOf(it.topFadeLength, it.bottomFadeLength) }
            ?: resolveLyricEdgeFadeHeight(isEmbedded = false),
        playbackSessionKey = playbackSessionKey,
        stableEmbeddedViewport = true
    )
}

@Composable
private fun LyricsProgressSection(
    playbackPosition: State<Long>,
    songKey: String?,
    durationMs: Long,
    lyrics: List<LyricEntry>,
    lyricOffsetMs: Long,
    isPlaying: Boolean,
    isPlaybackWaiting: Boolean,
    playbackSpeed: Float,
    onSeekTo: (Long) -> Unit,
    seekEnabled: Boolean,
    onPreviewPositionChange: (Long?) -> Unit,
    modifier: Modifier = Modifier
) {
    val delayedPlaybackWaiting = rememberDelayedPlaybackWaiting(isPlaybackWaiting)
    val context = LocalContext.current
    val playbackSource = LocalNowPlayingPlaybackSource.current
    val currentPosition by playbackPosition
    val latestOnPreviewPositionChange by rememberUpdatedState(onPreviewPositionChange)
    val lyricSeekHaptic = rememberLyricSeekHapticFeedback(
        lyrics = lyrics,
        lyricOffsetMs = lyricOffsetMs
    )
    var isUserDraggingSlider by remember(songKey) { mutableStateOf(false) }
    var sliderPosition by remember(songKey) {
        mutableFloatStateOf(playbackSource.playbackPositionFlow.value.toFloat())
    }
    var pendingSeekPreviewPositionMs by remember(songKey) { mutableStateOf<Long?>(null) }
    val effectivePreviewPositionMs = resolveLyricPreviewTimeMs(
        isDraggingSlider = isUserDraggingSlider,
        sliderPreviewPositionMs = if (isUserDraggingSlider) sliderPosition.toLong() else currentPosition,
        pendingSeekPreviewPositionMs = pendingSeekPreviewPositionMs,
        playbackPositionMs = currentPosition
    )
    val previewOverridePositionMs = remember(
        effectivePreviewPositionMs,
        isUserDraggingSlider,
        pendingSeekPreviewPositionMs
    ) {
        if (isUserDraggingSlider || pendingSeekPreviewPositionMs != null) {
            effectivePreviewPositionMs
        } else {
            null
        }
    }

    LaunchedEffect(currentPosition, isUserDraggingSlider, pendingSeekPreviewPositionMs) {
        if (!isUserDraggingSlider && pendingSeekPreviewPositionMs == null) {
            sliderPosition = currentPosition.toFloat()
        }
        val pendingPreview = pendingSeekPreviewPositionMs
        if (!isUserDraggingSlider &&
            pendingPreview != null &&
            shouldReleaseLyricSeekPreview(
                playbackPositionMs = currentPosition,
                pendingSeekPreviewPositionMs = pendingPreview
            )
        ) {
            pendingSeekPreviewPositionMs = null
        }
    }
    LaunchedEffect(previewOverridePositionMs) {
        latestOnPreviewPositionChange(previewOverridePositionMs)
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnPreviewPositionChange(null)
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = formatDuration(effectivePreviewPositionMs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        WaveformSlider(
            modifier = Modifier.weight(1f),
            value = if (durationMs > 0) {
                effectivePreviewPositionMs.toFloat() / durationMs
            } else {
                0f
            },
            onValueChange = { newValue ->
                val previewPosition = newValue * durationMs.toFloat()
                isUserDraggingSlider = true
                sliderPosition = previewPosition
                lyricSeekHaptic.onSeekMove(previewPosition.toLong())
            },
            onValueChangeStarted = { startValue ->
                val previewPosition = startValue * durationMs.toFloat()
                isUserDraggingSlider = true
                sliderPosition = previewPosition
                lyricSeekHaptic.onSeekStart(previewPosition.toLong())
                context.performHapticFeedback(HapticFeedbackEffect.Click)
            },
            onValueChangeFinished = {
                val previewTarget = sliderPosition.toLong()
                pendingSeekPreviewPositionMs = previewTarget
                onSeekTo(previewTarget)
                isUserDraggingSlider = false
                lyricSeekHaptic.onSeekEnd()
                context.performHapticFeedback(HapticFeedbackEffect.Confirm)
            },
            onValueChangeCanceled = {
                sliderPosition = currentPosition.toFloat()
                pendingSeekPreviewPositionMs = null
                isUserDraggingSlider = false
                lyricSeekHaptic.onSeekEnd()
            },
            isPlaying = isPlaying,
            enabled = seekEnabled,
            isPlaybackWaiting = delayedPlaybackWaiting,
            isProgressStalled = isPlaybackWaiting,
            isProgressPreviewing = isUserDraggingSlider ||
                pendingSeekPreviewPositionMs != null,
            durationMs = durationMs,
            playbackSpeed = playbackSpeed,
            playbackSessionKey = songKey
        )

        Text(
            text = formatDuration(durationMs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
