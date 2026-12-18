package moe.ouom.neriplayer.core.player.service

import android.app.Application
import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot

internal object PlayerManagerPlaybackServiceHostPort : PlaybackServicePlayerHost {
    override val currentSongFlow get() = PlayerManager.currentSongFlow
    override val currentQueueFlow get() = PlayerManager.currentQueueFlow
    override val playlistsFlow get() = PlayerManager.playlistsFlow
    override val localPlaylistsReadyFlow get() = PlayerManager.localPlaylistsReadyFlow
    override val isPlayingFlow get() = PlayerManager.isPlayingFlow
    override val playbackControlPlayingFlow get() = PlayerManager.playbackControlPlayingFlow
    override val audioRouteMuteSuppressedFlow get() = PlayerManager.audioRouteMuteSuppressedFlow
    override val playWhenReadyFlow get() = PlayerManager.playWhenReadyFlow
    override val playerPlaybackStateFlow get() = PlayerManager.playerPlaybackStateFlow
    override val playbackPositionFlow get() = PlayerManager.playbackPositionFlow
    override val playbackSoundStateFlow get() = PlayerManager.playbackSoundStateFlow
    override val shuffleModeFlow get() = PlayerManager.shuffleModeFlow
    override val currentAudioDeviceFlow get() = PlayerManager.currentAudioDeviceFlow
    override val bluetoothOutputConnectedFlow get() = PlayerManager.nowPlaying.bluetoothOutputConnected
    override val sleepTimerStateFlow get() = PlayerManager.sleepTimerManager.timerState
    override val externalBluetoothLyricPayloadFlow get() = PlayerManager.externalBluetoothLyricPayloadFlow
    override val externalBluetoothLyricLineFlow get() = PlayerManager.externalBluetoothLyricLineFlow
    override val colorOsLyricTimelineFlow get() = PlayerManager.colorOsLyricTimelineFlow
    override val colorOsLockscreenLyricsEnabledFlow
        get() = PlayerManager.playerPreferences.colorOsLockscreenLyricsEnabledFlow
    override val dynamicIslandLyricsEnabled
        get() = PlayerManager.playerPreferences.lyricOutput.dynamicIslandLyricsEnabled
    override val externalBluetoothTranslationEnabled
        get() = PlayerManager.playerPreferences.lyricOutput.externalBluetoothTranslationEnabled

    override val initialized get() = PlayerManager.initialized
    override val initializationInProgress get() = PlayerManager.initializationInProgress
    override val restoredPlaybackShouldResume get() = PlayerManager.playbackResume.restoredShouldResume

    override fun initializePreloadedRestoration(
        app: Application,
        startupPlaybackPreferences: PlaybackPreferenceSnapshot,
        restorationPreload: RestoredPlayerStatePreload,
    ) = PlayerManager.initializePreloadedRestoration(app, startupPlaybackPreferences, restorationPreload)

    override fun scheduleRestoredPlaybackResume(
        scope: CoroutineScope,
        onSourceUnavailable: () -> Unit,
        onResumed: () -> Unit,
    ) = PlayerManager.scheduleRestoredPlaybackResume(scope, onSourceUnavailable, onResumed)

    override fun scheduleRestoredLocalSourceValidation(scope: CoroutineScope, onSourceUnavailable: () -> Unit) =
        PlayerManager.scheduleRestoredLocalSourceValidation(scope, onSourceUnavailable)

    override fun scheduleStatePersist(positionMs: Long, shouldResumePlayback: Boolean, debounceMs: Long) =
        PlayerManager.scheduleStatePersist(positionMs, shouldResumePlayback, debounceMs)

    override fun scheduleStatePersist(debounceMs: Long) = PlayerManager.scheduleStatePersist(debounceMs = debounceMs)

    override fun flushPlaybackStatsAsync(reason: String) = PlayerManager.flushPlaybackStatsAsync(reason)
    override fun suspendPlaybackForServiceRestart(reason: String) =
        PlayerManager.suspendPlaybackForServiceRestart(reason)

    override fun release() = PlayerManager.release()

