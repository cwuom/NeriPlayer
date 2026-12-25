package moe.ouom.neriplayer.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.playbackVisualKey
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissState
import moe.ouom.neriplayer.ui.component.common.rememberPredictiveDismissState
import moe.ouom.neriplayer.ui.component.common.rememberRevealsUnderlying
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingCoverAssetRefresh
import moe.ouom.neriplayer.ui.playback.visual.PLAYBACK_COVER_SEED_GRACE_MS
import moe.ouom.neriplayer.ui.playback.visual.PlaybackCoverSeed
import moe.ouom.neriplayer.ui.playback.visual.PlaybackVisualCoverState
import moe.ouom.neriplayer.ui.playback.visual.playbackVisualCoverRequest
import moe.ouom.neriplayer.ui.playback.visual.rememberPlaybackVisualCoverState
import moe.ouom.neriplayer.ui.playback.visual.resolveCoverSeedWarmupDelayMillis
import moe.ouom.neriplayer.ui.playback.visual.resolveLoadedPlaybackCoverSeed
import moe.ouom.neriplayer.ui.playback.gesture.OpenWantedPage
import moe.ouom.neriplayer.ui.screen.mod.page.PageSongPlayer
import moe.ouom.neriplayer.ui.theme.AppSeedPalettes
import moe.ouom.neriplayer.ui.theme.biasCoverSeedTowardBlue
import moe.ouom.neriplayer.ui.theme.seedColorOf
import moe.ouom.neriplayer.ui.util.hasKnownEmptyLocalCover
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.util.media.CoverArtColorCache
import moe.ouom.neriplayer.util.media.isRemoteImageSource
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import kotlin.time.Duration.Companion.milliseconds

/** 播放页开合、歌词页和播放来源路由；可保存的字段随配置变更恢复 */
@Stable
internal class AppNowPlayingState(
    show: MutableState<Boolean>,
    overlayMounted: MutableState<Boolean>,
    val dismissState: PredictiveDismissState,
    val backRevealing: State<Boolean>,
    showLyrics: MutableState<Boolean>,
    sourceRoute: MutableState<String?>,
    restoreLyricsAfterAlbumBack: MutableState<Boolean>,
    lyricsAlbumRouteObserved: MutableState<Boolean>
) {
    var show by show
    var overlayMounted by overlayMounted
    var showLyrics by showLyrics
    var sourceRoute by sourceRoute
    var restoreLyricsAfterAlbumBack by restoreLyricsAfterAlbumBack
    var lyricsAlbumRouteObserved by lyricsAlbumRouteObserved
}

@Composable
internal fun rememberAppNowPlayingState(
    onNowPlayingOpenChanged: (Boolean) -> Unit
): AppNowPlayingState {
    val show = rememberSaveable { mutableStateOf(false) }
    val overlayMounted = remember { mutableStateOf(show.value) }
    val dismissState = rememberPredictiveDismissState()
    val backRevealing = dismissState.rememberRevealsUnderlying()
    NowPlayingOpenReporter(show, onNowPlayingOpenChanged)
    val showLyrics = rememberSaveable { mutableStateOf(false) }
    OpenWantedPage(show, showLyrics)
    val sourceRoute = rememberSaveable { mutableStateOf<String?>(null) }
    val restoreLyricsAfterAlbumBack = rememberSaveable { mutableStateOf(false) }
    val lyricsAlbumRouteObserved = rememberSaveable { mutableStateOf(false) }
    return remember(
        show,
        overlayMounted,
        dismissState,
        backRevealing,
        showLyrics,
        sourceRoute,
        restoreLyricsAfterAlbumBack,
        lyricsAlbumRouteObserved
    ) {
        AppNowPlayingState(
            show = show,
            overlayMounted = overlayMounted,
            dismissState = dismissState,
            backRevealing = backRevealing,
            showLyrics = showLyrics,
            sourceRoute = sourceRoute,
            restoreLyricsAfterAlbumBack = restoreLyricsAfterAlbumBack,
            lyricsAlbumRouteObserved = lyricsAlbumRouteObserved
        )
    }
}

/** 单独成一个组合范围，播放页开合时不会带着整个应用根节点重组 */
@Composable
private fun NowPlayingOpenReporter(show: State<Boolean>, onOpenChanged: (Boolean) -> Unit) {
    val latestOnOpenChanged by rememberUpdatedState(onOpenChanged)
    LaunchedEffect(show.value) {
        // 方向跟随页面状态，不能让旋转重建时的旧覆盖层销毁关闭横屏
        latestOnOpenChanged(show.value)
    }
}

