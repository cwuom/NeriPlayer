package moe.ouom.neriplayer.ui.screen.nowplaying.actions

import moe.ouom.neriplayer.core.mod.source.songShareUrl
import moe.ouom.neriplayer.data.model.server.isServerRadio
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.HiddenPlaybackToolbar
import moe.ouom.neriplayer.ui.screen.nowplaying.previewNoticeBottomPadding
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.HiddenSleepTimerAction
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarActions
import androidx.compose.ui.draw.alpha
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.ltw.validation.format

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.ui.graphics.Color
import moe.ouom.neriplayer.ui.theme.NeriDesign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbDown as ThumbDownFilled
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ThumbDown as ThumbDownOutlined
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.BoxScope
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.viewmodel.nowplaying.NeteaseCollectionFeedback
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.roaming.NeteaseRoaming
import moe.ouom.neriplayer.ui.component.playback.roaming.NeteaseRoamingSheet
import moe.ouom.neriplayer.ui.component.playback.roaming.neteaseRoamingModeTitleRes
import androidx.compose.material.icons.outlined.Radio
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.presentation.downloadFailureReasonMessageRes
import moe.ouom.neriplayer.core.download.presentation.formatDownloadTransferProgress
import moe.ouom.neriplayer.core.download.presentation.isDownloadTaskCancellable
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.ui.component.download.downloadStageLabelResource
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.component.download.rememberSongDownloaded
import moe.ouom.neriplayer.ui.screen.mod.ModLinkActions
import moe.ouom.neriplayer.ui.screen.mod.ModMenuActions
import moe.ouom.neriplayer.ui.screen.mod.source.ModRadioAction
import moe.ouom.neriplayer.ui.screen.nowplaying.isNeteaseExclusiveFeatureAvailable
import moe.ouom.neriplayer.ui.screen.nowplaying.shouldHideDownloadActionForSong
import moe.ouom.neriplayer.ui.screen.nowplaying.sound.NoSoundAction
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import moe.ouom.neriplayer.ui.viewmodel.nowplaying.NowPlayingNeteasePlaylistOwner
import moe.ouom.neriplayer.ui.viewmodel.nowplaying.neteaseCollectionSongId
import moe.ouom.neriplayer.ui.component.playlist.NeteaseRemotePlaylistPickerDialog
import moe.ouom.neriplayer.ui.viewmodel.album.isNeteaseAlbumNavigationSource
import moe.ouom.neriplayer.ui.viewmodel.album.neteaseAlbumDisplayName
import moe.ouom.neriplayer.ui.viewmodel.album.resolveNeteaseAlbum
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.util.format.formatDateTime
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.component.insight.SongMoodSummary
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardPlaces
import moe.ouom.neriplayer.ui.screen.mod.place.ModCards
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 播放页更多菜单。可用的歌曲操作取决于当前音源。 */
@Composable
internal fun MoreOptionsMainContent(
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    queue: List<SongItem>,
    isLocalSong: Boolean,
    lyricFontScale: Float,
    translationFontScale: Float,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    isDismissing: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpenEditInfo: () -> Unit,
    onOpenLyricBehavior: () -> Unit,
    onOpenFontSize: () -> Unit,
    onOpenBiliVideoSkip: () -> Unit,
    onOpenBiliCcSubtitle: () -> Unit,
    onOpenListenTogether: () -> Unit,
    onOpenEncyclopedia: () -> Unit,
    onShowSongDetails: () -> Unit,
    onShowQualitySwitch: () -> Unit,
    onEnterAlbum: (AlbumSummary) -> Unit,
    onDismissSheet: (() -> Unit) -> Unit,
    toolbar: PlaybackToolbarActions? = null,
    onOpenLyrics: (() -> Unit)? = null,
    offlineMode: Boolean
) {
    val neteaseExclusiveFeatureAvailable = isNeteaseExclusiveFeatureAvailable(originalSong)
    val download = rememberMoreOptionsDownload(originalSong)
    MoreOptionsPanel(song = originalSong, offlineMode = offlineMode) {
        MoreOptionsQuickActions {
            if (isLocalSong) {
                SongDetailsAction(onShowSongDetails)
            } else {
                DownloadAction(viewModel, originalSong, download)
            }
            ShareSongAction(
                song = originalSong,
                queue = queue,
                snackbarHostState = snackbarHostState,
                onDismissSheet = onDismissSheet
            )
            MoreOptionsItem(
                title = stringResource(CoreCommonR.string.listen_together_title),
                icon = Icons.Outlined.Headphones,
                onClick = onOpenListenTogether
            )
            if (toolbar != null) HiddenSleepTimerAction(toolbar, onDismissSheet)
        }
        if (!isLocalSong) MoreOptionsDownloadProgress(download.task)
        if (toolbar != null) HiddenPlaybackToolbar(toolbar, onDismissSheet)
        MoreOptionsGroup {
            MetadataAndPlaybackActions(
                audioInfo = currentPlaybackAudioInfo,
                onOpenEditInfo = onOpenEditInfo,
                onShowQualitySwitch = onShowQualitySwitch
            )
            NeteasePlaylistCollectionAction(
                owner = viewModel.neteasePlaylistCollection,
                song = originalSong,
                audioInfo = currentPlaybackAudioInfo,
                offlineMode = offlineMode,
                isDismissing = isDismissing,
                onSubmitted = { onDismissSheet {} }
            )
            NeteaseAlbumAction(
                song = originalSong,
                onEnterAlbum = onEnterAlbum,
                snackbarHostState = snackbarHostState
            )
            ModLinkActions(originalSong, onDismissSheet)
            if (neteaseExclusiveFeatureAvailable) {
                MoreOptionsItem(
                    title = stringResource(AppR.string.encyclopedia_title),
                    icon = Icons.AutoMirrored.Outlined.MenuBook,
                    onClick = onOpenEncyclopedia
                )
            }
            PlaybackStatsAction(originalSong)
        }
        MoreOptionsGroup {
            if (toolbar?.items?.contains(PlaybackToolbarItem.LYRICS) != true) OpenLyricsPageItem(onOpenLyrics, onDismissSheet)
            LyricsActions(
                lyricFontScale = lyricFontScale,
                translationFontScale = translationFontScale,
                onOpenLyricBehavior = onOpenLyricBehavior,
                onOpenFontSize = onOpenFontSize
            )
        }
        if (PlayerManager.isBiliTrack(originalSong)) {
            MoreOptionsGroup {
                MoreOptionsItem(
                    title = stringResource(CoreCommonR.string.bili_video_skip_manage),
                    icon = Icons.Outlined.SkipNext,
                    onClick = onOpenBiliVideoSkip
                )
                MoreOptionsItem(
                    title = stringResource(AppR.string.bili_cc_subtitle_manage),
                    icon = Icons.Outlined.Subtitles,
                    onClick = onOpenBiliCcSubtitle
                )
            }
        }
        MoreOptionsGroup {
            NeteaseRoamingAction(offlineMode)
            ModRadioAction(originalSong, offlineMode)
            if (neteaseExclusiveFeatureAvailable) {
                DislikeSongAction(originalSong)
                DislikeArtistAction(originalSong)
            }
            NoSoundAction(currentPlaybackAudioInfo)
        }
        ModMenuActions(originalSong, onDismissSheet)
        ModCards(ModCardPlaces.PLAYER, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), ModSubject.Song(originalSong), offlineMode)
    }
}

