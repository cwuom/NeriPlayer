@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package moe.ouom.neriplayer.core.player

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
 * File: moe.ouom.neriplayer.core.player/PlayerManager
 * Updated: 2025/8/16
 */

import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.host.withSavedInfo
import moe.ouom.neriplayer.core.player.lifecycle.NeteaseInputFormat
import moe.ouom.neriplayer.core.player.lifecycle.settings.CacheAndQualitySettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.LyricSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.SoundSettingsObservers
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerLocalMetadataBaselinePort
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.debug.debugStackHint as formatPlaybackStackHint
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.core.player.url.PlayerManagerStoragePermissionEventsPort
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.usb.route.UsbRoutePlayerSnapshots
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.presentation.command.errorResId
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.audio.effects.PlayerManagerAudioEffectsPort
import moe.ouom.neriplayer.core.player.audio.output.PlaybackSoundOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearEstimate
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearOutcome
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerManagerRuntimeSessionPort
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.integration.lyrics.PlayerManagerLyriconLyricsLoader
import moe.ouom.neriplayer.lyrics.output.LyriconPlaybackOutput
import moe.ouom.neriplayer.core.player.media.LocalPlaybackMediaResolver
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.lyrics.output.PlayerManagerExternalLyricOutputPort
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimeline
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PreferredQualityKeys
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundConfig
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsRuntimeStats
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsProvider
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.core.player.policy.command.LocalRoomControlRestriction
import moe.ouom.neriplayer.core.player.policy.command.resolveLocalRoomControlRestriction
import moe.ouom.neriplayer.core.player.policy.storage.RestorableLocalMediaState
import moe.ouom.neriplayer.core.player.policy.usb.UsbAudioSinkReconfigurationSnapshot
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.PlayerCacheMediaPrefetcher
import moe.ouom.neriplayer.core.player.prefetch.PlayerManagerGenericUrlPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.PlayerManagerPrefetchCachePort
import moe.ouom.neriplayer.core.player.prefetch.PlayerManagerServerMediaPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.PlayerManagerYouTubePrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.ServerMediaPrefetcher
import moe.ouom.neriplayer.core.player.prefetch.YouTubePrefetchOwner
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.policy.command.shouldShowPauseButtonForPlaybackControls
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.playback.PlayerManagerPlaybackProgressPort
import moe.ouom.neriplayer.core.player.persistence.LocalSongAssetEmbedding
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStateSnapshot
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistenceSnapshot
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.timer.SleepTimerManager
import moe.ouom.neriplayer.core.player.url.cache.YOUTUBE_PLAYBACK_PREFER_M4A
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.usb.confirmation.UsbExclusiveLoudPlaybackConfirmation
import moe.ouom.neriplayer.core.player.usb.confirmation.UsbExclusiveLoudPlaybackConfirmationOwner
import moe.ouom.neriplayer.core.player.usb.confirmation.PlayerManagerUsbLoudPlaybackSnapshotPort
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbRouteTransitionOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSystemAudioRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbPlaybackRouteOwner
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRouteOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackIntent
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackOwner
import moe.ouom.neriplayer.core.player.watchdog.PlaybackProgressTicker
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlayerManagerRuntimeWatchdogPort
import moe.ouom.neriplayer.core.player.watchdog.PlayerManagerStartupWatchdogPort
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsetsOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.attempt.PlayerManagerPlaybackCandidatePort
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.localizedPlaybackString
import moe.ouom.neriplayer.core.player.playback.start.emitPlaybackCommand as emitLocalPlaybackCommand
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.playback.volume.PlayerManagerPlaybackVolumePort
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.ltw.PlayerManagerListenTogetherGatePort
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.state.ShuffleChoice

@Suppress("ObjectPropertyName", "ktlint:standard:property-naming")
object PlayerManager {
    const val BILI_SOURCE_TAG = PlaybackMediaItemFactory.BILI_SOURCE_TAG
    const val NETEASE_SOURCE_TAG = moe.ouom.neriplayer.data.model.SongSourceTags.NETEASE

    internal val engine = PlayerEngineHandles(mediaCacheMigrationScope = { ioScope })
    val initialized: Boolean get() = engine.initialized
    internal val initializationInProgress: Boolean get() = engine.initializationInProgress
    internal val application: Application get() = engine.application
    internal val player: ExoPlayer get() = engine.player
    internal val cache: Cache? get() = engine.cache
    internal val playbackMediaCacheOwner: moe.ouom.neriplayer.core.player.lifecycle.PlaybackMediaCacheOwner?
        get() = engine.playbackMediaCacheOwner
    internal val conditionalHttpFactory: ConditionalHttpDataSourceFactory? get() = engine.conditionalHttpFactory

    // Helper function to get localized string
    internal fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        localizedPlaybackString(application, resId, formatArgs)

    // 使用别名避免同名门面调用自身，并保留原有栈帧偏移
    internal fun debugStackHint(skipFrames: Int = 2, maxFrames: Int = 6): String =
        formatPlaybackStackHint(skipFrames, maxFrames, forwardingFrames = 1)

    internal val runtimeSession = PlayerRuntimeSession(PlayerManagerRuntimeSessionPort)
    internal val ioScope: CoroutineScope get() = runtimeSession.ioScope
    internal val mainScope: CoroutineScope get() = runtimeSession.mainScope
    internal val playbackStatsOwner: PlaybackStatsOwner get() = runtimeSession.playbackStatsOwner
    internal val usbExclusiveLivenessOwner: UsbExclusiveLivenessOwner get() = runtimeSession.usbExclusiveLivenessOwner
    internal val usbInterruptedPlaybackOwner: UsbInterruptedPlaybackOwner
        get() = runtimeSession.usbInterruptedPlaybackOwner
    internal val playbackProgressTicker = PlaybackProgressTicker()
    // 与 releaseMediaJobsAndLyrics 共用 PlayerManager 的监视器，释放与歌词同步互斥
    internal val externalLyricOutput = ExternalLyricOutputOwner(
        port = PlayerManagerExternalLyricOutputPort,
        monitor = this,
        lyricon = LyriconPlaybackOutput(
            loader = PlayerManagerLyriconLyricsLoader,
            stableKey = { it.stableKey() },
            sameIdentity = { song, currentSong -> currentSong?.sameIdentityAs(song) == true },
            isBiliCcSubtitleLyrics = { song -> PlayerLyricsProvider.isBiliCcOriginal(song) },
        ),
    )
    internal val playbackVolume = PlaybackVolumeOwner(PlayerManagerPlaybackVolumePort)
    internal val audioDeviceRouteOwner: AudioDeviceRouteOwner get() = runtimeSession.audioDeviceRouteOwner
    val audioRouteMuteSuppressedFlow: StateFlow<Boolean>
        get() = playbackVolume.audioRouteMuteSuppressedFlow
    internal val playbackSoundOwner: PlaybackSoundOwner get() = runtimeSession.playbackSoundOwner
    internal val audioEffectsOwner = AudioEffectsOwner(ioScope, PlayerManagerAudioEffectsPort)
    internal val playbackTransportOwner: PlaybackTransportOwner get() = runtimeSession.playbackTransportOwner
    internal val playbackProgressOwner = PlaybackProgressOwner(
        PlayerManagerPlaybackProgressPort,
        AppQueueSongIdentity::sameIdentity,
        SystemClock::elapsedRealtime
    )
    internal val lastRequiresPcmAudioProcessing: Boolean? get() = engine.lastRequiresPcmAudioProcessing
    internal val audioOffloadStallFallbackActive: Boolean get() = engine.audioOffloadStallFallbackActive
    internal val usbSinkRouteOwner: UsbSinkRouteOwner get() = runtimeSession.usbSinkRouteOwner
    internal val usbRouteTransitionOwner: UsbRouteTransitionOwner get() = runtimeSession.usbRouteTransitionOwner
    internal val usbSystemAudioRouteOwner: UsbSystemAudioRouteOwner get() = runtimeSession.usbSystemAudioRouteOwner
    internal val usbPlaybackRouteOwner: UsbPlaybackRouteOwner get() = runtimeSession.usbPlaybackRouteOwner
    internal val usbExclusiveInterruptedPlaybackIntent: UsbInterruptedPlaybackIntent?
        get() = usbInterruptedPlaybackOwner.intent
    internal val playbackQualityOwner: PlaybackQualityOwner get() = runtimeSession.playbackQualityOwner
    internal val listenTogetherGate = ListenTogetherPlaybackGate(PlayerManagerListenTogetherGatePort)

    internal val localRepo: LocalPlaylistRepository
        get() = LocalPlaylistRepository.getInstance(application)

    internal val stateFile: File get() = engine.stateFile
    internal val playbackStateFile: File get() = engine.playbackStateFile

    internal val playerPreferences = PlayerPreferencesOwner()

    /** 各平台的音质偏好, 供切换弹窗回显; 不能拿当前流实测档位充数, 否则只发得出低码率时会显示低档 */
    val preferredQualityKeys: StateFlow<PreferredQualityKeys>
        get() = playbackQualityOwner.preferredKeys
    internal val playbackFade = PlaybackFadePreferencesOwner()
    internal val playbackSoundConfig: PlaybackSoundConfig
        get() = playbackSoundOwner.config
    internal val playbackHighResolutionOutputEnabled: Boolean
        get() = playbackSoundOwner.highResolutionEnabled
    val preferWordTimedLyrics: Boolean
        get() = playerPreferences.lyricSource.preferWordTimedLyrics
    val defaultLyricSource: LyricSourcePreference
        get() = playerPreferences.lyricSource.defaultLyricSource
    internal val lyricDefaultOffsets = LyricSourceDefaultOffsetsOwner()
    val usbExclusivePlaybackEnabled: Boolean
        get() = playerPreferences.output.usbExclusivePlaybackEnabled
    internal val usbExclusiveAppInForeground: Boolean
        get() = usbExclusiveLivenessOwner.appInForeground

