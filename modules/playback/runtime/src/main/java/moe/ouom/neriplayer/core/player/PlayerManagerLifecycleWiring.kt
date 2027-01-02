package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.output.PlaybackAudioOffload
import moe.ouom.neriplayer.core.player.audio.route.PlaybackAudioRouteControl
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.AppLocalInsightPort
import moe.ouom.neriplayer.core.player.insight.AppTrackInsightPort
import moe.ouom.neriplayer.core.player.insight.DownloadedInsightWorker
import moe.ouom.neriplayer.core.player.prepare.AutoPrepareWorker
import moe.ouom.neriplayer.core.player.insight.PlayerManagerPlayingMediaPort
import moe.ouom.neriplayer.core.player.insight.TrackInsightObserver
import moe.ouom.neriplayer.core.player.insight.TrackInsightOwner
import moe.ouom.neriplayer.core.player.lifecycle.NeteaseInputFormat
import moe.ouom.neriplayer.core.player.lifecycle.PlaybackCacheClearing
import moe.ouom.neriplayer.core.player.lifecycle.PlayerInitialization
import moe.ouom.neriplayer.core.player.lifecycle.PlayerManagerReleasePort
import moe.ouom.neriplayer.core.player.lifecycle.PlayerRelease
import moe.ouom.neriplayer.core.player.lifecycle.StorageCacheMaintenance
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackEngineFactory
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackEngineFactoryPort
import moe.ouom.neriplayer.core.player.lifecycle.quality.OtherQualityCacheCleanup
import moe.ouom.neriplayer.core.player.lifecycle.quality.PreferencesQualityHoldStore
import moe.ouom.neriplayer.core.player.lifecycle.quality.chosenQualitiesFlow
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.settings.CacheAndQualitySettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.LyricSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.OutputSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlaybackBehaviorSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerStartupPreferences
import moe.ouom.neriplayer.core.player.lifecycle.settings.SoundSettingsObservers
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsetsOwner
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistenceSnapshot
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongLyricPersistence
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.report.PlatformPlayHistoryObserver
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

internal object PlayerManagerLifecycleWiring {
    fun createAudioOffload(
        engine: PlayerEngineHandles,
        session: PlayerRuntimeSession,
        preferences: PlayerPreferencesOwner,
        audioEffects: AudioEffectsOwner,
        currentMedia: CurrentPlaybackMediaOwner
    ): PlaybackAudioOffload = PlaybackAudioOffload(engine, session, preferences, audioEffects, currentMedia)

    fun createAudioRouteControl(session: PlayerRuntimeSession): PlaybackAudioRouteControl = PlaybackAudioRouteControl(session)

    fun createCacheClearing(engine: PlayerEngineHandles): PlaybackCacheClearing = PlaybackCacheClearing(engine)

    fun createInitialization(
        engine: PlayerEngineHandles,
        session: PlayerRuntimeSession,
        preferences: PlayerPreferencesOwner,
        fade: PlaybackFadePreferencesOwner,
        lyricOffsets: LyricSourceDefaultOffsetsOwner,
        audioEffects: AudioEffectsOwner,
        audioOffload: PlaybackAudioOffload,
        neteaseInputFormat: NeteaseInputFormat,
        nowPlaying: NowPlayingStateOwner,
        queue: PlayerQueueStateStore,
        queueBindings: PlayerQueueSessionBindings,
        localPlaylists: LocalPlaylistsMirror,
        dlnaPlayback: DlnaPlaybackBridge,
        externalLyricOutput: ExternalLyricOutputOwner,
        lyricSettings: LyricSettingsObservers,
        playHistory: PlatformPlayHistoryObserver,
        cacheAndQualitySettings: CacheAndQualitySettingsObservers,
        playbackBehaviorSettings: PlaybackBehaviorSettingsObservers,
        soundSettings: SoundSettingsObservers,
        outputSettings: OutputSettingsObservers,
        lyricPersistence: SongLyricPersistence,
        statePersistence: PlayerStatePersistence,
        stateCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
        stateWriter: PlaybackStateWriter,
        stateClock: PlaybackStatePersistClock,
        playbackProgress: PlaybackProgressOwner,
        urlRefresh: PlaybackUrlRefreshState,
        status: PlaybackStatusOwner,
        storageCache: StorageCacheMaintenance
    ): PlayerInitialization = PlayerInitialization(
        engine = engine,
        runtimeSession = session,
        startupPreferences = PlayerStartupPreferences(session, preferences, fade, lyricOffsets, audioEffects),
        engineFactory = PlaybackEngineFactory(
            engine, session, nowPlaying, preferences, audioEffects, audioOffload, neteaseInputFormat,
            { PlayerDependencies.repositories }, PlayerManagerPlaybackEngineFactoryPort
        ),
        settingsObservers = PlayerSettingsObservers(
            engine, session, externalLyricOutput, lyricSettings, playHistory,
            createTrackInsightObserver(engine, nowPlaying), cacheAndQualitySettings,
            playbackBehaviorSettings, soundSettings, outputSettings, lyricPersistence,
            createOtherQualityCleanup(engine, status, storageCache), queue.playlistFlow, queueBindings.playlistStarts
        ),
        audioEffectsOwner = audioEffects,
        dlnaPlayback = dlnaPlayback,
        localPlaylists = localPlaylists,
        externalLyricOutput = externalLyricOutput,
        queueStore = queue,
        queueSessionBindings = queueBindings,
        nowPlaying = nowPlaying,
        statePersistence = statePersistence,
        statePersistenceCoordinator = stateCoordinator,
        statePersistenceWriter = stateWriter,
        statePersistClock = stateClock,
        playbackProgressOwner = playbackProgress,
        urlRefresh = urlRefresh
    )