/** 两个界面共享提示状态。菜单可见时由菜单内的 Snackbar 显示消息。 */
@Composable
internal fun BoxScope.NeteaseCollectionFeedbackHost(
    feedback: NeteaseCollectionFeedback,
    host: SnackbarHostState,
    menuOpen: Boolean
) {
    val resources = LocalResources.current
    LaunchedEffect(feedback, host, resources) {
        feedback.display { host.showNeriSnackbar(it.resolve(resources)) }
    }
    if (!menuOpen) NeriOverlaySnackbarHost(host, bottomPadding = previewNoticeBottomPadding())
}

/** 选择器只在提交被接受时收起更多菜单。 */
@Composable
internal fun NeteasePlaylistCollectionAction(
    owner: NowPlayingNeteasePlaylistOwner,
    song: SongItem,
    audioInfo: PlaybackAudioInfo?,
    offlineMode: Boolean,
    isDismissing: Boolean,
    onSubmitted: () -> Unit
) {
    val state by owner.state.collectAsStateWithLifecycle()
    LaunchedEffect(owner, song, audioInfo) { owner.updatePlayback(song, audioInfo) }
    DisposableEffect(owner) { onDispose { owner.dismiss() } }
    if (neteaseCollectionSongId(song, audioInfo) == null) return
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.nowplaying_netease_playlist_collect),
        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
        enabled = !isDismissing && !state.submitting,
        busy = state.submitting,
        onClick = { owner.open(song, audioInfo, offlineMode) }
    )
    if (state.song != null) {
        NeteaseRemotePlaylistPickerDialog(
            playlists = state.playlists,
            loading = state.loading,
            errorMessage = state.error,
            onPlaylistClick = { playlist ->
                if (owner.select(playlist, song, audioInfo, offlineMode)) onSubmitted()
            },
            onDismissRequest = owner::dismiss
        )
    }
}