/** 各入口的播放动作：先提交播放，再打开播放页并安排播放服务启动 */
@Stable
internal class AppPlaybackActions(
    private val nowPlaying: AppNowPlayingState,
    val scheduleAudioServiceStart: (String, Boolean) -> Unit
) {
    fun playSongsAndOpenNowPlaying(
        songs: List<SongItem>,
        index: Int,
        sourceRoute: String? = null
    ) {
        nowPlaying.restoreLyricsAfterAlbumBack = false
        nowPlaying.lyricsAlbumRouteObserved = false
        nowPlaying.sourceRoute = sourceRoute
        PlayerManager.prefetchYouTubePlayableUrlWindow(
            playlist = songs,
            startIndex = index,
            source = "ui_click_before_play"
        )
        // 播放队列可能包含歌词等大字段, 避免通过 Binder 传整份歌单导致崩溃
        val localPlaylistId = localPlaylistIdFromSourceRoute(sourceRoute)
        if (localPlaylistId == null) {
            PlayerManager.playPlaylist(songs, index)
        } else {
            PlayerManager.playLocalPlaylist(
                playlistId = localPlaylistId,
                songs = songs,
                startIndex = index
            )
        }
        // 先提交当前歌曲, 播放页首帧不能继续绘制上一首封面
        nowPlaying.show = true
        scheduleAudioServiceStart(
            "play_songs_and_open_now_playing",
            true
        )
    }

    fun playSongPreservingQueueAndOpenNowPlaying(song: SongItem) {
        nowPlaying.restoreLyricsAfterAlbumBack = false
        nowPlaying.lyricsAlbumRouteObserved = false
        nowPlaying.sourceRoute = null
        PlayerManager.prefetchYouTubePlayableUrlWindow(
            playlist = listOf(song),
            startIndex = 0,
            source = "ui_click_preserve_queue_before_play"
        )
        PlayerManager.replaceCurrentInQueueAndPlay(song)
        // 先提交当前歌曲, 播放页首帧不能继续绘制上一首封面
        nowPlaying.show = true
        scheduleAudioServiceStart(
            "play_search_result_preserve_queue",
            true
        )
    }

    fun addSongToQueueNextFromSearch(song: SongItem) {
        PlayerManager.addToQueueNext(song)
        scheduleAudioServiceStart("search_result_play_next", false)
    }

    fun addSongToQueueEndFromSearch(song: SongItem) {
        PlayerManager.addToQueueEnd(song)
        scheduleAudioServiceStart("search_result_add_to_queue_end", false)
    }

    fun pageSongs() = PageSongPlayer(
        ::playSongsAndOpenNowPlaying, ::playSongPreservingQueueAndOpenNowPlaying, ::addSongToQueueNextFromSearch, ::addSongToQueueEndFromSearch
    )

    private fun ensureAudioServiceStarted(source: String = "ensure_audio_service_started") {
        NPLogger.d(
            "NERI-App",
            "ensureAudioServiceStarted hasItems=${PlayerManager.hasItems()} transportActive=${PlayerManager.isTransportActive()} isPlaying=${PlayerManager.isPlayingFlow.value}"
        )
        scheduleAudioServiceStart(source, false)
    }

    fun playBiliAudioAndOpenNowPlayingWithSource(
        videos: List<BiliVideoItem>,
        index: Int,
        sourceRoute: String?
    ) {
        nowPlaying.restoreLyricsAfterAlbumBack = false
        nowPlaying.lyricsAlbumRouteObserved = false
        nowPlaying.sourceRoute = sourceRoute
        NPLogger.d("NERI-App", "Playing audio from Bili video: ${videos[index].title}")
        PlayerManager.playBiliVideoAsAudio(videos, index)
        nowPlaying.show = true
        ensureAudioServiceStarted(source = "play_bili_audio_and_open_now_playing")
    }

    fun playBiliPartsAndOpenNowPlayingWithSource(
        videoInfo: VideoBasicInfo,
        index: Int,
        coverUrl: String,
        sourceRoute: String?
    ) {
        nowPlaying.restoreLyricsAfterAlbumBack = false
        nowPlaying.lyricsAlbumRouteObserved = false
        nowPlaying.sourceRoute = sourceRoute
        NPLogger.d("NERI-App", "Playing parts from Bili video: ${videoInfo.title}")
        PlayerManager.playBiliVideoParts(videoInfo, index, coverUrl)
        nowPlaying.show = true
        ensureAudioServiceStarted(source = "play_bili_parts_and_open_now_playing")
    }

    fun playBiliPartsAndOpenNowPlaying(
        videoInfo: VideoBasicInfo,
        index: Int,
        coverUrl: String
    ) {
        playBiliPartsAndOpenNowPlayingWithSource(
            videoInfo = videoInfo,
            index = index,
            coverUrl = coverUrl,
            null
        )
    }
}

