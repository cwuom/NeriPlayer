package moe.ouom.neriplayer.core.player.service

import android.app.Application
import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimeline
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot

internal interface PlaybackServicePlayerHost {
    val currentSongFlow: StateFlow<SongItem?>
    val currentQueueFlow: StateFlow<List<SongItem>>
    val playlistsFlow: StateFlow<List<LocalPlaylist>>
    val localPlaylistsReadyFlow: StateFlow<Boolean>
    val isPlayingFlow: StateFlow<Boolean>
    val playbackControlPlayingFlow: StateFlow<Boolean>
    val audioRouteMuteSuppressedFlow: StateFlow<Boolean>
    val playWhenReadyFlow: StateFlow<Boolean>
    val playerPlaybackStateFlow: StateFlow<Int>
    val playbackPositionFlow: StateFlow<Long>
    val playbackSoundStateFlow: StateFlow<PlaybackSoundState>
    val shuffleModeFlow: StateFlow<Boolean>
    val repeatModeFlow: StateFlow<Int>
    val currentAudioDeviceFlow: StateFlow<AudioDevice?>
    val bluetoothOutputConnectedFlow: StateFlow<Boolean>
    val sleepTimerStateFlow: StateFlow<SleepTimerState>
    val externalBluetoothLyricPayloadFlow: StateFlow<ExternalBluetoothLyricPayload>
    val externalBluetoothLyricLineFlow: StateFlow<String?>
    val colorOsLyricTimelineFlow: StateFlow<ColorOsLyricTimeline?>
    val colorOsLockscreenLyricsEnabledFlow: StateFlow<Boolean>
    val dynamicIslandLyricsEnabled: Boolean
    val externalBluetoothTranslationEnabled: Boolean

    val initialized: Boolean
    val initializationInProgress: Boolean
    val restoredPlaybackShouldResume: Boolean

    fun initializePreloadedRestoration(
        app: Application,
        startupPlaybackPreferences: PlaybackPreferenceSnapshot,
        restorationPreload: RestoredPlayerStatePreload,
    )

    fun scheduleRestoredPlaybackResume(
        scope: CoroutineScope,
        onSourceUnavailable: () -> Unit,
        onResumed: () -> Unit,
    ): Job

    fun scheduleRestoredLocalSourceValidation(scope: CoroutineScope, onSourceUnavailable: () -> Unit): Job
    fun scheduleStatePersist(positionMs: Long, shouldResumePlayback: Boolean, debounceMs: Long)
    fun scheduleStatePersist(debounceMs: Long)
    fun flushPlaybackStatsAsync(reason: String)
    fun suspendPlaybackForServiceRestart(reason: String)
    fun release()

    val localPlaylistsReady: Boolean
    val currentPlaylist: List<SongItem>
    fun currentQueueSnapshot(): PlayerQueueSnapshot
    fun hasItems(): Boolean
    fun shouldRunPlaybackServiceInForeground(): Boolean
    fun isTransportActive(): Boolean
    fun isTransportActiveWithoutInitialization(): Boolean
    fun isTransportBuffering(): Boolean
    fun formatSleepTimerRemainingForNotification(): String

    fun playFromQueue(index: Int)
    fun playPlaylist(songs: List<SongItem>, startIndex: Int)
    fun playLocalPlaylist(playlistId: Long, songs: List<SongItem>, startIndex: Int)
    fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean
    fun shouldIgnoreExternalPauseCommand(source: String): Boolean
    fun play()
    fun pause()
    fun togglePlayPause()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun restoreAudioRouteMute()
    fun toggleCurrentFavorite()
    /** 把 [song] 设为指定收藏状态，重复调用结果不变；写入的就是这首歌，不受随后切歌影响 */
    fun setFavorite(song: SongItem, favorite: Boolean)
    fun setShuffle(enabled: Boolean)
    fun cycleRepeatMode()
    fun setRepeatMode(repeatMode: Int)
    fun handleAudioBecomingNoisy(): Boolean
    fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean
    fun updateLiveUpdateArtwork(song: SongItem, artwork: Bitmap?, coverSource: String?)

    val usbExclusiveAppInForeground: Boolean
    val usbExclusivePlaybackEnabled: Boolean
    val usbExclusiveFloatingKeepAliveEnabled: Boolean
    fun isUsbExclusivePlaybackActiveForForegroundService(): Boolean
    fun stopPlaybackAfterUsbExclusiveNativeFailure(reason: String)
    fun scheduleUsbExclusivePlaybackResumeAfterDeviceAttach(reason: String)
    fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean
}