@Composable
private fun MetadataAndPlaybackActions(
    audioInfo: PlaybackAudioInfo?,
    onOpenEditInfo: () -> Unit,
    onShowQualitySwitch: () -> Unit
) {
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.music_edit_info),
        icon = Icons.Outlined.Edit,
        onClick = onOpenEditInfo
    )
    if (audioInfo?.qualityOptions.orEmpty().size > 1) {
        MoreOptionsItem(
            title = stringResource(CoreCommonR.string.nowplaying_quality_switch_title),
            icon = Icons.Outlined.MusicNote,
            subtitle = audioInfo?.qualityLabel?.takeIf { it.isNotBlank() },
            onClick = onShowQualitySwitch
        )
    }
}

/** 下载入口的状态。进度要占整行显示，不能塞进只有四分之一宽的小格子里。 */
private class MoreOptionsDownload(val songKey: String, val task: DownloadTask?, val hidden: Boolean)

@Composable
private fun rememberMoreOptionsDownload(song: SongItem): MoreOptionsDownload {
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion
        .collectAsStateWithLifecycle()
    val hasLocalDownload = rememberSongDownloaded(song, downloadPresenceVersion)
    val songKey = remember(song) { song.stableKey() }
    val currentTaskFlow = remember(songKey) {
        GlobalDownloadManager.downloadTasks
            .map { tasks -> tasks.firstOrNull { it.song.stableKey() == songKey } }
            .distinctUntilChanged()
    }
    val task by currentTaskFlow.collectAsStateWithLifecycle(initialValue = null)
    // 电台没有结尾，存不成文件
    val endless = song.isServerRadio()
    return MoreOptionsDownload(songKey, task, endless || shouldHideDownloadActionForSong(hasLocalDownload, task))
}

@Composable
private fun SongDetailsAction(onShowSongDetails: () -> Unit) {
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.local_song_open_details),
        icon = Icons.Outlined.Info,
        onClick = onShowSongDetails
    )
}

@Composable
private fun DownloadAction(viewModel: NowPlayingViewModel, song: SongItem, download: MoreOptionsDownload) {
    if (download.hidden) return
    val context = LocalContext.current
    val task = download.task
    val running = task?.status == DownloadStatus.QUEUED ||
        task?.status == DownloadStatus.DOWNLOADING ||
        task?.status == DownloadStatus.WAITING_NETWORK
    MoreOptionsItem(
        title = stringResource(downloadActionLabel(task)),
        icon = downloadActionIcon(task),
        enabled = !running || remember(task) { isDownloadTaskCancellable(task) },
        onClick = {
            when {
                running -> viewModel.cancelDownload(download.songKey)
                task?.status == DownloadStatus.CANCELLED -> viewModel.resumeDownload(context, download.songKey)
                task?.status == DownloadStatus.FAILED -> viewModel.retryDownload(context, song)
                else -> viewModel.downloadSong(context, song)
            }
        }
    )
}

@Composable
private fun MoreOptionsDownloadProgress(task: DownloadTask?) {
    if (task == null || (task.progress == null && task.status != DownloadStatus.FAILED &&
            task.status != DownloadStatus.WAITING_NETWORK)
    ) return
    ProvideTextStyle(MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
        Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 10.dp)) {
            DownloadProgressContent(task)
        }
    }
}

private fun downloadActionLabel(task: DownloadTask?): Int {
    return when (task?.status) {
        DownloadStatus.QUEUED,
        DownloadStatus.DOWNLOADING,
        DownloadStatus.WAITING_NETWORK -> CoreCommonR.string.download_cancel_download
        DownloadStatus.FAILED -> CoreCommonR.string.action_retry
        else -> CoreCommonR.string.download_to_local
    }
}

/** 这一格没有文字，下载、取消和重试要靠图标分清 */
private fun downloadActionIcon(task: DownloadTask?): ImageVector = when (task?.status) {
    DownloadStatus.QUEUED,
    DownloadStatus.DOWNLOADING,
    DownloadStatus.WAITING_NETWORK -> Icons.Outlined.Close
    DownloadStatus.FAILED -> Icons.Outlined.Refresh
    else -> Icons.Outlined.Download
}