    override val localPlaylistsReady get() = PlayerManager.localPlaylistsReady
    override val currentPlaylist get() = PlayerManager.currentPlaylist
    override fun currentQueueSnapshot() = PlayerManager.currentQueueSnapshot()
    override fun hasItems() = PlayerManager.hasItems()
    override fun shouldRunPlaybackServiceInForeground() = PlayerManager.shouldRunPlaybackServiceInForeground()
    override fun isTransportActive() = PlayerManager.isTransportActive()
    override fun isTransportActiveWithoutInitialization() = PlayerManager.isTransportActiveWithoutInitialization()
    override fun isTransportBuffering() = PlayerManager.isTransportBuffering()
    override fun formatSleepTimerRemainingForNotification() =
        PlayerManager.sleepTimerManager.formatRemainingTimeForNotification()

    override fun playFromQueue(index: Int) = PlayerManager.playFromQueue(index)
    override fun playPlaylist(songs: List<SongItem>, startIndex: Int) = PlayerManager.playPlaylist(songs, startIndex)
    override fun playLocalPlaylist(playlistId: Long, songs: List<SongItem>, startIndex: Int) =
        PlayerManager.playLocalPlaylist(playlistId, songs, startIndex)

    override fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource) =
        PlayerManager.shouldBlockLocalSongSwitch(song, commandSource)

    override fun shouldIgnoreExternalPauseCommand(source: String) =
        PlayerManager.shouldIgnoreExternalPauseCommand(source)

    override fun play() = PlayerManager.play()
    override fun pause() = PlayerManager.pause()
    override fun togglePlayPause() = PlayerManager.togglePlayPause()
    override fun next() = PlayerManager.next()
    override fun previous() = PlayerManager.previous()
    override fun seekTo(positionMs: Long) = PlayerManager.seekTo(positionMs)
    override fun restoreAudioRouteMute() = PlayerManager.restoreAudioRouteMute()
    override fun toggleCurrentFavorite() = PlayerManager.toggleCurrentFavorite()
    override fun setFavorite(song: SongItem, favorite: Boolean) =
        PlayerManager.currentSongFavorites.setFavorite(song, favorite)
    override fun setShuffle(enabled: Boolean) = PlayerManager.setShuffle(enabled)
    override fun cycleRepeatMode() = PlayerManager.cycleRepeatMode()
    override val repeatModeFlow get() = PlayerManager.repeatModeFlow
    override fun setRepeatMode(repeatMode: Int) = PlayerManager.queueNavigation.setRepeatModeImpl(repeatMode)
    override fun handleAudioBecomingNoisy() = PlayerManager.handleAudioBecomingNoisy()
    override fun shouldMuteListenTogetherListenerForAudioRouteLoss() =
        PlayerManager.shouldMuteListenTogetherListenerForAudioRouteLoss()

    override fun updateLiveUpdateArtwork(song: SongItem, artwork: Bitmap?, coverSource: String?) =
        PlayerManager.externalLyricOutput.updateLiveUpdateArtwork(song, artwork, coverSource)

    override val usbExclusiveAppInForeground get() = PlayerManager.usbExclusiveAppInForeground
    override val usbExclusivePlaybackEnabled get() = PlayerManager.usbExclusivePlaybackEnabled
    override val usbExclusiveFloatingKeepAliveEnabled
        get() = PlayerManager.playerPreferences.output.usbExclusiveFloatingKeepAliveEnabled

    override fun isUsbExclusivePlaybackActiveForForegroundService() =
        PlayerManager.isUsbExclusivePlaybackActiveForForegroundService()

    override fun stopPlaybackAfterUsbExclusiveNativeFailure(reason: String) =
        PlayerManager.stopPlaybackAfterUsbExclusiveNativeFailure(reason)

    override fun scheduleUsbExclusivePlaybackResumeAfterDeviceAttach(reason: String) =
        PlayerManager.scheduleUsbExclusivePlaybackResumeAfterDeviceAttach(reason)

    override fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean) =
        PlayerManager.recoverUsbExclusivePlaybackIfUnhealthy(reason, forceRecovery)
}