/** 当前歌曲的封面与取色输入；[coverSeedState] 由 [PlaybackCoverSeedEffect] 写入 */
internal data class AppPlaybackVisual(
    val song: SongItem?,
    val displayCoverUrl: String?,
    val coverState: PlaybackVisualCoverState,
    val songVisualKey: String?,
    val songVisualKeyAliases: List<String>,
    val coverAssetRefresh: NowPlayingCoverAssetRefresh,
    val coverAssetRefreshKey: Int,
    val coverSeedState: MutableState<PlaybackCoverSeed?>
) {
    val coverUrl: String? get() = coverState.url
}

/**
 * 当前歌曲的呈现数据和主题种子色，由 [AppPlaybackVisualSource] 写入
 *
 * 换一首歌要分好几次更新封面、信息和取色。往下只传这个持有者，由用到的地方自己去读，
 * 不然每次更新都会从根部重组整个界面，连藏起来的标签页也跟着算
 */
@Stable
internal class AppPlaybackVisuals {
    private var publishedVisual by mutableStateOf<AppPlaybackVisual?>(null)
    private var publishedThemeSeed by mutableStateOf<AppThemeSeed?>(null)

    val visual: AppPlaybackVisual get() = checkNotNull(publishedVisual) { "AppPlaybackVisualSource must compose first" }
    val themeSeed: AppThemeSeed get() = checkNotNull(publishedThemeSeed) { "AppPlaybackVisualSource must compose first" }

    fun publish(visual: AppPlaybackVisual, themeSeed: AppThemeSeed) {
        publishedVisual = visual
        publishedThemeSeed = themeSeed
    }
}

/**
 * 收集当前歌曲并写进 [visuals]；必须排在所有读取者之前
 * 组合期写入会让后面的读取者在同一帧里跟上，播放页首帧不会画出上一首的封面
 */
@Composable
internal fun AppPlaybackVisualSource(
    visuals: AppPlaybackVisuals,
    coverArtRefreshToken: () -> Int,
    nowPlaying: AppNowPlayingState,
    prefs: NeriAppPreferences,
    offlineModeState: State<Boolean>,
    context: Context,
    coverArtImageLoader: ImageLoader
) {
    val refreshToken = coverArtRefreshToken()
    val visual = rememberAppPlaybackVisual(refreshToken)
    visuals.publish(
        visual = visual,
        themeSeed = rememberAppThemeSeed(visual, prefs.dynamicColorEnabled, prefs.themeSeedColor)
    )
    PlaybackCoverSeedEffect(
        visual = visual,
        coverArtRefreshToken = refreshToken,
        nowPlaying = nowPlaying,
        prefs = prefs,
        offlineModeState = offlineModeState,
        context = context,
        coverArtImageLoader = coverArtImageLoader
    )
}

@Composable
internal fun rememberAppPlaybackVisual(coverArtRefreshToken: Int): AppPlaybackVisual {
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val displayCoverUrl = rememberSongDisplayCoverUrl(currentSong)
    val currentSongKey = remember(currentSong) { currentSong?.stableKey() }
    val coverAssetRootGeneration by LocalAssetInvalidationBus.rootGenerationFlow
        .collectAsStateWithLifecycle()
    val coverAssetSongRevisionFlow = remember(currentSongKey) {
        LocalAssetInvalidationBus.revisionFlow(currentSongKey.orEmpty())
    }
    val coverAssetSongRevision by coverAssetSongRevisionFlow.collectAsStateWithLifecycle(
        initialValue = LocalAssetInvalidationBus.currentSongRevision(currentSongKey.orEmpty())
    )
    val currentSongVisualKey = remember(currentSong) { currentSong?.playbackVisualKey() }
    val currentSongVisualKeyAliases = remember(currentSong) {
        currentSong?.playbackVisualKeyAliases().orEmpty()
    }
    val playbackVisualCoverState = rememberPlaybackVisualCoverState(
        playbackVisualCoverRequest(displayCoverUrl, currentSongVisualKey, currentSong.hasKnownEmptyLocalCover())
    )
    val playbackVisualCoverUrl = playbackVisualCoverState.url
    // 旋转重建时直接复用当前封面颜色，避免首帧回到默认主题
    val coverSeedState = remember {
        mutableStateOf(playbackVisualCoverUrl?.let { url ->
            CoverArtColorCache.peek(url)?.let { sample ->
                PlaybackCoverSeed(url, sample.seedHex, currentSongVisualKey)
            }
        })
    }
    val coverAssetRefresh = remember(
        coverArtRefreshToken,
        coverAssetRootGeneration
    ) {
        NowPlayingCoverAssetRefresh(coverArtRefreshToken, coverAssetRootGeneration)
    }
    val coverAssetRefreshKey = remember(coverAssetRefresh, coverAssetSongRevision, playbackVisualCoverUrl) {
        coverAssetRefresh.key(playbackVisualCoverUrl, coverAssetSongRevision)
    }
    return AppPlaybackVisual(
        song = currentSong,
        displayCoverUrl = displayCoverUrl,
        coverState = playbackVisualCoverState,
        songVisualKey = currentSongVisualKey,
        songVisualKeyAliases = currentSongVisualKeyAliases,
        coverAssetRefresh = coverAssetRefresh,
        coverAssetRefreshKey = coverAssetRefreshKey,
        coverSeedState = coverSeedState
    )
}