    internal val queueStore = PlayerQueueStateStore(AppQueueSongIdentity)
    internal val queueEdits = PlayerQueueEditOwner(AppQueueSongIdentity)
    internal val queueSessionBindings = PlayerQueueSessionBindings(queueStore)
    internal val currentPlaylist: List<SongItem>
        get() = queueStore.snapshot().playlist
    internal val currentIndex: Int
        get() = queueStore.snapshot().currentIndex

    internal fun selectQueueIndex(index: Int) {
        queueStore.select(index)
    }
    internal fun currentQueueSnapshot(): PlayerQueueSnapshot = queueStore.snapshot()

    internal fun publishCurrentQueue(
        playlist: List<SongItem>,
        currentIndex: Int,
        bumpDisplayRevision: Boolean = false
    ) {
        queueStore.publish(playlist, currentIndex)
        if (bumpDisplayRevision) bumpCurrentQueueDisplayRevision()
    }

    internal fun updateCurrentQueueSongs(
        transform: (List<SongItem>) -> List<SongItem>?
    ): PlayerQueueSnapshot? = queueStore.updatePlaylist(transform)

    internal fun updateCurrentQueue(
        bumpDisplayRevision: Boolean = false,
        transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?
    ): PlayerQueueSnapshot? {
        val updated = queueStore.update(transform)
        if (updated != null && bumpDisplayRevision) bumpCurrentQueueDisplayRevision()
        return updated
    }

    internal fun updateQueuedSong(
        song: SongItem,
        transform: (SongItem) -> SongItem?
    ): SongItem? = queueStore.updateSongMatching(song, transform)
    internal val shuffleRestorePlaylistReference: List<SongItem>?
        get() = queueStore.sessionSnapshot().shuffleRestore?.playlist

    internal val urlRefresh = PlaybackUrlRefreshState(URL_REFRESH_COOLDOWN_MS) { ioScope }
    internal val expeditedYouTubeSeekRecoveryPending: Boolean
        get() = playbackProgressOwner.expeditedYouTubeSeekRecoveryPending
    private val metadataMutations = SongMetadataMutations()
    internal val mutations get() = metadataMutations
    internal val statePersistClock = PlaybackStatePersistClock()
    internal val statePersistenceCoordinator = PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>()
    internal val statePersistenceWriter = PlaybackStateWriter()
    internal val playbackResume = PlaybackResumeOwner { requested: Boolean ->
        urlRefresh.cancelIfPlaybackIntentChanged(requested)
        syncPlaybackControlPlayingState()
    }
    internal val resumePlaybackRequested: Boolean
        get() = playbackResume.resumeRequested
    internal val listenTogetherSyncPlaybackRate: Float
        get() = playbackSoundOwner.listenTogetherSyncRate

    internal val nowPlaying = NowPlayingStateOwner()
    val currentSongFlow: StateFlow<SongItem?> = nowPlaying.currentSong
    val lyricsPreferenceRevisionFlow: StateFlow<Long>
        get() = playerPreferences.lyricsPreferenceRevisionFlow
    internal val playbackDemand = PlaybackDemandTracker()
    val currentQueueFlow: StateFlow<List<SongItem>> = queueStore.playlistFlow
    val currentQueueDisplayRevisionFlow: StateFlow<Long> = nowPlaying.queueDisplayRevision
    internal val playbackStatus = PlaybackStatusOwner()
    val isPlayingFlow: StateFlow<Boolean> = playbackStatus.isPlaying
    val playbackControlPlayingFlow: StateFlow<Boolean> = nowPlaying.playbackControlPlaying
    val playWhenReadyFlow: StateFlow<Boolean> = nowPlaying.playWhenReady
    val playerPlaybackStateFlow: StateFlow<Int> = nowPlaying.playerPlaybackState
    val playbackPositionFlow: StateFlow<Long> = playbackStatus.positionMs
    val playbackDurationFlow: StateFlow<Long>
        get() = playbackProgressOwner.duration
    val resumedPlaybackFlow get() = playbackProgressOwner.resumed
    val usbExclusivePlaybackPreparingFlow: StateFlow<Boolean> = nowPlaying.usbExclusivePlaybackPreparing
    val shuffleModeFlow: StateFlow<Boolean> = queueStore.shuffleModeFlow
    val repeatModeFlow: StateFlow<Int> = nowPlaying.repeatMode
    internal val repeatModeSetting: Int
        get() = nowPlaying.repeatModeSetting
    val currentAudioDeviceFlow: StateFlow<AudioDevice?> = nowPlaying.currentAudioDevice
    val externalBluetoothLyricLineFlow: StateFlow<String?>
        get() = externalLyricOutput.lyricLine
    internal val externalBluetoothLyricPayloadFlow: StateFlow<ExternalBluetoothLyricPayload>
        get() = externalLyricOutput.payload
    internal val colorOsLyricTimelineFlow: StateFlow<ColorOsLyricTimeline?>
        get() = externalLyricOutput.colorOsLyricTimeline
    internal val eventChannels = PlayerEventChannels()
    val playerEventFlow: SharedFlow<PlayerEvent> = eventChannels.playerEvents

    private val usbExclusiveLoudPlaybackConfirmationOwner = UsbExclusiveLoudPlaybackConfirmationOwner()
    val usbExclusiveLoudPlaybackConfirmationFlow:
        StateFlow<UsbExclusiveLoudPlaybackConfirmation?> =
        usbExclusiveLoudPlaybackConfirmationOwner.confirmationFlow

    val playbackCommandFlow: SharedFlow<PlaybackCommand> = eventChannels.playbackCommands
    val localControlVersion: StateFlow<Long> = eventChannels.localControlVersion
    val shuffleChoice: ShuffleChoice? get() = eventChannels.shuffleChoice
    /** 当前曲目的解析后媒体地址, 供恢复播放和错误恢复使用 */
    internal val currentMedia = CurrentPlaybackMediaOwner()
    val currentMediaUrlFlow: StateFlow<String?> = currentMedia.mediaUrl

    val currentPlaybackAudioInfoFlow: StateFlow<PlaybackAudioInfo?> = currentMedia.audioInfo

    val playbackSoundStateFlow: StateFlow<PlaybackSoundState>
        get() = playbackSoundOwner.state

    val audioEffectsSettingsFlow: StateFlow<AudioEffectsSettings>
        get() = audioEffectsOwner.settings
    val audioEffectsOutputFlow: StateFlow<AudioEffectsOutput>
        get() = audioEffectsOwner.output
    val audioEffectsStatsFlow: StateFlow<AudioEffectsRuntimeStats>
        get() = AudioEffectsRuntimeState.stats

    internal val localPlaylists = LocalPlaylistsMirror()
    val playlistsFlow: StateFlow<List<LocalPlaylist>> = localPlaylists.playlists
    val localPlaylistsReadyFlow: StateFlow<Boolean> = localPlaylists.ready
    internal val localPlaylistsReady: Boolean
        get() = localPlaylists.ready.value

    internal val mediaPrefetcher = PlayerCacheMediaPrefetcher(PlayerManagerPrefetchCachePort, playbackDemand)
    internal val youtubePrefetch = YouTubePrefetchOwner(
        PlayerManagerYouTubePrefetchPort, PlayerManagerPrefetchCachePort, mediaPrefetcher, playbackDemand
    )
    internal val genericUrlPrefetch = GenericUrlPrefetchOwner(
        PlayerManagerGenericUrlPrefetchPort,
        PlayerManagerPrefetchCachePort,
        mediaPrefetcher,
        ServerMediaPrefetcher(PlayerManagerServerMediaPrefetchPort, PlayerManagerPrefetchCachePort, playbackDemand),
        playbackDemand,
        SystemClock::elapsedRealtime
    )
    private val storageCachePlaybackLock = Any()
    internal val playbackAttempt = PlaybackAttemptOwner(storageCachePlaybackLock, SystemClock::elapsedRealtime)
    internal val playbackRequestToken: Long
        get() = playbackAttempt.requestToken
    internal val playbackRuntimeWatchdog = PlaybackRuntimeWatchdog(
        PlayerManagerRuntimeWatchdogPort,
        playbackAttempt,
        SystemClock::elapsedRealtime
    )
    internal val playbackStartupWatchdog = PlaybackStartupWatchdog(
        PlayerManagerStartupWatchdogPort,
        playbackAttempt,
        playbackRuntimeWatchdog,
        SystemClock::elapsedRealtime
    )
    internal val playbackCandidates = PlaybackCandidateFailover(
        playbackAttempt,
        playbackStartupWatchdog,
        playbackRuntimeWatchdog,
        PlayerManagerPlaybackCandidatePort
    )

    val biliRepo by lazy { PlayerDependencies.repositories.biliPlaybackRepository }
    val biliClient by lazy { PlayerDependencies.repositories.biliClient }
    val neteaseClient by lazy { PlayerDependencies.repositories.neteaseClient }
    val youtubeMusicPlaybackRepository by lazy { PlayerDependencies.repositories.youtubeMusicPlaybackRepository }
    val youtubeMusicClient by lazy { PlayerDependencies.repositories.youtubeMusicClient }

    val lrcLibClient by lazy { PlayerDependencies.repositories.lrcLibClient }
    val amllTtmlClient by lazy { PlayerDependencies.repositories.amllTtmlClient }

    internal val lyricsCaches = PlayerLyricsCaches()

