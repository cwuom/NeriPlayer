package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkOwner
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.runtime.service.MediaSessionPlaybackStateThrottler
import moe.ouom.neriplayer.core.player.runtime.service.buildMediaSessionControlFingerprint
import moe.ouom.neriplayer.core.player.service.notification.ServiceWidgetInputs
import moe.ouom.neriplayer.core.player.service.notification.StatusBarLyricNotificationState
import moe.ouom.neriplayer.core.player.service.notification.favoriteActionIcon
import moe.ouom.neriplayer.core.player.service.notification.favoriteActionTitle
import moe.ouom.neriplayer.core.player.service.notification.floatingLyricsActionIcon
import moe.ouom.neriplayer.core.player.service.notification.floatingLyricsActionTitle
import moe.ouom.neriplayer.core.player.service.notification.resolveFloatingLyricsExternalTargetEnabled
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationSnapshot
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationText
import moe.ouom.neriplayer.core.player.service.notification.servicePlaybackWidgetState
import moe.ouom.neriplayer.core.player.service.notification.shouldAllowExternalFavoriteToggle
import moe.ouom.neriplayer.core.player.service.notification.shouldUpdateServicePlaybackWidget
import moe.ouom.neriplayer.core.player.service.notification.shouldUseInteractiveFavoriteIntent
import android.app.Notification
import android.content.Intent
import android.media.AudioAttributes
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.support.v4.media.session.PlaybackStateCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import moe.ouom.neriplayer.core.player.presentation.widget.playbackWidgetPresentationChanged
import moe.ouom.neriplayer.core.player.presentation.widget.playbackWidgetProgressRefreshBucket
import moe.ouom.neriplayer.core.player.presentation.widget.shouldPartiallyUpdatePlaybackWidgetProgress
import moe.ouom.neriplayer.core.player.service.car.carQueueItemId
import moe.ouom.neriplayer.core.player.service.car.CAR_ACTION_TOGGLE_SHUFFLE
import moe.ouom.neriplayer.core.player.service.car.CAR_ACTION_CYCLE_REPEAT
import moe.ouom.neriplayer.core.player.service.car.ucarCollectTarget
import moe.ouom.neriplayer.core.player.service.car.ucarRequestedCollectState
import moe.ouom.neriplayer.core.player.service.car.ucarCollectState
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationTitle
import moe.ouom.neriplayer.data.local.media.displayArtist

// 变速时计时器停走，给后台进度回调留出余量，避免两次刷新相隔超过 15 秒
private const val VARIABLE_SPEED_WIDGET_INTERVAL_MS = 10_000L

// 位置和按倍速推算的差出这么多，就是拖动过进度
private const val WIDGET_POSITION_JUMP_MS = 2_000L

internal data class PlaybackNotificationSnapshot(
    val songKey: String?,
    val title: String,
    val text: String,
    val isTransportActive: Boolean,
    val isPlaybackControlPlaying: Boolean,
    val isAudioRouteMuted: Boolean,
    val isFavorite: Boolean,
    val requiresInteractiveFavoriteConfirmation: Boolean,
    val largeIconReady: Boolean,
    val coverSource: String?,
    val statusBarLyricState: StatusBarLyricNotificationState,
    val floatingLyricsEnabled: Boolean,
)

internal data class PlaybackMetadataSnapshot(
    val songKey: String?,
    val title: String,
    val artist: String,
    val album: String?,
    val displayTitle: String,
    val displaySubtitle: String,
    val displayDescription: String?,
    val durationMs: Long,
    val coverSource: String?,
    val largeIconReady: Boolean,
    val mediaId: String? = null,
    val trackNumber: Long = 0L,
    val numTracks: Long = 0L,
    val artworkUri: String? = null,
    val colorOsLyricInfo: String? = null,
    /** UCar 车联宿主的收藏状态，null 表示当前曲目不能从外部界面收藏 */
    val ucarCollectState: String? = null,
)

internal fun resolveServicePlaybackState(snapshot: PlaybackServicePlaybackSnapshot): Int = when {
    snapshot.buffering -> PlaybackState.STATE_BUFFERING
    snapshot.enginePlaying -> PlaybackState.STATE_PLAYING
    !snapshot.playerSongPresent && snapshot.song != null && snapshot.roomPlaying ->
        PlaybackState.STATE_BUFFERING
    else -> PlaybackState.STATE_PAUSED
}