@Composable
internal fun DownloadProgressContent(task: DownloadTask?) {
    val progress = task?.progress
    when {
        progress?.stage?.let(::downloadStageLabelResource) != null -> {
            val stageLabel = requireNotNull(
                progress.stage.let(::downloadStageLabelResource)
            )
            Column {
                Text(stringResource(stageLabel))
                Text(
                    formatDownloadTransferProgress(
                        progress = progress,
                        showSpeed = false
                    )
                )
                if (progress.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = {
                            (progress.bytesRead.toFloat() / progress.totalBytes.toFloat())
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        progress?.stage == DownloadStage.FINALIZING -> {
            Column {
                Text(stringResource(CoreCommonR.string.download_finalizing))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        task?.status == DownloadStatus.WAITING_NETWORK -> {
            Column {
                Text(stringResource(CoreCommonR.string.download_waiting_network_recovery))
                progress?.let { retainedProgress ->
                    Text(
                        formatDownloadTransferProgress(
                            progress = retainedProgress,
                            showSpeed = false
                        )
                    )
                    if (retainedProgress.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = {
                                (
                                    retainedProgress.bytesRead.toFloat() /
                                        retainedProgress.totalBytes.toFloat()
                                    ).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        progress != null -> {
            Column {
                Text(
                    formatDownloadTransferProgress(
                        progress = progress,
                        showSpeed = task.status == DownloadStatus.DOWNLOADING
                    )
                )
                if (progress.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = {
                            (progress.bytesRead.toFloat() / progress.totalBytes.toFloat())
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        task?.status == DownloadStatus.FAILED -> Text(
            task?.failureMessage
                ?: stringResource(task?.let(::downloadFailureReasonMessageRes) ?: CoreCommonR.string.download_failed)
        )
    }
}

@Composable
private fun OpenLyricsPageItem(onOpenLyrics: (() -> Unit)?, dismiss: (() -> Unit) -> Unit) {
    if (onOpenLyrics == null) return
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.lyrics_title),
        icon = Icons.Outlined.Lyrics,
        onClick = { dismiss(onOpenLyrics) }
    )
}

@Composable
private fun LyricsActions(
    lyricFontScale: Float,
    translationFontScale: Float,
    onOpenLyricBehavior: () -> Unit,
    onOpenFontSize: () -> Unit
) {
    val lyricPercent = (lyricFontScale * 100).roundToInt()
    val translationPercent = (translationFontScale * 100).roundToInt()
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.lyrics_adjust_behavior),
        icon = Icons.Outlined.Tune,
        onClick = onOpenLyricBehavior
    )
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.lyrics_font_size),
        icon = Icons.Outlined.FormatSize,
        subtitle = if (lyricPercent == translationPercent) {
            "$lyricPercent%"
        } else {
            stringResource(
                CoreCommonR.string.settings_lyrics_font_scale_pair_value,
                lyricPercent,
                translationPercent
            )
        },
        onClick = onOpenFontSize
    )
}

@Composable
private fun NeteaseAlbumAction(
    song: SongItem,
    onEnterAlbum: (AlbumSummary) -> Unit,
    snackbarHostState: SnackbarHostState
) {
    if (!isNeteaseAlbumNavigationSource(song)) return

    val albumName = neteaseAlbumDisplayName(song)
    val composeResources = LocalResources.current
    var albumResolveRequest by remember(song) { mutableIntStateOf(0) }
    var resolvingAlbum by remember(song) { mutableStateOf(false) }

    LaunchedEffect(song, albumResolveRequest) {
        if (albumResolveRequest == 0) return@LaunchedEffect
        val album = try {
            resolveNeteaseAlbum(song)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.e("MoreOptionsMainContent", "解析网易云专辑失败", error)
            null
        }
        resolvingAlbum = false
        if (album != null) {
            onEnterAlbum(album)
        } else {
            snackbarHostState.showNeriSnackbar(composeResources.getString(CoreCommonR.string.music_get_detail_failed))
        }
    }

    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.music_view_album, albumName),
        icon = Icons.Outlined.LibraryMusic,
        enabled = !resolvingAlbum,
        busy = resolvingAlbum,
        onClick = {
            resolvingAlbum = true
            albumResolveRequest++
        }
    )
}

@Composable
private fun ShareSongAction(
    song: SongItem,
    queue: List<SongItem>,
    snackbarHostState: SnackbarHostState,
    onDismissSheet: (() -> Unit) -> Unit
) {
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.action_share),
        icon = Icons.Outlined.Share,
        onClick = rememberShareSongAction(song, { queue }, snackbarHostState, onDismissSheet)
    )
}

@Composable
internal fun rememberShareSongAction(
    song: SongItem?,
    queue: () -> List<SongItem>,
    snackbarHostState: SnackbarHostState,
    onDismissSheet: (() -> Unit) -> Unit = { it() }
): () -> Unit {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val coroutineScope = rememberStorageSafeScope()
    val mods = LocalSongMenuMods.current
    return share@{
        if (song == null) return@share
        if (song.isLocalSong()) {
            coroutineScope.launch {
                val shared = runCatching {
                    LocalMediaSupport.shareSongFile(context, song)
                }.logFailure("SongShare") { "Share local song failed: songId=${song.id}" }.getOrDefault(false)
                if (shared) {
                    onDismissSheet {}
                } else {
                    snackbarHostState.showNeriSnackbar(
                        composeResources.getString(CoreCommonR.string.local_song_share_failed)
                    )
                }
            }
            return@share
        }

        // 不用问模组时不会挂起，点下去当场就打开
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val shareUrl = songShareUrl(song, queue(), mods)
            val shareText = if (shareUrl.isNullOrBlank()) {
                "${song.displayName()} - ${song.displayArtist()}"
            } else {
                composeResources.getString(
                    CoreCommonR.string.nowplaying_share_song,
                    song.displayName(),
                    song.displayArtist(),
                    shareUrl,
                )
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_TEXT, mods?.playback?.sharedText(song, shareText, shareUrl) ?: shareText)
                type = "text/plain"
            }
            val shareIntent = Intent.createChooser(sendIntent, null)
            onDismissSheet { context.startActivityOrShowUnavailable(shareIntent) }
        }
    }
}

@Composable
private fun PlaybackStatsAction(song: SongItem) {
    val songKey = remember(song) { song.stableKey() }
    val trackStat by produceState<TrackStat?>(initialValue = null, songKey) {
        value = withContext(Dispatchers.IO) {
            AppContainer.playbackStatsRepo.takeIf { it.awaitInitialized() }
                ?.getStatForTrack(songKey)
        }
    }
    val resolvedTrackStat = trackStat ?: return
    var showDialog by remember { mutableStateOf(false) }
    MoreOptionsItem(
        title = stringResource(AppR.string.stats_title),
        icon = Icons.Outlined.BarChart,
        onClick = { showDialog = true }
    )
    if (!showDialog) return

    val context = LocalContext.current
    val firstPlayedText = remember(resolvedTrackStat.firstPlayedAt, context) {
        formatDateTime(context, resolvedTrackStat.firstPlayedAt)
    }
    val totalSeconds = resolvedTrackStat.totalListenMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val totalListenText = when {
        hours > 0 -> stringResource(AppR.string.encyclopedia_total_listen_hours, hours, minutes)
        minutes > 0 -> stringResource(AppR.string.encyclopedia_total_listen_minutes, minutes)
        else -> stringResource(AppR.string.encyclopedia_total_listen_seconds, totalSeconds)
    }
    AlertDialog(
        onDismissRequest = { showDialog = false },
        icon = { Icon(Icons.Outlined.BarChart, null) },
        title = { Text(stringResource(AppR.string.stats_title)) },
        shape = neriRoundedShape(28.dp),
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatsCard(AppR.string.stats_song_first_played, firstPlayedText)
                StatsCard(AppR.string.stats_song_total_listen, totalListenText)
                StatsCard(
                    labelRes = AppR.string.stats_song_play_count_label,
                    value = pluralStringResource(
                        AppR.plurals.stats_play_count_value,
                        resolvedTrackStat.playCount,
                        resolvedTrackStat.playCount
                    )
                )
                SongMoodSummary(song)
            }
        },
        confirmButton = {
            HapticTextButton(onClick = { showDialog = false }) {
                Text(stringResource(CoreCommonR.string.action_close))
            }
        }
    )
}

/**
 * 「不喜欢」菜单项。
 *
 * 数据只存在本地（网易云没有「给单曲打不喜欢」的通用接口），标记后心动模式补歌时
 * 会略过这首歌，不改官方推荐的顺序与权重。
 * 菜单项点一次加入、再点一次移出，不需要单独的管理页。
 */
@Composable
private fun DislikeSongAction(song: SongItem) {
    val songKey = remember(song) { HeartbeatSongIdentity.identityKey(song) }
    val dislikedKeys by AppContainer.dislikedSongRepo.dislikedKeysFlow
        .collectAsStateWithLifecycle(initialValue = emptySet())
    val isDisliked = songKey in dislikedKeys
    val scope = rememberStorageSafeScope()
    MoreOptionsItem(
        title = stringResource(
            if (isDisliked) {
                CoreCommonR.string.heartbeat_dislike_marked
            } else {
                CoreCommonR.string.heartbeat_dislike_action
            }
        ),
        icon = if (isDisliked) Icons.Filled.ThumbDownFilled else Icons.Outlined.ThumbDownOutlined,
        marked = isDisliked,
        opensPage = false,
        onClick = {
            scope.launch {
                AppContainer.dislikedSongRepo.toggle(songKey, DislikeKind.SONG, song.dislikeDisplay())
            }
        }
    )
}

/**
 * 「私人漫游」菜单项：打开模式面板，选一个场景后持续播放。
 *
 * 漫游是账号级功能，和当前放的是哪个平台的歌无关，所以只看有没有登录网易云。
 */
@Composable
private fun NeteaseRoamingAction(offlineMode: Boolean) {
    val loggedIn = remember { AppContainer.neteaseClient.hasLogin() }
    if (!loggedIn) return
    val station = NeteaseRoaming.station
    val state by station.state.collectAsStateWithLifecycle()
    // 离线时不开新的电台；已经在播的留着入口，方便结束
    if (offlineMode && state.mode == null) return
    var showSheet by remember { mutableStateOf(false) }
    MoreOptionsItem(
        title = stringResource(CoreCommonR.string.home_netease_private_fm),
        icon = Icons.Outlined.Radio,
        subtitle = state.mode?.let { stringResource(neteaseRoamingModeTitleRes(it)) },
        onClick = { showSheet = true }
    )
    if (showSheet) {
        NeteaseRoamingSheet(
            state = state,
            onSelect = { mode ->
                if (!offlineMode) station.start(mode)
                showSheet = false
            },
            onStop = {
                station.stop()
                showSheet = false
            },
            onDismiss = { showSheet = false }
        )
    }
}

/**
 * 「不喜欢这位歌手」菜单项。
 *
 * 一位歌手时直接切换；合唱曲弹出选择框逐位勾选，免得拉黑一位连带另一位的全部作品。
 */
@Composable
private fun DislikeArtistAction(song: SongItem) {
    val artists by rememberDislikedArtists()
    val choices = remember(song, artists) { song.dislikeArtistChoices(artists) }
    if (choices.isEmpty()) return
    val artistKeys = remember(artists) { artists.mapTo(HashSet()) { it.key } }
    val disliked = choices.filter { it.isMarked(artistKeys) }
    val scope = rememberStorageSafeScope()
    var showPicker by remember { mutableStateOf(false) }
    val toggle: (DislikeArtistChoice) -> Unit = { choice -> scope.launch { toggleArtistDislike(choice, artistKeys) } }
    MoreOptionsItem(
        title = stringResource(
            if (disliked.isNotEmpty()) {
                CoreCommonR.string.heartbeat_dislike_artist_marked
            } else {
                CoreCommonR.string.heartbeat_dislike_artist_action
            }
        ),
        subtitle = (disliked.ifEmpty { choices }).joinToString(" / ") { it.name },
        icon = if (disliked.isNotEmpty()) Icons.Filled.ThumbDownFilled else Icons.Outlined.ThumbDownOutlined,
        marked = disliked.isNotEmpty(),
        opensPage = choices.size > 1,
        onClick = { if (choices.size == 1) toggle(choices.single()) else showPicker = true }
    )
    if (showPicker) {
        DislikeArtistPickerDialog(
            choices = choices,
            artistKeys = artistKeys,
            onToggle = toggle,
            onDismiss = { showPicker = false },
        )
    }
}

@Composable
private fun StatsCard(labelRes: Int, value: String) {
    Card(
        shape = neriRoundedShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f)
        )
    ) {
        ListItem(
            colors = if (NeriDesign.isClean) ListItemDefaults.colors(containerColor = Color.Transparent)
                else ListItemDefaults.colors(),
            headlineContent = { Text(stringResource(labelRes)) },
            supportingContent = { Text(value) }
        )
    }
}