    internal val lyricsLoader get() = lyricsLoaderInstance
    private val lyricsLoaderInstance = PlayerManagerLeafWiring.createLyricsLoader(engine, playerPreferences, lyricsCaches)
    private val lyricOffsetEditor = PlayerManagerLeafWiring.createLyricOffsetEditor(queueStore, nowPlaying, externalLyricOutput, metadataMutations)
    internal val currentSongFavorites get() = currentSongFavoritesInstance
    private val currentSongFavoritesInstance = PlayerManagerLeafWiring.createCurrentSongFavorites(
        engine, runtimeSession, nowPlaying, localPlaylists
    )
    internal val trafficAwarePlaybackQuality = TrafficAwarePlaybackQuality(engine, playerPreferences, playbackQualityOwner)
    internal val storagePermissionEvents = StoragePermissionEvents(PlayerManagerStoragePermissionEventsPort)
    internal val serverPlayback = PlayerManagerLeafWiring.createServerPlayback(engine, nowPlaying, urlRefresh)
    internal val neteaseInputFormat = NeteaseInputFormat(engine, currentMedia, playbackAttempt)
    internal val playbackCacheDescriptors get() = playbackCacheDescriptorOwner
    private val playbackCacheDescriptorOwner = PlaybackCacheDescriptors(engine)
    internal val usbRoutePlayerSnapshots = UsbRoutePlayerSnapshots(engine, nowPlaying, playbackStatus)
    internal val lateLongFormResume = PlayerManagerLeafWiring.createLateLongFormResume(runtimeSession, playbackAttempt, playbackStatus, nowPlaying)
    internal val platformPlayHistoryObserver = PlayerManagerLeafWiring.createPlatformPlayHistoryObserver(runtimeSession, nowPlaying, playbackStatus)
    internal val localMetadataBaseline = LocalMetadataBaseline(engine, PlayerManagerLocalMetadataBaselinePort)
    internal val cacheAndQualitySettingsObservers = CacheAndQualitySettingsObservers(
        runtimeSession, engine, playerPreferences, { settingsRepo }
    )
    internal val playbackBehaviorSettingsObservers = PlayerManagerLeafWiring.createPlaybackBehaviorSettingsObservers(
        runtimeSession, engine, playerPreferences, queueStore, localPlaylists
    )
    internal val soundSettingsObservers = SoundSettingsObservers(runtimeSession, playbackFade, audioEffectsOwner, { settingsRepo })
    internal val lyricSettingsObservers = LyricSettingsObservers(
        runtimeSession, engine, playerPreferences, nowPlaying, playbackStatus,
        externalLyricOutput, lyricsCaches, lyricDefaultOffsets, { settingsRepo }
    )
    internal val neteaseFallbackResolver = PlayerManagerLeafWiring.createNeteaseFallbackResolver(playerPreferences, engine)

    private val listenTogetherStreamsOwner = PlayerManagerPersistenceWiring.createListenTogetherStreams(nowPlaying, playbackAttempt, currentMedia, listenTogetherGate, trafficAwarePlaybackQuality)
    internal val listenTogetherStreams get() = listenTogetherStreamsOwner
    private val heartbeatOwner = PlayerManagerPersistenceWiring.createPlaybackHeartbeat(runtimeSession, nowPlaying, queueStore, queueEdits, playbackStatus, listenTogetherGate)
    internal val heartbeat get() = heartbeatOwner
    private val statePersistenceOwner = PlayerManagerPersistenceWiring.createPlayerStatePersistence(engine, runtimeSession, nowPlaying, queueStore, queueSessionBindings, playbackStatus, playbackResume, playbackAttempt, currentMedia, playerPreferences, listenTogetherGate, statePersistClock, statePersistenceWriter, statePersistenceCoordinator, heartbeat, listenTogetherStreams)
    internal val statePersistence get() = statePersistenceOwner
    private val metadataPublication = PlayerManagerPersistenceWiring.createSongMetadataPublication(runtimeSession, nowPlaying, queueStore, playbackAttempt, listenTogetherGate, statePersistence, mutations)
    private val localAssetsOwner = PlayerManagerPersistenceWiring.createLocalSongAssetWriter(engine, runtimeSession, nowPlaying, queueStore, playbackResume, playbackAttempt, metadataPublication, mutations, localMetadataBaseline)
    internal val localAssets get() = localAssetsOwner
    private val customMetadata = PlayerManagerPersistenceWiring.createSongCustomMetadata(engine, nowPlaying, queueStore, metadataPublication, localAssets, mutations, localMetadataBaseline)
    /** 歌单批量补全歌名、封面和歌词时，保存每一首都走这里 */
    val songCompletion = PlayerManagerPersistenceWiring.createSongCompletionWriter(nowPlaying, queueStore, metadataPublication, mutations)
    private val lyricPersistenceOwner = PlayerManagerPersistenceWiring.createSongLyricPersistence(engine, runtimeSession, nowPlaying, queueStore, statePersistence, localAssets, mutations, localMetadataBaseline)
    internal val lyricPersistence get() = lyricPersistenceOwner
    private val dlnaPlaybackOwner = PlayerManagerPersistenceWiring.createDlnaPlaybackBridge(engine, runtimeSession, nowPlaying, queueStore, playbackStatus, playbackResume, playbackAttempt, currentMedia, playerPreferences, playbackProgressOwner, externalLyricOutput, statePersistence)
    internal val dlnaPlayback get() = dlnaPlaybackOwner
    private val seek = PlayerManagerPersistenceWiring.createPlaybackSeek(engine, runtimeSession, nowPlaying, queueStore, playbackStatus, playbackAttempt, currentMedia, playerPreferences, playbackProgressOwner, externalLyricOutput, statePersistence, dlnaPlayback)
    private val queueCommandsOwner = PlayerManagerPersistenceWiring.createPlaybackQueueCommands(engine, nowPlaying, queueStore, queueEdits, playbackStatus, playbackResume, playbackAttempt, heartbeat, statePersistence, genericUrlPrefetch)
    internal val queueCommands get() = queueCommandsOwner
    private val outputSettingsOwner = PlayerManagerPersistenceWiring.createOutputSettingsObservers(engine, runtimeSession, playerPreferences)
    internal val outputSettings get() = outputSettingsOwner
    private val sourceHoldOwner = PlayerManagerPersistenceWiring.createPlaybackSourceHold(engine, runtimeSession, nowPlaying, playbackStatus, playbackResume, playbackAttempt, currentMedia)
    internal val sourceHold get() = sourceHoldOwner
    private val serverRecoveryOwner = PlayerManagerPersistenceWiring.createServerPlaybackRecovery(playbackStatus, playbackResume, playbackAttempt, currentMedia, playerPreferences, playbackProgressOwner, urlRefresh, statePersistence)
    internal val serverRecovery get() = serverRecoveryOwner
    private val serviceRestart = PlayerManagerPersistenceWiring.createPlaybackServiceRestart(engine, nowPlaying, playbackStatus, playbackResume, playbackAttempt, playbackVolume, playbackStartupWatchdog, statePersistence)

    private val playbackMediaItems = PlayerManagerUrlWiring.createPlaybackMediaItems(engine, playerPreferences, trafficAwarePlaybackQuality, playbackCacheDescriptors)
    private val platformPlaybackUrls = PlayerManagerUrlWiring.createPlatformSources(
        engine, runtimeSession, nowPlaying, playbackAttempt, playbackProgressOwner, listenTogetherGate,
        trafficAwarePlaybackQuality, neteaseFallbackResolver, listenTogetherStreams
    )
    internal val playbackUrlCache get() = playbackUrlCacheOwner
    private val playbackUrlCacheOwner = PlayerManagerUrlWiring.createUrlCache(
        engine, playbackCacheDescriptors, playbackMediaItems, currentMedia, nowPlaying, playbackAttempt
    )
    private val storageCacheMaintenance = PlayerManagerLifecycleWiring.createStorageCacheMaintenance(
        engine, nowPlaying, currentMedia, playbackAttempt, storageCachePlaybackLock, playbackUrlCache
    )
    internal val songUrlResolver get() = songUrlResolverOwner
    private val songUrlResolverOwner = PlayerManagerUrlWiring.createSongUrlResolver(
        engine, nowPlaying, currentMedia, playbackAttempt, listenTogetherGate, listenTogetherStreams,
        playbackMediaItems, playbackUrlCache, genericUrlPrefetch, storagePermissionEvents, serverPlayback, platformPlaybackUrls
    )
    private val shareablePlaybackStreams = PlayerManagerUrlWiring.createShareableStreams(platformPlaybackUrls)
    internal val urlRefresher get() = playbackUrlRefresher
    private val playbackUrlRefresher = PlayerManagerUrlWiring.createUrlRefresher(
        engine, runtimeSession, nowPlaying, currentMedia, playbackStatus, playbackResume, playbackAttempt,
        playbackProgressOwner, urlRefresh, playbackMediaItems, playbackCacheDescriptors, playbackUrlCache,
        songUrlResolver, playbackCandidates, playbackStartupWatchdog, neteaseFallbackResolver, sourceHold,
        statePersistence, queueStore
    )