internal fun servicePlaybackPositionMs(snapshot: PlaybackServicePlaybackSnapshot): Long =
    if (!snapshot.playerSongPresent && snapshot.song != null) snapshot.roomPositionMs
    else snapshot.playerPositionMs

internal fun servicePlaybackSpeed(state: Int, snapshot: PlaybackServicePlaybackSnapshot): Float =
    if (state == PlaybackState.STATE_PLAYING) snapshot.playbackSpeed else 0.0f

internal fun servicePlaybackControlPlaying(snapshot: PlaybackServicePlaybackSnapshot): Boolean =
    snapshot.enginePlaying || (snapshot.buffering && snapshot.playbackControlPlaying)

internal fun mediaSessionPlaybackActions(): Long =
    PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_SKIP_TO_NEXT or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
        PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or
        PlaybackState.ACTION_PLAY_FROM_SEARCH or
        PlaybackState.ACTION_PREPARE or
        PlaybackState.ACTION_PREPARE_FROM_MEDIA_ID or
        PlaybackState.ACTION_PREPARE_FROM_SEARCH or
        PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM or
        // 系统没有随机和循环的操作位，支持库控制器按这两位判断能不能设置
        PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE or
        PlaybackStateCompat.ACTION_SET_REPEAT_MODE

internal fun serviceFavoriteControlFingerprint(canToggleFavorite: Boolean, favorite: Boolean): Int = when {
    !canToggleFavorite -> 0
    favorite -> 2
    else -> 1
}

private data class PreparedServiceNotification(
    val snapshot: PlaybackNotificationSnapshot,
    val renderInputs: PlaybackServiceNotificationRenderInputs,
)