/**
 * 按当前封面预热取色样本并更新动态主题种子色
 * 播放页、动态取色和离线模式在协程内实时读取，与键一起决定何时重启
 */
/** 趁还在后台把整套配色算好，换色那一帧只管换 */
private suspend fun preparePalette(coverSeedHex: String) = withContext(Dispatchers.Default) {
    AppSeedPalettes.prepare(seedColorOf(biasCoverSeedTowardBlue(coverSeedHex)))
}

@Composable
internal fun PlaybackCoverSeedEffect(
    visual: AppPlaybackVisual,
    coverArtRefreshToken: Int,
    nowPlaying: AppNowPlayingState,
    prefs: NeriAppPreferences,
    offlineModeState: State<Boolean>,
    context: Context,
    coverArtImageLoader: ImageLoader
) {
    val playbackVisualCoverUrl = visual.coverUrl
    val currentSongVisualKey = visual.songVisualKey
    var coverSeed by visual.coverSeedState
    val latestPlaybackVisualCoverUrl by rememberUpdatedState(playbackVisualCoverUrl)
    val latestPlaybackSongKey by rememberUpdatedState(currentSongVisualKey)
    LaunchedEffect(
        playbackVisualCoverUrl,
        currentSongVisualKey,
        coverArtRefreshToken,
        nowPlaying.show,
        prefs.dynamicColorEnabled,
        offlineModeState.value
    ) {
        if (!prefs.dynamicColorEnabled) {
            coverSeed = null
            return@LaunchedEffect
        }
        if (playbackVisualCoverUrl.isNullOrBlank()) {
            delay(PLAYBACK_COVER_SEED_GRACE_MS.milliseconds)
            if (
                latestPlaybackVisualCoverUrl.isNullOrBlank() &&
                latestPlaybackSongKey == currentSongVisualKey
            ) {
                coverSeed = null
            }
            return@LaunchedEffect
        }
        val cachedSample = CoverArtColorCache.peek(playbackVisualCoverUrl)
        currentCoroutineContext().ensureActive()
        if (
            cachedSample != null &&
            latestPlaybackVisualCoverUrl == playbackVisualCoverUrl &&
            latestPlaybackSongKey == currentSongVisualKey
        ) {
            coverSeed = PlaybackCoverSeed(
                coverUrl = playbackVisualCoverUrl,
                seedHex = cachedSample.seedHex,
                songKey = currentSongVisualKey
            )
        }

        if (nowPlaying.show && isRemoteImageSource(playbackVisualCoverUrl)) {
            coverArtImageLoader.enqueue(
                offlineCachedImageRequest(
                    context = context,
                    data = playbackVisualCoverUrl,
                    sizePx = 256,
                    allowHardware = false,
                    offlineMode = offlineModeState.value
                )
            )
        }

        val warmupDelayMillis = resolveCoverSeedWarmupDelayMillis(
            showNowPlaying = nowPlaying.show,
            dynamicColorEnabled = prefs.dynamicColorEnabled,
            hasCachedSample = cachedSample != null
        )
        if (warmupDelayMillis > 0L) {
            delay(warmupDelayMillis.milliseconds)
        }

        val loadedSample = CoverArtColorCache.preload(context, playbackVisualCoverUrl, offlineModeState.value)
            ?.also { preparePalette(it.seedHex) }
        currentCoroutineContext().ensureActive()
        if (
            latestPlaybackVisualCoverUrl == playbackVisualCoverUrl &&
            latestPlaybackSongKey == currentSongVisualKey
        ) {
            coverSeed = resolveLoadedPlaybackCoverSeed(
                previous = coverSeed,
                coverUrl = playbackVisualCoverUrl,
                songKey = currentSongVisualKey,
                loadedSeedHex = loadedSample?.seedHex
            )
        }
    }
}