    private fun createOtherQualityCleanup(
        engine: PlayerEngineHandles,
        status: PlaybackStatusOwner,
        storageCache: StorageCacheMaintenance
    ): OtherQualityCacheCleanup = OtherQualityCacheCleanup(
        chosenQualities = { PlayerDependencies.repositories.settingsRepo.chosenQualitiesFlow() },
        holdStore = { PreferencesQualityHoldStore(engine.application) },
        removeIdleAudio = storageCache::removeIdleAudio,
        isPlaying = { status.isPlaying.value }
    )

    private fun createTrackInsightObserver(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner
    ): TrackInsightObserver = TrackInsightObserver(
        TrackInsightOwner(
            AppTrackInsightPort(
                { engine.application },
                { TrackInsightRepository.getInstance(engine.application) },
                { NeteaseTrackInsightSource(PlayerDependencies.repositories.neteaseClient) },
                PlayerManagerPlayingMediaPort
            ),
            AppLocalInsightPort.analysisDispatcher
        ),
        nowPlaying,
        { PlayerDependencies.repositories.settingsRepo },
        { enabled -> DownloadedInsightWorker.schedule(engine.application, enabled) },
        { enabled -> AutoPrepareWorker.schedule(engine.application, enabled) }
    )

    fun createRelease(
        engine: PlayerEngineHandles,
        session: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queue: PlayerQueueStateStore,
        preferences: PlayerPreferencesOwner,
        playbackProgress: PlaybackProgressOwner,
        resume: PlaybackResumeOwner,
        volume: PlaybackVolumeOwner,
        status: PlaybackStatusOwner,
        attempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        localPlaylists: LocalPlaylistsMirror,
        externalLyricOutput: ExternalLyricOutputOwner,
        progressUpdates: PlaybackProgressUpdates,
        stateCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
        stateWriter: PlaybackStateWriter,
        urlRefresh: PlaybackUrlRefreshState,
        startupWatchdog: PlaybackStartupWatchdog,
        runtimeWatchdog: PlaybackRuntimeWatchdog,
        playbackCandidates: PlaybackCandidateFailover,
        genericUrlPrefetch: GenericUrlPrefetchOwner
    ): PlayerRelease = PlayerRelease(
        engine = engine,
        runtimeSession = session,
        nowPlaying = nowPlaying,
        queueStore = queue,
        playerPreferences = preferences,
        playbackProgressOwner = playbackProgress,
        playbackResume = resume,
        playbackVolume = volume,
        playbackStatus = status,
        playbackAttempt = attempt,
        currentMedia = currentMedia,
        localPlaylists = localPlaylists,
        externalLyricOutput = externalLyricOutput,
        progressUpdates = progressUpdates,
        statePersistenceCoordinator = stateCoordinator,
        statePersistenceWriter = stateWriter,
        urlRefresh = urlRefresh,
        playbackStartupWatchdog = startupWatchdog,
        playbackRuntimeWatchdog = runtimeWatchdog,
        playbackCandidates = playbackCandidates,
        genericUrlPrefetch = genericUrlPrefetch,
        port = PlayerManagerReleasePort
    )

    fun createStorageCacheMaintenance(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        media: CurrentPlaybackMediaOwner,
        attempt: PlaybackAttemptOwner,
        playbackLock: Any,
        urlCache: PlaybackUrlCache
    ): StorageCacheMaintenance = StorageCacheMaintenance(
        engine, nowPlaying, media, attempt, playbackLock,
        { PlayerDependencies.repositories.playHistoryRepo }, urlCache
    )
}