internal class PlaybackServicePresentationOwner(
    private val source: PlaybackServicePresentationSource,
    private val port: PlaybackServicePresentationPort,
    private val artwork: PlaybackArtworkOwner,
    private val scope: CoroutineScope,
) {
    private val playbackStateThrottler = MediaSessionPlaybackStateThrottler()
    private val notificationPublication = PlaybackNotificationPublicationOwner(scope, port, ::withShareUrl)
    private var lastMetadataSnapshot: PlaybackMetadataSnapshot? = null
    /** 当前发布了 UCar 收藏键的曲目，车联宿主的收藏请求只对这首歌生效 */
    private var ucarCollectSongKey: String? = null
    // 上次发布 metadata 时的音频路由, 用于检测路由变化
    private var lastMetadataAudioDeviceType: Int? = null
    // 队列当前项的覆盖值, 蓝牙输出下跟随歌词; 非蓝牙输出时为 null
    private var queueOverrideTitle: String? = null
    private var queueOverrideSubtitle: String? = null
    // 已发布到会话队列的内容, 用于跳过重复发布
    private var lastPublishedQueueTitle: String? = null
    private var lastPublishedQueueSubtitle: String? = null
    private var lastPublishedQueueSongs: List<SongItem>? = null
    private var lastPublishedQueueIndex = -1
    private var lastPublishedQueueSession: Any? = null
    // 会话拒收过位图的封面, 同一封面后续只发布 URI, 避免每行歌词都重复失败的 Binder 事务
    private var rejectedArtworkCoverSource: String? = null
    private var metadataFailureLogged = false
    private var queueFailureLogged = false
    private var lyricNotificationRepostPending = false
    private var lastWidgetState: PlaybackWidgetState? = null
    private var lastWidgetPositionBucket = -1L
    private var lastWidgetElapsedBucket = -1L
    private var lastWidgetPositionMs = 0L
    private var lastWidgetElapsedMs = 0L
    private var favoriteSongKeys: Set<String> = emptySet()
    private var bluetoothMode = BluetoothMetadataMode.SongAndLyrics
    private var metadataModeJob: Job? = null
    private var playbackModesJob: Job? = null
    private var lastActiveQueueItemId = MediaSession.QueueItem.UNKNOWN_ID.toLong()
    private val carArtwork = CarArtworkPublicationOwner(scope, port) {
        invalidateMetadataSnapshot()
        updateMetadata()
    }

    fun initializeSession(callback: MediaSession.Callback) {
        port.initializeSession(callback)
        // 新会话没有任何播放状态和元数据；释放期间晚到的更新可能又写回了旧快照，这里再清一次
        resetPublishedSessionState()
        metadataModeJob?.cancel()
        metadataModeJob = scope.launch {
            source.bluetoothMetadataModes().collect { mode ->
                bluetoothMode = mode
                updateMetadata()
            }
        }
        // 应用内切换随机或循环时也要通知车机，新会话先补发一次当前值
        playbackModesJob?.cancel()
        playbackModesJob = scope.launch { source.playbackModes().collect(port::setPlaybackModes) }
    }

    fun sessionOrNull(): MediaSession? = port.sessionOrNull()

    fun audioAttributes(): AudioAttributes = port.audioAttributes()

    fun releaseSessionAfterForegroundFailure(reason: String) {
        stopNotificationUpdates()
        resetPublishedSessionState()
        port.releaseSessionAfterForegroundFailure(reason)
    }

    fun releaseSessionForDestroy() {
        stopNotificationUpdates()
        resetPublishedSessionState()
        port.releaseSessionForDestroy()
    }

    /** 会话被释放或重建后, 已发布的播放状态、队列和元数据去重快照作废, 新会话要重新下发。 */
    private fun resetPublishedSessionState() {
        playbackStateThrottler.reset()
        lastActiveQueueItemId = MediaSession.QueueItem.UNKNOWN_ID.toLong()
        lastMetadataSnapshot = null
        ucarCollectSongKey = null
        lastPublishedQueueSession = null
        lastPublishedQueueTitle = null
        lastPublishedQueueSubtitle = null
        lastPublishedQueueSongs = null
        lastPublishedQueueIndex = -1
    }

    fun stopNotificationUpdates() = notificationPublication.cancel()

    fun buildBootstrapNotification(): Notification = port.buildBootstrapNotification()

    fun buildNotification(
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ): Notification = port.buildNotification(withShareUrl(prepareNotification(lyricState, floatingLyricsEnabled).renderInputs))

    fun dispatchMediaButtonIntent(intent: Intent?) = port.dispatchMediaButtonIntent(intent)

    fun isPlaybackControlPlaying(): Boolean = servicePlaybackControlPlaying(source.playback())

    fun invalidateMetadataSnapshot() {
        lastMetadataSnapshot = null
    }

    fun resetFavoriteSongKeys() {
        favoriteSongKeys = emptySet()
    }

    fun applyFloatingLyricsExternalAction(currentEnabled: Boolean, legacyHideAction: Boolean) {
        val target = resolveFloatingLyricsExternalTargetEnabled(currentEnabled, legacyHideAction)
        scope.launch { persistFloatingLyricsEnabled(target) }
    }

    private suspend fun persistFloatingLyricsEnabled(enabled: Boolean) {
        runCatching { source.setFloatingLyricsEnabled(enabled) }
            .onFailure { NPLogger.e("NERI-APS", "Failed to persist floating lyrics toggle from external surface", it) }
    }

    fun refreshFavoriteSongKeys(): Boolean {
        val previous = favoriteSongKeys
        val updated = source.favoriteSongKeys()
        favoriteSongKeys = updated
        val currentSong = source.playback().song
        return isFavoriteSong(currentSong, previous) != isFavoriteSong(currentSong, updated)
    }

    fun canToggleFavorite(song: SongItem?): Boolean = shouldAllowExternalFavoriteToggle(
        localPlaylistsReady = source.localPlaylistsReady(),
        hasCurrentSong = song != null,
        requiresInteractiveConfirmation = requiresInteractiveFavoriteConfirmation(song),
    )

    fun updateNotification(
        force: Boolean,
        foregroundStarted: Boolean,
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ) {
        if (!foregroundStarted) {
            stopNotificationUpdates()
            return
        }
        val prepared = prepareNotification(lyricState, floatingLyricsEnabled)
        updateWidget(force = false, floatingLyricsEnabled = floatingLyricsEnabled)
        notificationPublication.publish(prepared.snapshot, prepared.renderInputs, force)
    }

    private fun withShareUrl(inputs: PlaybackServiceNotificationRenderInputs): PlaybackServiceNotificationRenderInputs =
        inputs.copy(shareUrl = inputs.song?.let(source::shareUrl))

    private fun prepareNotification(
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ): PreparedServiceNotification {
        val playback = source.playback()
        val song = playback.song
        val artworkSnapshot = artwork.snapshotFor(song)
        val playbackControlPlaying = servicePlaybackControlPlaying(playback)
        val written = PlayerModSignals.nowPlayingText.value?.takeIf { it.songKey == song?.stableKey() }
        val title = written?.title ?: serviceNotificationTitle(song)
        val text = notificationText(song, written?.subtitle)
        val favorite = isFavoriteSong(song)
        val interactiveFavorite = requiresInteractiveFavoriteConfirmation(song)
        val snapshot = serviceNotificationSnapshot(
            song = song,
            text = text,
            transportActive = playback.transportActive,
            playbackControlPlaying = playbackControlPlaying,
            audioRouteMuted = playback.audioRouteMuted,
            isFavorite = favorite,
            interactiveFavorite = interactiveFavorite,
            artwork = artworkSnapshot,
            lyricState = lyricState,
            floatingLyricsEnabled = floatingLyricsEnabled,
            title = title,
        )
        val renderInputs = PlaybackServiceNotificationRenderInputs(
            song = song,
            text = text,
            audioRouteMuted = playback.audioRouteMuted,
            playbackControlPlaying = playbackControlPlaying,
            favorite = favorite,
            interactiveFavorite = interactiveFavorite,
            floatingLyricsEnabled = floatingLyricsEnabled,
            lyricState = lyricState,
            artwork = artworkSnapshot.notificationBitmap,
            shareUrl = null,
            title = title,
        )
        return PreparedServiceNotification(snapshot, renderInputs)
    }

    fun updateWidget(force: Boolean, floatingLyricsEnabled: Boolean) {
        if (!port.hasInstalledWidgets()) return
        val playback = source.playback()
        val state = widgetState(playback, floatingLyricsEnabled)
        if (!shouldUpdateServicePlaybackWidget(force, lastWidgetState, state)) return
        lastWidgetState = state
        val snapshot = artwork.snapshotFor(playback.song)
        val widgetArtwork = snapshot.mediaBitmap.takeIf { snapshot.mediaReady } ?: snapshot.notificationBitmap
        port.publishWidget(state, widgetArtwork)
    }

    fun shouldRefreshWidgetProgress(positionMs: Long): Boolean {
        // 变速时也记住媒体位置，恢复原速后同一段进度不必再发一次
        val positionBucket = playbackWidgetProgressRefreshBucket(positionMs)
        val moved = positionBucket != lastWidgetPositionBucket
        lastWidgetPositionBucket = positionBucket
        val elapsedMs = port.elapsedRealtime()
        val movedMs = positionMs - lastWidgetPositionMs
        val passedMs = elapsedMs - lastWidgetElapsedMs
        lastWidgetPositionMs = positionMs
        lastWidgetElapsedMs = elapsedMs
        val widget = lastWidgetState ?: return moved
        if (!widget.isPlaying || widget.playbackSpeed == 1f) return moved
        val elapsedBucket = elapsedMs / VARIABLE_SPEED_WIDGET_INTERVAL_MS
        val due = elapsedBucket != lastWidgetElapsedBucket
        lastWidgetElapsedBucket = elapsedBucket
        return due || abs(movedMs - passedMs * widget.playbackSpeed) > WIDGET_POSITION_JUMP_MS
    }

    fun updateWidgetProgress(floatingLyricsEnabled: Boolean) {
        if (!port.hasInstalledWidgets()) return
        val state = widgetState(source.playback(), floatingLyricsEnabled)
        if (playbackWidgetPresentationChanged(lastWidgetState, state)) {
            updateWidget(force = true, floatingLyricsEnabled = floatingLyricsEnabled)
            return
        }
        if (!shouldPartiallyUpdatePlaybackWidgetProgress(lastWidgetState, state)) return
        port.publishWidgetProgress(state)
    }

    /**
     * 原生 SystemUI 只在通知重新发布时读取会话元数据, 歌词行变化后需要重发通知才能刷新;
     * 熄屏时只记下待刷新, 亮屏后补发一次。Flyme 状态栏歌词已按行重建通知, 不重复发布。
     */
    fun refreshLyricMetadata(
        screenInteractive: Boolean,
        foregroundStarted: Boolean,
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ) {
        if (!updateMetadata() || lyricState.enabled) return
        if (!screenInteractive) {
            lyricNotificationRepostPending = true
            return
        }
        repostNotificationForLyrics(foregroundStarted, lyricState, floatingLyricsEnabled)
    }

    fun onScreenInteractive(
        foregroundStarted: Boolean,
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ) {
        if (!lyricNotificationRepostPending) return
        repostNotificationForLyrics(foregroundStarted, lyricState, floatingLyricsEnabled)
    }

    private fun repostNotificationForLyrics(
        foregroundStarted: Boolean,
        lyricState: StatusBarLyricNotificationState,
        floatingLyricsEnabled: Boolean,
    ) {
        lyricNotificationRepostPending = false
        updateNotification(true, foregroundStarted, lyricState, floatingLyricsEnabled)
    }

    /** @return 是否向媒体会话发布了新的元数据快照 */
    fun updateMetadata(): Boolean = updateMetadata(null)

    /**
     * @param bluetoothTranslationOverride 翻译开关的已知新值。
     * 开关变化时收集器拿到的就是这个新值, 直接用它算 metadata,
     * 不必等 PlayerManager 的状态被另一个收集器同步过来。
     * @return 是否向媒体会话发布了新的元数据快照
     */
    fun updateMetadata(bluetoothTranslationOverride: Boolean?): Boolean {
        val playback = source.playback()
        val song = playback.song
        val artworkSnapshot = artwork.observe(song)
        val metadataInputs = source.metadata()
        val text = serviceMetadataText(
            song = song,
            payload = metadataInputs.payload,
            audioDeviceType = metadataInputs.audioDeviceType,
            forceSendLyrics = metadataInputs.forceSendLyrics,
            bluetoothOutputConnected = metadataInputs.bluetoothOutputConnected,
            mode = bluetoothMode,
            normalAlbum = metadataInputs.album,
            colorOsLyricsEnabled = metadataInputs.colorOsLyricsEnabled,
            bluetoothTranslationEnabled = bluetoothTranslationOverride
                ?: metadataInputs.bluetoothTranslationEnabled,
        ).rewrittenByMods(PlayerModSignals.nowPlayingText.value, song?.stableKey(), metadataInputs.colorOsLyricsEnabled)
        val snapshot = serviceMetadataSnapshot(
            song, text, artworkSnapshot, playback.queue.size, playback.queueIndex,
            carArtwork.observe(song, artworkSnapshot),
            serviceMetadataMediaId(song, playback.queue, playback.queueIndex),
            metadataInputs.colorOsLyricInfo.takeIf { metadataInputs.colorOsLyricsEnabled },
            ucarCollectState(canCollectFromCarHost(playback, canToggleFavorite(song)), isFavoriteSong(song)),
        )
        // 音频路由变化时 metadata 内容可能不变, 但队列当前项要不要跟随歌词取决于路由,
        // 所以路由变化要重新对齐一次队列。
        val routeChanged = metadataInputs.audioDeviceType != lastMetadataAudioDeviceType
        lastMetadataAudioDeviceType = metadataInputs.audioDeviceType
        // 内容相同而不重发时宿主看到的仍是这首歌，所以在去重之前更新
        rememberUcarCollectSong(song, snapshot.ucarCollectState)
        if (snapshot == lastMetadataSnapshot && !routeChanged) return false
        lastMetadataSnapshot = snapshot
        // 队列要先于 metadata 发布: AOSP 蓝牙栈用队列当前项的 title/artist 判断 metadata
        // 是否已同步, 不一致时会把这次更新拖进 2 秒超时, 期间的歌词都被丢弃。
        syncCarQueueCurrentItem(
            snapshot = snapshot,
            queue = playback.queue,
            queueIndex = playback.queueIndex,
            audioDeviceType = metadataInputs.audioDeviceType,
        )
        publishMetadata(snapshot, artworkSnapshot)
        return true
    }

    /**
     * 蓝牙输出时, 让会话队列当前项与 metadata 的 TITLE/ARTIST 保持一致。
     *
     * AOSP 蓝牙栈 MediaPlayerWrapper.isMetadataSynced() 比较队列当前项与当前 metadata 的
     * title/artist, 不一致时走 CALLBACK_TIMEOUT_MS(2 秒) 超时路径, 期间的所有 metadata 更新
     * 都被丢弃。
     */
    private fun syncCarQueueCurrentItem(
        snapshot: PlaybackMetadataSnapshot,
        queue: List<SongItem>,
        queueIndex: Int,
        audioDeviceType: Int?,
    ) {
        val bluetoothRoute = audioDeviceType != null && isBluetoothOutputType(audioDeviceType)
        if (!bluetoothRoute) {
            restoreCarQueueAfterLeavingBluetooth(queue, queueIndex)
            return
        }
        // 队列当前项跟随 metadata 的实际写入值
        // 队列发布失败不能挡住 metadata, 否则歌词这一行就彻底丢了。
        runCatching {
            publishCarQueue(
                songs = queue,
                selectedIndex = queueIndex,
                currentItemTitleOverride = snapshot.title,
                currentItemSubtitleOverride = snapshot.artist,
            )
        }.onFailure { failure ->
            logQueueFailureOnce("failed to sync media session queue current item", failure)
        }
    }

    /**
     * 离开蓝牙后要把队列当前项恢复成歌名/歌手, 否则会话里残留着上一行歌词,
     * 控制器看到的内容与随后发布的普通 metadata 不一致。
     */
    private fun restoreCarQueueAfterLeavingBluetooth(queue: List<SongItem>, queueIndex: Int) {
        val hadOverride = queueOverrideTitle != null || queueOverrideSubtitle != null
        queueOverrideTitle = null
        queueOverrideSubtitle = null
        if (!hadOverride) return
        runCatching {
            publishCarQueue(
                songs = queue,
                selectedIndex = queueIndex,
            )
        }.onFailure { failure ->
            logQueueFailureOnce("failed to restore media session queue after leaving bluetooth", failure)
        }
    }

    /**
     * 发布会话队列。队列当前项的标题在蓝牙输出下要跟随歌词, 这里统一持有覆盖值,
     * 避免其它路径(换歌、队列变化)把当前项覆盖回歌名。
     */
    fun publishCarQueue(
        songs: List<SongItem>,
        selectedIndex: Int,
        currentItemTitleOverride: String? = null,
        currentItemSubtitleOverride: String? = null,
    ) {
        val title = currentItemTitleOverride ?: queueOverrideTitle
        val subtitle = currentItemSubtitleOverride ?: queueOverrideSubtitle
        val session = port.sessionIdentity()
        resetPublishedQueueIfSessionChanged(session)
        if (isPublishedQueueUnchanged(title, subtitle, songs, selectedIndex)) return
        // 覆盖值在发布前就要记住: 发布失败时 lastPublishedQueue* 不更新, 下一次队列变化
        // 会用这份最新的期望覆盖值重试, 否则会拿旧值重新下发, 队列又和 metadata 对不上。
        queueOverrideTitle = title
        queueOverrideSubtitle = subtitle
        port.setQueue(
            songs = songs,
            selectedIndex = selectedIndex,
            currentItemTitleOverride = title,
            currentItemSubtitleOverride = subtitle,
        )
        lastPublishedQueueSession = session
        lastPublishedQueueTitle = title
        lastPublishedQueueSubtitle = subtitle
        lastPublishedQueueSongs = songs
        lastPublishedQueueIndex = selectedIndex
    }

    /** 换了会话, 队列要重新下发, 去重状态要跟着清掉 */
    private fun resetPublishedQueueIfSessionChanged(session: Any?) {
        if (session == null || session === lastPublishedQueueSession) return
        lastPublishedQueueSongs = null
        lastPublishedQueueIndex = -1
        lastPublishedQueueTitle = null
        lastPublishedQueueSubtitle = null
    }

    /** 队列内容与当前项标题都没变就不用重复下发 */
    private fun isPublishedQueueUnchanged(
        title: String?,
        subtitle: String?,
        songs: List<SongItem>,
        selectedIndex: Int,
    ): Boolean =
        isPublishedCurrentItemUnchanged(title, subtitle) && isPublishedQueueUnchanged(songs, selectedIndex)

    /** 当前项标题和上次下发的一致 */
    private fun isPublishedCurrentItemUnchanged(title: String?, subtitle: String?): Boolean =
        title == lastPublishedQueueTitle && subtitle == lastPublishedQueueSubtitle

    /** 队列内容和选中位置和上次下发的一致 */
    private fun isPublishedQueueUnchanged(songs: List<SongItem>, selectedIndex: Int): Boolean =
        lastPublishedQueueSongs === songs && lastPublishedQueueIndex == selectedIndex

    private fun publishMetadata(snapshot: PlaybackMetadataSnapshot, artworkSnapshot: PlaybackArtworkSnapshot) {
        if (snapshot.coverSource == null || snapshot.coverSource != rejectedArtworkCoverSource) {
            val failure = runCatching { port.setMetadata(serviceMediaMetadata(snapshot, artworkSnapshot)) }
                .exceptionOrNull() ?: return
            rejectedArtworkCoverSource = snapshot.coverSource
            logMetadataFailureOnce("media session rejected artwork metadata, retry without bitmaps", failure)
        }
        runCatching { port.setMetadata(serviceMediaMetadata(snapshot, artworkSnapshot, includeBitmaps = false)) }
            .onFailure { failure ->
                lastMetadataSnapshot = null
                // 宿主看到的还是更早的曲目，不能把它的收藏请求算到这首没发布出去的歌上
                ucarCollectSongKey = null
                logMetadataFailureOnce("media session rejected metadata without bitmaps", failure)
            }
    }

    private fun logMetadataFailureOnce(message: String, failure: Throwable) {
        if (metadataFailureLogged) return
        metadataFailureLogged = true
        NPLogger.w("NERI-APS", message, failure)
    }

    private fun logQueueFailureOnce(message: String, failure: Throwable) {
        if (queueFailureLogged) return
        queueFailureLogged = true
        NPLogger.w("NERI-APS", message, failure)
    }

    fun updatePlaybackState(force: Boolean, floatingLyricsEnabled: Boolean) {
        val playback = source.playback()
        val state = resolveServicePlaybackState(playback)
        val positionMs = servicePlaybackPositionMs(playback)
        val speed = servicePlaybackSpeed(state, playback)
        val song = playback.song
        val favorite = isFavoriteSong(song)
        val canToggleFavorite = canToggleFavorite(song)
        val fingerprint = buildMediaSessionControlFingerprint(
            favoriteControlFingerprint = serviceFavoriteControlFingerprint(canToggleFavorite, favorite),
            floatingLyricsEnabled = floatingLyricsEnabled,
        )
        syncUcarCollectState(canCollectFromCarHost(playback, canToggleFavorite), favorite)
        val nowMs = port.elapsedRealtime()
        val activeQueueId = carQueueItemId(playback.queue, playback.queueIndex)
        if (activeQueueId == lastActiveQueueItemId &&
            !playbackStateThrottler.shouldDispatch(state, positionMs, speed, fingerprint, nowMs, force)) return
        port.setPlaybackState(buildPlaybackState(state, positionMs, speed, favorite, canToggleFavorite, floatingLyricsEnabled, activeQueueId))
        lastActiveQueueItemId = activeQueueId
        playbackStateThrottler.recordDispatch(state, positionMs, speed, fingerprint, nowMs)
    }

    /**
     * 收藏状态随播放状态一起刷新：收藏列表变化只触发播放状态更新，
     * 车联宿主读的是元数据里的收藏键，这里补发一次元数据让两边一致。
     */
    private fun syncUcarCollectState(canCollect: Boolean, favorite: Boolean) {
        val published = lastMetadataSnapshot ?: return
        if (published.ucarCollectState != ucarCollectState(canCollect, favorite)) updateMetadata()
    }

    /**
     * 收藏动作只能改播放器自己的当前曲目。一起听房间里只是展示出来的曲目不归播放器所有，
     * 不给它发布收藏键，否则宿主显示了按钮却点了没有反应。
     */
    private fun canCollectFromCarHost(playback: PlaybackServicePlaybackSnapshot, canToggleFavorite: Boolean): Boolean =
        canToggleFavorite && playback.playerSongPresent

    private fun rememberUcarCollectSong(song: SongItem?, publishedState: String?) {
        ucarCollectSongKey = if (publishedState == null) null else song?.stableKey()
    }

    /** 车联宿主的收藏请求：目标确定后把播放器当前曲目交给 [setFavorite]，写入的就是校验过的那首歌 */
    fun handleUcarCollect(extras: Bundle?, setFavorite: (SongItem, Boolean) -> Unit) {
        val playback = source.playback()
        val song = playback.song?.takeIf { playback.playerSongPresent } ?: return
        resolveUcarCollectTarget(song, extras)?.let { setFavorite(song, it) }
    }

    /**
     * 车联宿主的收藏按钮：按请求 [extras] 里的目标状态返回 [song] 应设成的收藏状态。
     * 请求不带曲目，只能认宿主当时看到的那一首：[song] 不是发布了收藏键的那首歌时
     * （请求排队期间已经切歌、收藏键还没发布或已撤下），以及无法识别的请求都返回 null，收藏保持不变。
     */
    fun resolveUcarCollectTarget(song: SongItem?, extras: Bundle?): Boolean? {
        if (song == null || song.stableKey() != ucarCollectSongKey) return null
        if (!canToggleFavorite(song)) return null
        return ucarCollectTarget(ucarRequestedCollectState(extras), isFavoriteSong(song))
    }

    /** [written] 是模组写的，写在歌手的位置 */
    private fun notificationText(song: SongItem?, written: String?): String {
        val timer = source.timer()
        return serviceNotificationText(song, timer.state, timer.remaining, port::localizedString, written ?: song?.displayArtist().orEmpty())
    }

    private fun isFavoriteSong(song: SongItem?, keys: Set<String> = favoriteSongKeys): Boolean {
        if (song == null) return false
        if (song.stableKey() in keys) return true
        val projected = FavoritesPlaylist.toSyncableSongOrNull(song) ?: return false
        return projected.stableKey() in keys
    }

    private fun requiresInteractiveFavoriteConfirmation(song: SongItem?): Boolean =
        shouldUseInteractiveFavoriteIntent(
            localPlaylistsReady = source.localPlaylistsReady(),
            hasCurrentSong = song != null,
            isFavorite = isFavoriteSong(song),
            isLocalSong = song?.let {
                source.isLocalSong(it) && FavoritesPlaylist.toSyncableSongOrNull(it) == null
            } == true,
        )

    private fun widgetState(
        playback: PlaybackServicePlaybackSnapshot,
        floatingLyricsEnabled: Boolean,
    ): PlaybackWidgetState {
        val song = playback.song
        return servicePlaybackWidgetState(ServiceWidgetInputs(
            song = song,
            playbackSpeed = if (DlnaCastManager.isCastingActive()) 1f else playback.playbackSpeed,
            playerSongPresent = playback.playerSongPresent,
            playerPositionMs = playback.playerPositionMs,
            roomPositionMs = playback.roomPositionMs,
            buffering = playback.buffering,
            enginePlaying = playback.enginePlaying,
            playbackControlPlaying = playback.playbackControlPlaying,
            roomPlaying = playback.roomPlaying,
            favorite = isFavoriteSong(song),
            canToggleFavorite = canToggleFavorite(song),
            floatingLyricsEnabled = floatingLyricsEnabled,
            artwork = artwork.snapshotFor(song),
            labels = port.widgetLabels(),
        ))
    }

    private fun buildPlaybackState(
        state: Int,
        positionMs: Long,
        speed: Float,
        favorite: Boolean,
        canToggleFavorite: Boolean,
        floatingLyricsEnabled: Boolean,
        activeQueueItemId: Long,
    ): PlaybackState {
        val builder = PlaybackState.Builder()
            .setActions(mediaSessionPlaybackActions())
            .setState(state, positionMs, speed)
            .setActiveQueueItemId(activeQueueItemId)
        if (canToggleFavorite) builder.addCustomAction(favoriteCustomAction(favorite))
        builder.addCustomAction(floatingLyricsCustomAction(floatingLyricsEnabled))
        builder.addCustomAction(CAR_ACTION_TOGGLE_SHUFFLE, port.localizedString(CoreCommonR.string.car_action_shuffle, null), CoreCommonR.drawable.round_shuffle_24)
        builder.addCustomAction(CAR_ACTION_CYCLE_REPEAT, port.localizedString(CoreCommonR.string.car_action_repeat, null), CoreCommonR.drawable.round_repeat_24)
        return builder.build()
    }

    private fun favoriteCustomAction(favorite: Boolean): PlaybackState.CustomAction =
        PlaybackState.CustomAction.Builder(
            AudioPlayerService.ACTION_TOGGLE_FAV,
            port.localizedString(favoriteActionTitle(favorite), null),
            favoriteActionIcon(favorite),
        ).build()

    private fun floatingLyricsCustomAction(enabled: Boolean): PlaybackState.CustomAction =
        PlaybackState.CustomAction.Builder(
            AudioPlayerService.ACTION_TOGGLE_FLOATING_LYRICS,
            port.localizedString(floatingLyricsActionTitle(enabled), null),
            floatingLyricsActionIcon(enabled),
        ).build()
}