    internal val managedStart get() = managedStartOwner
    private val managedStartOwner = PlayerManagerPlaybackWiring.createManagedPlaybackStart(
        engine, runtimeSession, nowPlaying, playerPreferences, playbackFade, playbackVolume,
        playbackStartupWatchdog,
    )
    internal val progressUpdates get() = progressUpdatesOwner
    private val progressUpdatesOwner = PlayerManagerPlaybackWiring.createPlaybackProgressUpdates(
        engine, runtimeSession, nowPlaying, playerPreferences, queueStore, playbackStatus, playbackAttempt,
        statePersistence, playbackProgressOwner, playbackStartupWatchdog, playbackRuntimeWatchdog,
        playbackProgressTicker, urlRefresh, externalLyricOutput, listenTogetherGate, statePersistClock, seek,
    )
    internal val songPlaybackStart get() = songPlaybackStartOwner
    private val songPlaybackStartOwner = PlayerManagerPlaybackWiring.createSongPlaybackStart(
        engine, runtimeSession, nowPlaying, playerPreferences, playbackFade, playbackVolume, queueStore,
        playbackStatus, playbackAttempt, statePersistence, playbackProgressOwner, playbackResume,
        playbackStartupWatchdog, playbackRuntimeWatchdog, playbackCandidates, urlRefresh, currentMedia,
        externalLyricOutput, listenTogetherGate, playbackDemand, youtubePrefetch, genericUrlPrefetch, dlnaPlayback,
        serverRecovery, urlRefresher, songUrlResolver, listenTogetherStreams, playbackCacheDescriptors,
        playbackMediaItems, lateLongFormResume, mutations, metadataPublication, managedStart, progressUpdates,
        eventChannels,
    )
    internal val playbackTransport get() = playbackTransportController
    private val playbackTransportController = PlayerManagerPlaybackWiring.createPlaybackTransport(
        engine, runtimeSession, nowPlaying, playerPreferences, playbackFade, playbackVolume, queueStore,
        playbackStatus, playbackAttempt, statePersistence, playbackProgressOwner, playbackResume,
        playbackStartupWatchdog, playbackCandidates, urlRefresh, currentMedia, listenTogetherGate, playbackDemand,
        youtubePrefetch, dlnaPlayback, serverRecovery, urlRefresher, managedStart, progressUpdates,
        songPlaybackStart, eventChannels,
    )
    internal val queueNavigation get() = queueNavigationOwner
    private val queueNavigationOwner = PlayerManagerPlaybackWiring.createPlaybackQueueNavigation(
        engine, runtimeSession, nowPlaying, playbackFade, queueStore, playbackStatus, playbackAttempt,
        statePersistence, playbackProgressOwner, listenTogetherGate, heartbeat, managedStart, songPlaybackStart,
        playbackTransport, eventChannels, statePersistenceWriter, genericUrlPrefetch,
    )
    internal val playbackStartCommands get() = playbackStartCommandsOwner
    private val playbackStartCommandsOwner = PlayerManagerPlaybackWiring.createPlaybackStartCommands(
        engine, nowPlaying, queueStore, playbackStatus, playbackAttempt, statePersistence, playbackResume,
        playbackProgressOwner, queueSessionBindings, heartbeat, songPlaybackStart, queueNavigation, eventChannels,
    )

    private val audioOffload = PlayerManagerLifecycleWiring.createAudioOffload(
        engine, runtimeSession, playerPreferences, audioEffectsOwner, currentMedia
    )
    private val audioRouteControl = PlayerManagerLifecycleWiring.createAudioRouteControl(runtimeSession)
    private val cacheClearing = PlayerManagerLifecycleWiring.createCacheClearing(engine)
    private val initialization = PlayerManagerLifecycleWiring.createInitialization(
        engine, runtimeSession, playerPreferences, playbackFade, lyricDefaultOffsets, audioEffectsOwner, audioOffload,
        neteaseInputFormat, nowPlaying, queueStore, queueSessionBindings, localPlaylists, dlnaPlayback, externalLyricOutput,
        lyricSettingsObservers, platformPlayHistoryObserver, cacheAndQualitySettingsObservers, playbackBehaviorSettingsObservers,
        soundSettingsObservers, outputSettings, lyricPersistence, statePersistence, statePersistenceCoordinator,
        statePersistenceWriter, statePersistClock, playbackProgressOwner, urlRefresh, playbackStatus, storageCacheMaintenance
    )
    private val playerRelease = PlayerManagerLifecycleWiring.createRelease(
        engine, runtimeSession, nowPlaying, queueStore, playerPreferences, playbackProgressOwner, playbackResume, playbackVolume,
        playbackStatus, playbackAttempt, currentMedia, localPlaylists, externalLyricOutput, progressUpdates,
        statePersistenceCoordinator, statePersistenceWriter, urlRefresh, playbackStartupWatchdog, playbackRuntimeWatchdog,
        playbackCandidates, genericUrlPrefetch
    )

    internal fun createPlaybackPlayerListener() = PlayerManagerUrlWiring.createPlaybackPlayerListener(
        engine, runtimeSession, nowPlaying, playbackAttempt, playbackResume, playbackVolume, playbackStatus,
        playbackProgressOwner, playbackStartupWatchdog, playbackRuntimeWatchdog, genericUrlPrefetch,
        statePersistence, currentMedia, queueStore, listenTogetherGate, playbackCandidates, serverPlayback,
        urlRefresher, playbackUrlCache
    )

    internal suspend fun resolveShareableListenTogetherStreamUrls(song: SongItem, progressiveRelay: Boolean = false, firstQualityOnly: Boolean = false, forceRefresh: Boolean = false, youtubeRecovery: YouTubePlaybackRecoveryStrategy? = null) =
        shareablePlaybackStreams.resolveShareableListenTogetherStreamUrls(song, progressiveRelay, firstQualityOnly, forceRefresh, youtubeRecovery)

    internal suspend fun tryReadVerifiedOfflineCacheResult(cacheKey: String, song: SongItem, forceRefresh: Boolean = false, shouldApplyCacheMutation: () -> Boolean = { true }): SongUrlResult.Success? =
        playbackUrlCache.tryReadVerifiedOfflineCacheResult(cacheKey, song, forceRefresh, shouldApplyCacheMutation)

    internal fun currentPlaybackCacheKeyForRecovery(): String? = playbackUrlCache.currentPlaybackCacheKeyForRecovery()

    internal suspend fun resolveSongUrl(
        song: SongItem, forceRefresh: Boolean = false, youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        allowGenericPrefetchCache: Boolean = true, playbackRequestTokenOverride: Long? = null,
        deferNeteaseAutoBiliAlternates: Boolean = false, shouldApplyCacheMutation: () -> Boolean = { true },
        preferYouTubeM4a: Boolean = false, requireYouTubeDirect: Boolean = false
    ): SongUrlResult = songUrlResolver.resolveSongUrl(
        song, forceRefresh, youtubeRecoveryStrategy, sideEffects, allowGenericPrefetchCache, playbackRequestTokenOverride,
        deferNeteaseAutoBiliAlternates, shouldApplyCacheMutation, preferYouTubeM4a, requireYouTubeDirect
    )

    internal suspend fun invalidateCachedResourceForPlaybackRecovery(cacheKey: String, reason: String, shouldApplyMutation: () -> Boolean = { true }): Boolean =
        playbackUrlCache.invalidateCachedResourceForPlaybackRecovery(cacheKey, reason, shouldApplyMutation)

    /** 清空网易云、YouTube Music 歌词缓存以及按来源派生的歌词缓存 */
    fun clearLyricsCaches() {
        lyricsCaches.clear()
    }

    internal val currentCacheSize: Long get() = engine.currentCacheSize

    val sleepTimerManager: SleepTimerManager get() = runtimeSession.sleepTimerManager

    /** 局域网睡眠定时器仅停止本机发声 */
    internal fun pauseForSleepTimer() =
        if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.interrupt("SLEEP_TIMER")) Unit else pause()

    internal fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true) {
        val previousSong = nowPlaying.currentSong.value
        if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.guestPlayback == null) {
            playbackProgressOwner.persistPreviousSongProgress(previousSong, song)
        }
        publishCurrentSong(song)
        if (previousSong !== song) syncChangedSongOutputs(song, syncLyricon)
    }

    private fun publishCurrentSong(song: SongItem?) {
        synchronized(storageCachePlaybackLock) { nowPlaying.publishCurrentSong(song) }
        externalLyricOutput.publishLyriconSong(song)
        playbackProgressOwner.onCurrentSongPublished(song)
        heartbeat.heartbeatOnCurrentSongChanged(song)
    }

    private fun syncChangedSongOutputs(song: SongItem?, syncLyricon: Boolean) {
        if (syncLyricon) externalLyricOutput.syncLyriconSong(song)
        externalLyricOutput.syncLyrics(song)
        playbackStatsOwner.onSongChanged(
            song = song,
            localPlaylistId = currentSongLocalPlaylistId(song),
            writesEnabled = initialized
        )
    }

    private fun currentSongLocalPlaylistId(song: SongItem?): Long? {
        return localPlaylistIdForSong(nowPlaying.localPlaylistSource, song)
    }

    internal fun resolveRememberedLongFormPlaybackStartPosition(
        song: SongItem,
        requestedPositionMs: Long,
        allowRememberedPosition: Boolean
    ): Long = playbackProgressOwner.resolveRememberedStartPosition(
        song, requestedPositionMs, allowRememberedPosition
    )

    internal fun persistLongFormPlaybackProgress(song: SongItem?, positionMs: Long, durationMs: Long) {
        playbackProgressOwner.persistLongFormProgress(song, positionMs, durationMs)
    }

    internal fun persistCurrentLongFormPlaybackProgress() {
        playbackProgressOwner.persistCurrentLongFormProgress()
    }

    internal fun isApplicationInitialized(): Boolean = engine.isApplicationInitialized()

    fun bindApplication(app: Application) {
        engine.bindApplication(app)
    }

    fun isPlayerInitialized(): Boolean = engine.isPlayerInitialized()

    internal fun isCacheInitialized(): Boolean = engine.isCacheInitialized()

    internal fun syncPlaybackControlPlayingState() {
        nowPlaying.publishPlaybackControlPlaying(
            shouldShowPauseButtonForPlaybackControls(
                resumePlaybackRequested = resumePlaybackRequested,
                pendingPauseJobActive = playbackVolume.isPendingPauseActive()
            )
        )
    }

    fun isTransportActive(): Boolean = playbackTransportOwner.isTransportActive() || DlnaCastManager.isCastingActive()

    internal fun isTransportActiveWithoutInitialization(): Boolean = playbackTransportOwner.isTransportActiveWithoutInitialization() || DlnaCastManager.isCastingActive()

    fun shouldRunPlaybackServiceInForeground(): Boolean =
        moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.active ||
            playbackTransportOwner.shouldRunForegroundService() || DlnaCastManager.isCastingActive()

    fun shouldBootstrapPlaybackServiceOnAppLaunch(): Boolean =
        playbackTransportOwner.shouldBootstrapService()

    fun isTransportBuffering(): Boolean = playbackTransportOwner.isBuffering() || DlnaCastManager.isRemoteBuffering()

    fun shouldIgnoreExternalPauseCommand(source: String): Boolean =
        playbackTransportOwner.shouldIgnoreExternalPause(source)

    internal fun markUsbExclusiveFocusDisrupted(change: Int) {
        playbackTransportOwner.markUsbFocusDisrupted(change)
    }

    internal fun pauseForUsbExclusiveFocusLoss(change: Int) {
        playbackTransportOwner.pauseForUsbFocusLoss(change)
    }

    fun markUsbExclusiveShortDisruption(reason: String) {
        playbackTransportOwner.markUsbShortDisruption(reason)
    }

    internal fun isRecentUsbExclusiveFocusDisruption(): Boolean =
        playbackTransportOwner.isRecentUsbFocusDisruption()

    internal fun markAutoTrackAdvance() {
        playbackTransportOwner.markAutoTrackAdvance()
    }

    internal fun runPlayerActionOnMainThread(action: () -> Unit) = managedStart.runPlayerActionOnMainThread(action)

    internal fun applyAudioFocusPolicy() {
        playbackTransportOwner.applyAudioFocusPolicy()
    }

    internal fun applyAudioFocusPolicyOnMainThread() {
        playbackTransportOwner.applyAudioFocusPolicyOnMainThread()
    }

    fun shouldUseUsbExclusiveFocusGuard(): Boolean =
        playbackTransportOwner.shouldUseUsbFocusGuard()

    internal fun shouldBypassPlatformAudioFocusForUsbExclusive(): Boolean =
        playbackTransportOwner.shouldBypassPlatformFocus()

    fun isUsbExclusiveNativePlaybackStable(): Boolean =
        playbackTransportOwner.isUsbNativePlaybackStable()

    fun isUsbExclusivePlaybackActiveForForegroundService(): Boolean =
        playbackTransportOwner.isUsbPlaybackActiveForForegroundService()

    internal fun isPreparedInPlayer(): Boolean = managedStart.isPreparedInPlayer()

    fun setListenTogetherSyncPlaybackRate(rate: Float) {
        ensureInitialized()
        playbackSoundOwner.setListenTogetherSyncRate(rate)
    }

    fun resetListenTogetherSyncPlaybackRate() {
        setListenTogetherSyncPlaybackRate(1f)
    }

    @Suppress("unused")
    fun resetForListenTogetherJoin() {
        ensureInitialized()
        if (!initialized) return
        NPLogger.d(
            "NERI-PlayerManager",
            "resetForListenTogetherJoin(): currentSong=${currentSongFlow.value?.name}, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, isPlaying=${isPlayingFlow.value}, stack=[${debugStackHint()}]"
        )
        cancelPendingPauseRequest(resetVolumeToFull = true)
        listenTogetherGate.clearSafetyPause()
        playbackAttempt.advanceRequestToken()
        urlRefresh.cancelInFlight()
        playbackStartupWatchdog.cancel(reason = "listen_together_reset")
        playbackCandidates.clear()
        playbackAttempt.cancelPlayJob()
        playbackAttempt.finishPendingMediaLoad()
        youtubePrefetch.cancelQueueWindow()
        playbackResume.updateResumeRequested(false)
        playbackResume.clearRestored()
        stopProgressUpdates()
        cancelVolumeFade(resetToFull = true)
        persistCurrentLongFormPlaybackProgress()
        runCatching { player.stop() }
        runCatching { player.clearMediaItems() }
        playbackStatus.publishPlaying(PlaybackStatusWriter.LISTEN_TOGETHER, false)
        clearPendingSeekPosition()
        playbackStatus.publishPosition(PlaybackStatusWriter.LISTEN_TOGETHER, 0L)
        currentMedia.clearMediaUrl()
        setCurrentSongForPlayback(null)
        publishCurrentQueue(emptyList(), -1)
        playbackAttempt.resetPlayFailures()
        NPLogger.d("NERI-PlayerManager", "resetForListenTogetherJoin(): state cleared")
        statePersistence.scheduleStatePersist(positionMs = 0L, shouldResumePlayback = false, debounceMs = 0L)
    }

    internal fun pendingSeekPositionOrNull(): Long? =
        playbackProgressOwner.pendingSeekPositionOrNull()

    internal fun rememberPendingSeekPosition(positionMs: Long) {
        playbackProgressOwner.rememberPendingSeekPosition(positionMs)
    }

    internal fun clearPendingSeekPosition() {
        playbackProgressOwner.clearPendingSeekPosition()
    }

    internal fun resolveDisplayedPlaybackPosition(actualPositionMs: Long): Long =
        playbackProgressOwner.resolveDisplayedPosition(actualPositionMs)

    internal fun isLocalSong(song: SongItem): Boolean = LocalSongSupport.isLocalSong(song, application)

    internal fun isListenTogetherActive(): Boolean = listenTogetherGate.isActive()

    internal fun isCurrentUserControllerInListenTogether(): Boolean =
        listenTogetherGate.isCurrentUserController()

    internal fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean =
        listenTogetherGate.shouldMuteListenerForAudioRouteLoss()

    internal fun stopCurrentPlaybackForListenTogetherAwaitingStream() =
        playbackTransport.stopCurrentPlaybackForListenTogetherAwaitingStream()

    internal fun rejectListenTogetherControl(
        messageResId: Int,
        debugReason: String? = null
    ): Boolean {
        NPLogger.w(
            "NERI-PlayerManager",
            "rejectListenTogetherControl(): messageResId=$messageResId, reason=${debugReason ?: "unspecified"}, sessionRoomId=${listenTogetherGate.sessionState().roomId}, roomStatus=${listenTogetherGate.roomState()?.roomStatus}, stack=[${debugStackHint()}]"
        )
        postPlayerEvent(PlayerEvent.ShowError(getLocalizedString(messageResId)))
        return true
    }

    internal fun rejectUsbExclusiveToggleControl(): Boolean {
        NPLogger.w(
            "NERI-PlayerManager",
            "rejectUsbExclusiveToggleControl(): reason=${usbRouteTransitionOwner.toggleReason}, stack=[${debugStackHint()}]"
        )
        postPlayerEvent(
            PlayerEvent.ShowError(
                getLocalizedString(CoreCommonR.string.settings_usb_exclusive_status_transitioning)
            )
        )
        return true
    }

    /** [resumePlayback] 只对关闭生效：系统输出接管后从原位置接着播，而不是停在暂停 */
    fun beginUsbExclusiveToggleTransitionFromUi(targetEnabled: Boolean, resumePlayback: Boolean = false): Boolean {
        if (usbRouteTransitionOwner.toggleActive) {
            rejectUsbExclusiveToggleControl()
            return false
        }
        usbRouteTransitionOwner.beginUiToggle(targetEnabled, resumePlayback)
        markUsbExclusivePlaybackPreparing(true, usbRouteTransitionOwner.toggleReason)
        return true
    }

    /** 独占已经在别处开始关闭时，让那次关闭完成后接着播；没有进行中的关闭则返回 false */
    fun resumeWhenUsbExclusiveDisableCompletes(): Boolean = usbRouteTransitionOwner.joinDisableWithResume()

    internal fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean {
        if (commandSource != PlaybackCommandSource.LOCAL) return false
        if (usbRouteTransitionOwner.toggleActive) return rejectUsbExclusiveToggleControl()
        return rejectRoomControlRestriction()
    }

    /** 只查询，不弹提示；本地播放命令此刻会被一起听房间规则拦下时为 true */
    internal fun isLocalRoomControlRestricted(): Boolean = localRoomControlRestriction().errorResId != null

    private fun rejectRoomControlRestriction(): Boolean {
        val restriction = localRoomControlRestriction()
        val message = restriction.errorResId ?: return false
        return rejectListenTogetherControl(message, restriction.debugReason)
    }

    private fun localRoomControlRestriction(): LocalRoomControlRestriction {
        if (!isListenTogetherActive()) return LocalRoomControlRestriction.NONE
        return activeRoomControlRestriction()
    }

    private fun activeRoomControlRestriction(): LocalRoomControlRestriction {
        val room = listenTogetherGate.roomState() ?: return LocalRoomControlRestriction.NONE
        return resolveLocalRoomControlRestriction(
            room.roomStatus,
            room.settings.allowMemberControl,
            isCurrentUserControllerInListenTogether()
        )
    }

    internal fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean {
        if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.active) return false
        if (commandSource != PlaybackCommandSource.LOCAL) return false
        if (!isListenTogetherActive()) return false
        if (!isLocalSong(song)) return false
        return rejectListenTogetherControl(
            CoreCommonR.string.listen_together_error_local_playback_blocked,
            debugReason = "local_song_switch_blocked:${song.stableKey()}"
        )
    }

    internal fun isYouTubeMusicTrack(song: SongItem): Boolean {
        return PlaybackMediaItemFactory.isYouTubeSource(song)
    }

    fun isBiliTrack(song: SongItem): Boolean {
        return PlaybackMediaItemFactory.isBiliSource(song)
    }

    /** 当前展示的原文是否为该歌曲的 CC 字幕, 供歌词偏移选择使用 */
    fun isBiliCcSubtitleLyricsActive(song: SongItem?): Boolean =
        song != null && PlayerLyricsProvider.isBiliCcOriginal(song)

    /** 侧载、下载或首选来源接管原文后清除 CC 来源标记 */
    fun clearBiliCcSubtitleLyricsOrigin(song: SongItem) {
        PlayerLyricsProvider.markBiliCcOriginal(song, fromCc = false)
    }
    internal fun queueIndexOf(song: SongItem, playlist: List<SongItem> = currentPlaylist): Int {
        return playlist.indexOfFirst { it.sameIdentityAs(song) }
    }

    fun currentQueueDisplaySnapshot(): PlayerQueueDisplayState = queueCommands.currentQueueDisplaySnapshotImpl()

    internal fun bumpCurrentQueueDisplayRevision() {
        nowPlaying.bumpQueueDisplayRevision()
        DlnaCastManager.invalidateQueuedNext()
    }

    internal fun localMediaSource(song: SongItem): String? {
        return LocalPlaybackMediaResolver.source(song, application)
    }

    internal fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource? =
        LocalPlaybackMediaResolver.sourceContext(song, application)

    internal fun toPlayableLocalUrl(mediaUri: String?): String? =
        LocalPlaybackMediaResolver.playableUrl(mediaUri)

    internal fun isReadableLocalMediaUri(mediaUri: String?, context: Context = application): Boolean =
        LocalPlaybackMediaResolver.isReadable(mediaUri, context)

    internal fun restorableLocalMediaState(
        mediaUri: String?,
        context: Context = application,
    ): RestorableLocalMediaState = LocalPlaybackMediaResolver.restorableState(mediaUri, context)

    internal fun isRestorableLocalMediaUri(
        mediaUri: String?,
        context: Context = application,
    ): Boolean = LocalPlaybackMediaResolver.isRestorable(mediaUri, context)

    internal fun isRestorableLocalSong(song: SongItem, context: Context = application): Boolean =
        LocalPlaybackMediaResolver.isRestorableSong(song, context)

    @Suppress("unused")
    internal fun sanitizeRestoredPlaylist(playlist: List<SongItem>): List<SongItem> =
        LocalPlaybackMediaResolver.sanitizeRestoredPlaylist(playlist, application)

    internal fun isCurrentSong(song: SongItem): Boolean {
        return currentSongFlow.value?.sameIdentityAs(song) == true
    }

    internal fun maybeUpdateSongDuration(song: SongItem, durationMs: Long) {
        playbackProgressOwner.maybeUpdateSongDuration(song, durationMs)
    }

    internal fun maybeBackfillCurrentSongDurationFromPlayer() {
        playbackProgressOwner.maybeBackfillCurrentSongDurationFromPlayer()
    }

    internal fun shouldStartUsbExclusiveTransportFromSink(): Boolean {
        if (!usbExclusivePlaybackEnabled) return false
        return resumePlaybackRequested ||
            nowPlaying.playWhenReady.value ||
            nowPlaying.playbackControlPlaying.value
    }

    internal fun markUsbExclusivePlaybackPreparing(preparing: Boolean, reason: String) =
        managedStart.markUsbExclusivePlaybackPreparing(preparing, reason)

    internal fun usbAudioSinkReconfigurationSnapshot():
        UsbAudioSinkReconfigurationSnapshot = usbSinkRouteOwner.snapshot()

    internal fun cancelUsbAudioSinkReconfiguration() {
        usbSinkRouteOwner.cancel()
    }

    fun changeCurrentPlaybackQuality(optionKey: String) {
        playbackQualityOwner.changeCurrentPlaybackQuality(optionKey)
    }

    fun setPlaybackSpeed(speed: Float, persist: Boolean = true) {
        if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.blockSpeedChange(persist)) return
        ensureInitialized()
        playbackSoundOwner.setSpeed(speed, persist)
    }

    fun setPlaybackPitch(pitch: Float, persist: Boolean = true) {
        ensureInitialized()
        playbackSoundOwner.setPitch(pitch, persist)
    }

    fun setPlaybackSpeedAndPitch(speed: Float, pitch: Float, persist: Boolean = true) {
        if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.blockSpeedChange(persist)) return
        ensureInitialized()
        playbackSoundOwner.setSpeedAndPitch(speed, pitch, persist)
    }

    fun resetPlaybackSpeedAndPitch(persist: Boolean = true) {
        ensureInitialized()
        playbackSoundOwner.resetSpeedAndPitch(persist)
    }

    fun updateAudioEffects(persist: Boolean = true, transform: (AudioEffectsSettings) -> AudioEffectsSettings) {
        ensureInitialized()
        audioEffectsOwner.update(persist, transform)
    }

    fun setPlaybackVolumeBalance(balance: Float, persist: Boolean = true) {
        ensureInitialized()
        playbackSoundOwner.setVolumeBalance(balance, persist)
    }

    fun setPlaybackVolumeNormalizationEnabled(enabled: Boolean, persist: Boolean = true) {
        ensureInitialized()
        playbackSoundOwner.setVolumeNormalizationEnabled(enabled, persist)
    }

    fun setPlaybackHighResolutionOutputEnabled(enabled: Boolean, persist: Boolean = true) {
        ensureInitialized()
        playbackSoundOwner.setHighResolutionEnabled(enabled, persist)
    }

    internal fun applyPlaybackSoundConfig(newConfig: PlaybackSoundConfig, persist: Boolean) {
        playbackSoundOwner.applyConfig(newConfig, persist)
    }

    internal fun schedulePlaybackSoundConfigApply(
        previousConfig: PlaybackSoundConfig,
        newConfig: PlaybackSoundConfig
    ) {
        playbackSoundOwner.scheduleApply(previousConfig, newConfig)
    }

    internal fun applyPlaybackSoundConfigIfChanged(newConfig: PlaybackSoundConfig) {
        playbackSoundOwner.applyConfigIfChanged(newConfig)
    }

    internal fun scheduleQualityRefresh(
        source: PlaybackAudioSource,
        reason: String
    ) {
        playbackQualityOwner.scheduleRefresh(source, reason)
    }

    internal fun postPlayerEvent(event: PlayerEvent) {
        ioScope.launch { eventChannels.emitPlayerEvent(event) }
    }

    internal fun requestUsbExclusiveLoudPlaybackConfirmation(
        commandSource: PlaybackCommandSource,
        bypassWarning: Boolean = false,
        continuePlayback: () -> Unit,
        cancelPlayback: (() -> Unit)? = null
    ): Boolean = usbExclusivePlaybackEnabled && usbExclusiveLoudPlaybackConfirmationOwner.request(
        commandSource = commandSource,
        bypassWarning = bypassWarning,
        snapshot = PlayerManagerUsbLoudPlaybackSnapshotPort::capture,
        continuePlayback = continuePlayback,
        cancelPlayback = cancelPlayback
    )

    fun confirmUsbExclusiveLoudPlayback(confirmationId: Long) {
        usbExclusiveLoudPlaybackConfirmationOwner.confirm(confirmationId)
    }

    fun cancelUsbExclusiveLoudPlayback(confirmationId: Long) {
        usbExclusiveLoudPlaybackConfirmationOwner.cancel(confirmationId)
    }

    // 通过别名调用同名实现，避免门面调用自身
    internal fun emitPlaybackCommand(
        type: String,
        source: PlaybackCommandSource,
        queue: List<SongItem>? = null,
        currentIndex: Int? = null,
        positionMs: Long? = null,
        shouldPlay: Boolean? = null,
        repeatMode: Int? = null,
        shuffleEnabled: Boolean? = null,
        force: Boolean = false
    ) = eventChannels.emitLocalPlaybackCommand(type, source, queue, currentIndex, positionMs, shouldPlay, repeatMode, shuffleEnabled, force)

    internal fun syncPlaybackStatsPlayingState(
        playing: Boolean,
        reason: String
    ) {
        playbackStatsOwner.onPlayingChanged(playing, reason, writesEnabled = initialized)
    }

    internal fun syncPlaybackStatsEnginePlayingState(isPlaying: Boolean) {
        playbackStatsOwner.onEnginePlayingChanged(isPlaying, playbackAttempt.progressAdvanceReported, writesEnabled = initialized)
    }

    internal fun drainPlaybackStatsPersistJobBlocking(reason: String) {
        playbackStatsOwner.drainBlocking(reason, writesEnabled = initialized)
    }

    internal fun syncExoRepeatMode() = managedStart.syncExoRepeatMode()

    internal fun computeCacheKey(song: SongItem, youtubeQualityOverride: String? = null, youtubePreferM4aOverride: Boolean? = null): String =
        playbackMediaItems.computeCacheKey(song, youtubeQualityOverride, youtubePreferM4aOverride)

    internal fun buildNeteasePlaybackCacheKey(songId: Long, preferredQuality: String, useFallbackNamespace: Boolean): String =
        PlaybackMediaItemFactory.neteaseCacheKey(songId, preferredQuality, useFallbackNamespace)

    internal fun buildNeteasePreviewCacheKey(songId: Long, preferredQuality: String): String =
        PlaybackMediaItemFactory.neteasePreviewCacheKey(songId, preferredQuality)

    /**
     * 键必须在解析前确定, 预取与播放才能对齐同一份缓存
     * 所以不能并入解析后才知道的 itag, 同键下的表示变化由缓存失效兜底
     */
    internal fun computeYouTubeCacheKey(videoId: String, preferredQuality: String = trafficAwarePlaybackQuality.effectiveYouTubeQuality(), preferM4a: Boolean = YOUTUBE_PLAYBACK_PREFER_M4A): String =
        PlaybackMediaItemFactory.youtubeCacheKey(videoId, preferredQuality, preferM4a)

    internal fun buildMediaItem(song: SongItem, url: String, cacheKey: String, mimeType: String? = null, allowCustomCacheKey: Boolean = true): MediaItem =
        playbackMediaItems.buildMediaItem(song, url, cacheKey, mimeType, allowCustomCacheKey)

    internal fun applyWakeModeForPlaybackUrl(url: String?) {
        playbackTransportOwner.applyWakeModeForUrl(url)
    }

    fun updateInteractiveNowPlayingVisible(visible: Boolean) = progressUpdates.updateInteractiveNowPlayingVisible(visible)

    internal fun cancelVolumeFade(resetToFull: Boolean = false) =
        playbackVolume.cancelVolumeFade(resetToFull)

    internal fun cancelPendingPauseRequest(resetVolumeToFull: Boolean = false) =
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull)

    /** 未预读偏好的入口同样要遵循用户的缓存上限，包括 0 表示关闭缓存；快照缺失时上限按未知处理 */
    fun initialize(app: Application) = initialization.initializeWithoutPreloadImpl(app)

    fun initializePreloaded(
        app: Application,
        startupPlaybackPreferences: PlaybackPreferenceSnapshot,
        restoredStateSnapshot: RestoredPlayerStateSnapshot? = null
    ) = initializePreloadedRestoration(
        app, startupPlaybackPreferences, restoredStateSnapshot?.let { RestoredPlayerStatePreload.Completed(it) }
            ?: RestoredPlayerStatePreload.NeedsFallback
    )

    fun initializePreloadedRestoration(app: Application, startupPlaybackPreferences: PlaybackPreferenceSnapshot, restorationPreload: RestoredPlayerStatePreload) =
        initialization.initializeImpl(app, startupPlaybackPreferences.maxCacheSizeBytes, startupPlaybackPreferences, restorationPreload)
    suspend fun clearCache(
        clearAudio: Boolean = true,
        clearImage: Boolean = true
    ): Pair<Boolean, String> = cacheClearing.clearCacheImpl(clearAudio, clearImage)

    suspend fun clearStorageCaches(options: StorageCacheClearOptions): PlayerCacheClearOutcome =
        storageCacheMaintenance.clearStorageCaches(options)

    suspend fun estimateStorageCacheClear(retainRecentSongs: Int): PlayerCacheClearEstimate =
        storageCacheMaintenance.estimateStorageCacheClear(retainRecentSongs)

    internal fun ensureInitialized() = initialization.ensureInitializedImpl()
    internal fun updateAudioOffloadPreferences(reason: String) = audioOffload.updateAudioOffloadPreferences(reason)
    internal fun applyCompatiblePlayback() = audioOffload.applyCompatiblePlayback()
    internal fun handleUsbExclusivePlaybackSettingChanged(enabled: Boolean) = audioRouteControl.handleUsbExclusivePlaybackSettingChanged(enabled)
    internal fun cancelUsbExclusiveRecovery(reason: String) = audioRouteControl.cancelUsbExclusiveRecovery(reason)
    fun updateUsbExclusiveForegroundState(foreground: Boolean, reason: String) {
        usbExclusiveLivenessOwner.updateForegroundState(foreground, reason)
        if (foreground) playbackProgressTicker.requestRefresh()
    }
    fun recoverUsbExclusivePlaybackOnForeground(reason: String) = usbExclusiveLivenessOwner.recoverOnForeground(reason)
    internal fun retryUsbExclusivePlayback(reason: String) = usbPlaybackRouteOwner.retry(reason)
    internal fun scheduleUsbExclusiveTransportRecovery(reason: String) = usbPlaybackRouteOwner.scheduleTransportRecovery(reason)
    internal fun markUsbExclusiveNativePathActive(reason: String) = usbPlaybackRouteOwner.markNativePathActive(reason)
    internal fun tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure(reason: String, runtimeReport: String): Boolean =
        usbPlaybackRouteOwner.recoverAfterTransferFailure(reason, runtimeReport)
    internal fun stopPlaybackAfterUsbExclusiveNativeFailure(reason: String) = usbPlaybackRouteOwner.stopAfterNativeFailure(reason)
    internal fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean = false): Boolean =
        usbPlaybackRouteOwner.recoverIfUnhealthy(reason, forceRecovery)
    internal fun scheduleUsbExclusivePlaybackResumeAfterDeviceAttach(reason: String) = usbInterruptedPlaybackOwner.scheduleResumeAfterDeviceAttach(reason)
    internal fun scheduleUsbAudioSinkReconfiguration(reason: String, allowWhilePlaybackActive: Boolean = false, bypassCooldown: Boolean = false) =
        usbSinkRouteOwner.schedule(reason, allowWhilePlaybackActive, bypassCooldown)

    fun prefetchYouTubeQueueWindow(
        playlist: List<SongItem>,
        startIndex: Int,
        source: String = "manual"
    ) = youtubePrefetch.prefetchQueueWindow(
        playlist = playlist,
        startIndex = startIndex,
        source = source
    )

    fun prefetchYouTubePlayableUrlWindow(
        playlist: List<SongItem>,
        startIndex: Int,
        source: String = "manual_url_only"
    ) = youtubePrefetch.prefetchPlayableUrlWindow(
        playlist = playlist,
        startIndex = startIndex,
        source = source
    )

    fun handleAudioBecomingNoisy(): Boolean = audioRouteControl.handleAudioBecomingNoisyImpl()

    internal fun refreshCurrentSongUrl(
        resumePositionMs: Long,
        allowFallback: Boolean,
        reason: String,
        bypassCooldown: Boolean = false,
        fallbackSeekPositionMs: Long? = null,
        resumePlaybackAfterRefresh: Boolean = true,
        resumedPlaybackCommandSource: PlaybackCommandSource? = null,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        cacheKeyToInvalidateBeforeResolve: String? = null,
        allowLocalSongRecovery: Boolean = false
    ) = urlRefresher.refreshCurrentSongUrlImpl(
        resumePositionMs = resumePositionMs,
        allowFallback = allowFallback,
        reason = reason,
        bypassCooldown = bypassCooldown,
        fallbackSeekPositionMs = fallbackSeekPositionMs,
        resumePlaybackAfterRefresh = resumePlaybackAfterRefresh,
        resumedPlaybackCommandSource = resumedPlaybackCommandSource,
        youtubeRecoveryStrategy = youtubeRecoveryStrategy,
        cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
        allowLocalSongRecovery = allowLocalSongRecovery
    )

    internal fun handleTrackEndedIfNeeded(source: String) =
        queueNavigation.handleTrackEndedIfNeededImpl(source)

    internal fun flushPlaybackStatsBlocking(reason: String, stopTracking: Boolean = false) =
        playbackStatsOwner.flushBlocking(reason, stopTracking, writesEnabled = initialized)

    fun flushPlaybackStatsAsync(reason: String, stopTracking: Boolean = false) =
        playbackStatsOwner.flushAsync(reason, stopTracking, writesEnabled = initialized)

    fun playPlaylist(
        songs: List<SongItem>,
        startIndex: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        playbackStartCommands.playPlaylistImpl(songs.withSavedInfo(), startIndex, commandSource)
    }

    fun playLocalPlaylist(
        playlistId: Long,
        songs: List<SongItem>,
        startIndex: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        playbackStartCommands.playPlaylistImpl(songs, startIndex, commandSource, localPlaylistId = playlistId)
    }

    fun playBiliVideoParts(videoInfo: VideoBasicInfo, startIndex: Int, coverUrl: String) =
        playbackStartCommands.playBiliVideoPartsImpl(videoInfo, startIndex, coverUrl)

    internal fun pauseImpl(
        forcePersist: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        allowFadeOut: Boolean = true,
        preserveMutedVolume: Boolean = false,
        debugReason: String = "pause_internal",
        flushPlayerOutput: Boolean = false,
    ) = playbackTransport.pauseImpl(forcePersist, commandSource, allowFadeOut, preserveMutedVolume, debugReason, flushPlayerOutput)

    internal fun advanceAfterPlaybackFailure(source: String, commandSource: PlaybackCommandSource = playbackAttempt.commandSource) =
        queueNavigation.advanceAfterPlaybackFailure(source, commandSource)

    fun play(commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL) =
        eventChannels.transportControl(commandSource) { playbackTransport.playImpl(commandSource) }

    fun pause(forcePersist: Boolean = false, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL) =
        eventChannels.transportControl(commandSource) { playbackTransport.pauseImpl(forcePersist, commandSource) }

    fun togglePlayPause() = eventChannels.transportControl { playbackTransport.togglePlayPauseImpl() }

    internal fun restoreAudioRouteMute() = eventChannels.transportControl { playbackVolume.restoreAudioRouteMute() }

    fun togglePlayPauseWithoutFade() = eventChannels.transportControl { playbackTransport.togglePlayPauseImpl(allowFade = false) }

    fun seekTo(
        positionMs: Long,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) = seek.seekToImpl(positionMs, commandSource)

    fun next(
        force: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) = eventChannels.transportControl(commandSource) { queueNavigation.nextImpl(force, commandSource) }

    fun previous(commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL) =
        eventChannels.transportControl(commandSource) { queueNavigation.previousImpl(commandSource) }

    fun cycleRepeatMode(commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL) =
        queueNavigation.cycleRepeatModeImpl(commandSource)

    fun release() = playerRelease.releaseImpl()

    fun setShuffle(
        enabled: Boolean,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) = eventChannels.shuffleControl(enabled, commandSource) { queueNavigation.setShuffleImpl(enabled, commandSource) }

    fun applyListenTogetherPlaybackMode(repeatMode: Int?, shuffleEnabled: Boolean?) =
        queueNavigation.applyListenTogetherPlaybackModeImpl(repeatMode, shuffleEnabled)

    internal fun stopProgressUpdates() = progressUpdates.stopProgressUpdatesImpl()

    internal fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean = false) =
        playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)

    fun hasItems(): Boolean = currentPlaylist.isNotEmpty()

    fun addCurrentToFavorites() = currentSongFavorites.addCurrentToFavorites()

    fun removeCurrentFromFavorites() = currentSongFavorites.removeCurrentFromFavorites()

    fun toggleCurrentFavorite() = currentSongFavorites.toggleCurrentFavorite()

    fun addCurrentToPlaylist(playlistId: Long) = currentSongFavorites.addCurrentToPlaylist(playlistId)

    fun playBiliVideoAsAudio(videos: List<BiliVideoItem>, startIndex: Int) =
        playbackStartCommands.playBiliVideoAsAudioImpl(videos, startIndex)

    @Suppress("unused")
    suspend fun getNeteaseLyrics(songId: Long): List<LyricEntry> =
        lyricsLoader.getNeteaseLyrics(songId)

    @Suppress("unused")
    suspend fun getNeteaseTranslatedLyrics(songId: Long): List<LyricEntry> =
        lyricsLoader.getNeteaseTranslatedLyrics(songId)

    @Suppress("unused")
    suspend fun getNeteaseRomanizedLyrics(songId: Long): List<LyricEntry> =
        lyricsLoader.getNeteaseRomanizedLyrics(songId)

    suspend fun getPreferredNeteaseLyricContent(songId: Long): String =
        lyricsLoader.getPreferredNeteaseLyricContent(songId)

    suspend fun getPreferredNeteaseRomanizedLyricContent(songId: Long): String =
        lyricsLoader.getPreferredNeteaseRomanizedLyricContent(songId)

    suspend fun getTranslatedLyrics(
        song: SongItem,
        skipPreferredSource: Boolean = false
    ): List<LyricEntry> = lyricsLoader.getTranslatedLyrics(song, skipPreferredSource)

    suspend fun getRomanizedLyrics(song: SongItem): List<LyricEntry> =
        lyricsLoader.getRomanizedLyrics(song)

    suspend fun getLyrics(
        song: SongItem,
        skipPreferredSource: Boolean = false
    ): List<LyricEntry> = lyricsLoader.getLyrics(song, skipPreferredSource)

    suspend fun getPreferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference
    ): PreferredLyricSourceResult? = lyricsLoader.getPreferredLyricSourceResult(song, preference)

    fun getCachedOriginalLyrics(song: SongItem): List<LyricEntry>? {
        if (song.channelId != moe.ouom.neriplayer.data.model.server.ServerSongRef.CHANNEL &&
            song.mediaUri?.startsWith("neri-server://") != true) return null
        if (!PlayerDependencies.isInitialized()) return null
        return PlayerDependencies.repositories.subsonicRepository?.cachedLyrics(song)
    }

    fun getCachedPreferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference,
        preferWordTimed: Boolean
    ): PreferredLyricSourceResult? = PlayerLyricsProvider.peekPreferredLyricSourceResult(
        song = song,
        preference = preference,
        preferWordTimed = preferWordTimed
    )

    fun playFromQueue(
        index: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) = eventChannels.transportControl(commandSource) { playbackStartCommands.playFromQueueImpl(index, commandSource) }

    fun replaceCurrentInQueueAndPlay(
        song: SongItem,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) = queueCommands.replaceCurrentInQueueAndPlayImpl(song, commandSource)

    fun addToQueueNext(song: SongItem) = queueCommands.addToQueueNextImpl(song)
    fun addToQueueEnd(song: SongItem) = queueCommands.addToQueueEndImpl(song)
    fun placeQueueItem(row: Int, song: SongItem, placement: QueueInsertPlacement) = queueCommands.placeQueueItemImpl(row, song, placement)

    /** 一次放进很多首歌，按 [songs] 的顺序。要先确认音量时返回 0，确认以后歌进了队列才调用 [onLater] */
    fun addToQueueNext(songs: List<SongItem>, onLater: (QueueBatchResult) -> Unit = {}): QueueBatchResult = queueCommands.addAllToQueueImpl(songs, QueueInsertPlacement.NEXT, onLater)
    fun addToQueueEnd(songs: List<SongItem>, onLater: (QueueBatchResult) -> Unit = {}): QueueBatchResult = queueCommands.addAllToQueueImpl(songs, QueueInsertPlacement.END, onLater)

    fun moveQueueItem(fromIndex: Int, toIndex: Int) = queueCommands.moveQueueItemImpl(fromIndex, toIndex)

    fun moveRoomQueueEntry(targetId: String, anchorId: String?, placement: String): Boolean =
        queueCommands.moveRoomQueueEntryImpl(targetId, anchorId, placement)

    fun removeQueueItem(index: Int) = queueCommands.removeQueueItemImpl(index)

    fun removeQueueItems(indices: Set<Int>) = queueCommands.removeQueueItemsImpl(indices)

    fun reorderQueue(queue: List<SongItem>, currentIndexInQueue: Int) =
        queueCommands.reorderQueueImpl(queue, currentIndexInQueue)

    fun setHeartbeatMode(mode: Int, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, userInitiated: Boolean = commandSource == PlaybackCommandSource.LOCAL) =
        heartbeat.setHeartbeatMode(mode, commandSource, userInitiated)

    fun disableHeartbeatForListenTogetherRoom() = heartbeat.disableHeartbeatForListenTogetherRoom()
    val heartbeatModeFlow: StateFlow<Int> get() = heartbeat.heartbeatModeFlow
    val heartbeatCandidateExhaustedFlow: StateFlow<Boolean> get() = heartbeat.heartbeatCandidateExhaustedFlow
    val heartbeatRoomAutoOffFlow: StateFlow<Int> get() = heartbeat.heartbeatRoomAutoOffFlow
    val heartbeatRoomRejectedFlow: StateFlow<Int> get() = heartbeat.heartbeatRoomRejectedFlow

    internal fun applyRemoteQueueUpdate(queue: List<SongItem>, currentIndexInQueue: Int) =
        queueCommands.applyRemoteQueueUpdateImpl(queue, currentIndexInQueue)
    internal fun currentListenTogetherShareableStreamUrls(): List<String> = listenTogetherStreams.currentListenTogetherShareableStreamUrls()
    internal fun currentPlaybackRequiresListenTogetherAuthoritativeStream(): Boolean = listenTogetherStreams.currentPlaybackRequiresListenTogetherAuthoritativeStream()
    internal fun suspendPlaybackForServiceRestart(reason: String) = serviceRestart.suspendPlaybackForServiceRestart(reason)
    internal fun scheduleRestoredLocalSourceValidation(scope: CoroutineScope, onSourceUnavailable: () -> Unit): Job =
        statePersistence.scheduleRestoredLocalSourceValidation(scope, onSourceUnavailable)
    internal fun scheduleRestoredPlaybackResume(scope: CoroutineScope, onSourceUnavailable: () -> Unit = {}, onResumed: () -> Unit): Job =
        statePersistence.scheduleRestoredPlaybackResume(scope, onSourceUnavailable, onResumed)
    internal fun scheduleStatePersist(
        positionMs: Long = playbackPositionFlow.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean = currentPlaylist.isNotEmpty() && statePersistence.shouldResumePlaybackSnapshot(),
        debounceMs: Long = STATE_PERSIST_DEBOUNCE_MS
    ) = statePersistence.scheduleStatePersist(positionMs, shouldResumePlayback, debounceMs)

    suspend fun resumeRestoredPlaybackIfNeeded(): Long? = statePersistence.resumeRestoredPlaybackIfNeededImpl()

    fun suppressFutureAutoResumeForCurrentSession(forcePersist: Boolean = false) =
        statePersistence.suppressFutureAutoResumeForCurrentSessionImpl(forcePersist)

    suspend fun updateSongCustomInfo(
        originalSong: SongItem,
        customCoverUrl: String?,
        customName: String?,
        customArtist: String?,
        restoreBaseCover: Boolean = false,
        restoreBaseName: Boolean = false,
        restoreBaseArtist: Boolean = false,
        clearMatchedMetadata: Boolean = false,
        writeLocalMetadata: Boolean = false,
        writeLyrics: Boolean = false,
        persistManualRemoteCover: Boolean = false,
        restoreBaseLyrics: Boolean = false
    ) = customMetadata.updateSongCustomInfoImpl(
        originalSong,
        customCoverUrl,
        customName,
        customArtist,
        restoreBaseCover,
        restoreBaseName,
        restoreBaseArtist,
        clearMatchedMetadata,
        writeLocalMetadata,
        writeLyrics,
        persistManualRemoteCover,
        restoreBaseLyrics
    )

    fun hydrateSongMetadata(originalSong: SongItem, updatedSong: SongItem) =
        metadataPublication.hydrateSongMetadataImpl(originalSong, updatedSong)

    suspend fun updateUserLyricOffset(songToUpdate: SongItem, newOffset: Long) =
        lyricOffsetEditor.updateUserLyricOffset(songToUpdate, newOffset)

    suspend fun rebaseUserLyricOffsetsForSource(
        targetSource: MusicPlatform,
        previousDefaultOffsetMs: Long,
        newDefaultOffsetMs: Long
    ) = lyricOffsetEditor.rebaseUserLyricOffsetsForSource(targetSource, previousDefaultOffsetMs, newDefaultOffsetMs)

    @Suppress("unused")
    suspend fun updateSongLyrics(songToUpdate: SongItem, newLyrics: String?): Boolean =
        lyricPersistence.updateSongLyricsImpl(songToUpdate, newLyrics)

    @Suppress("unused")
    suspend fun updateSongTranslatedLyrics(songToUpdate: SongItem, newTranslatedLyrics: String?): Boolean =
        lyricPersistence.updateSongTranslatedLyricsImpl(songToUpdate, newTranslatedLyrics)

    /** 批量嵌入词图专用：文件写入可与其他歌曲并行，只有状态发布进入元数据锁 */
    suspend fun embedLocalSongAssets(song: SongItem, embedding: LocalSongAssetEmbedding): LocalMediaMetadataWriteOutcome =
        localAssets.embedLocalSongAssetsImpl(song, embedding)

    suspend fun updateSongLyricsAndTranslation(
        songToUpdate: SongItem,
        newLyrics: String?,
        newTranslatedLyrics: String?,
        newRomanizedLyrics: String? = null,
        writeLocalMetadata: Boolean = false,
        persistLocalSidecars: Boolean = true,
        syncDownloadedMetadata: Boolean = true,
        userEdited: Boolean = true
    ): Boolean = lyricPersistence.updateSongLyricsAndTranslationImpl(
        songToUpdate = songToUpdate,
        newLyrics = newLyrics,
        newTranslatedLyrics = newTranslatedLyrics,
        newRomanizedLyrics = newRomanizedLyrics,
        writeLocalMetadata = writeLocalMetadata,
        persistLocalSidecars = persistLocalSidecars,
        syncDownloadedMetadata = syncDownloadedMetadata,
        userEdited = userEdited
    )
}
