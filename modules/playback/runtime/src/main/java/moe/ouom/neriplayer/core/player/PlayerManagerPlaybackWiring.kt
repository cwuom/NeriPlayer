package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.playback.LateLongFormResume
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.PlaybackQueueNavigation
import moe.ouom.neriplayer.core.player.playback.PlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.PlaybackTransport
import moe.ouom.neriplayer.core.player.playback.PlayerManagerPlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.ServerPlaybackRecovery
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.seek.PlaybackSeek
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.ModPlaybackGate
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.PlaybackStartCommands
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerSongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.playback.start.stage.PendingMediaLoad
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackRequestOpening
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackSongHydration
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackSourceResolution
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartAdmission
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartAnnouncement
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartPrefetch
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartRun
import moe.ouom.neriplayer.core.player.playback.start.stage.PlayerMediaLoader
import moe.ouom.neriplayer.core.player.playback.start.stage.ResolvedMediaPublication
import moe.ouom.neriplayer.core.player.playback.start.stage.ResolvedMediaSelection
import moe.ouom.neriplayer.core.player.playback.start.stage.ResolvedMediaStart
import moe.ouom.neriplayer.core.player.playback.start.stage.UnplayableSongHandling
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.YouTubePrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.url.resolve.SongUrlResolver
import moe.ouom.neriplayer.core.player.watchdog.PlaybackProgressTicker
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository

internal object PlayerManagerPlaybackWiring {
    fun createManagedPlaybackStart(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackFade: PlaybackFadePreferencesOwner,
        playbackVolume: PlaybackVolumeOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog
    ): ManagedPlaybackStart = ManagedPlaybackStart(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        playerPreferences = playerPreferences,
        playbackFade = playbackFade,
        playbackVolume = playbackVolume,
        playbackStartupWatchdog = playbackStartupWatchdog,
        lifecycle = PlayerManagerPlaybackLifecyclePort
    )

    fun createPlaybackProgressUpdates(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playerPreferences: PlayerPreferencesOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        statePersistence: PlayerStatePersistence,
        playbackProgressOwner: PlaybackProgressOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
        playbackProgressTicker: PlaybackProgressTicker,
        urlRefresh: PlaybackUrlRefreshState,
        externalLyricOutput: ExternalLyricOutputOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        statePersistClock: PlaybackStatePersistClock,
        seek: PlaybackSeek
    ): PlaybackProgressUpdates = PlaybackProgressUpdates(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        playerPreferences = playerPreferences,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackAttempt = playbackAttempt,
        statePersistence = statePersistence,
        playbackProgressOwner = playbackProgressOwner,
        playbackStartupWatchdog = playbackStartupWatchdog,
        playbackRuntimeWatchdog = playbackRuntimeWatchdog,
        playbackProgressTicker = playbackProgressTicker,
        urlRefresh = urlRefresh,
        externalLyricOutput = externalLyricOutput,
        listenTogetherGate = listenTogetherGate,
        statePersistClock = statePersistClock,
        seek = seek
    )

    fun createSongPlaybackStart(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackFade: PlaybackFadePreferencesOwner,
        playbackVolume: PlaybackVolumeOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        statePersistence: PlayerStatePersistence,
        playbackProgressOwner: PlaybackProgressOwner,
        playbackResume: PlaybackResumeOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
        playbackCandidates: PlaybackCandidateFailover,
        urlRefresh: PlaybackUrlRefreshState,
        currentMedia: CurrentPlaybackMediaOwner,
        externalLyricOutput: ExternalLyricOutputOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        playbackDemand: PlaybackDemandTracker,
        youtubePrefetch: YouTubePrefetchOwner,
        genericUrlPrefetch: GenericUrlPrefetchOwner,
        dlnaPlayback: DlnaPlaybackBridge,
        serverRecovery: ServerPlaybackRecovery,
        urlRefresher: PlaybackUrlRefresher,
        songUrlResolver: SongUrlResolver,
        listenTogetherStreams: ListenTogetherStreams,
        playbackCacheDescriptors: PlaybackCacheDescriptors,
        playbackMediaItems: PlaybackMediaItems,
        lateLongFormResume: LateLongFormResume,
        mutations: SongMetadataMutations,
        metadataPublication: SongMetadataPublication,
        managedStart: ManagedPlaybackStart,
        progressUpdates: PlaybackProgressUpdates,
        eventChannels: PlayerEventChannels,
        localRepo: () -> LocalPlaylistRepository = { PlayerManager.localRepo },
        downloads: () -> PlayerDownloadAccess = { PlayerDependencies.downloads },
        failureRecovery: PlaybackFailureRecoveryOwner = playbackFailureRecoveryOwner,
        modGate: ModPlaybackGate = ModPlaybackGate(PlayerManager.trafficAwarePlaybackQuality::chooseFor) { PlayerDependencies.repositories.modGate },
        lifecycle: PlaybackLifecyclePort = PlayerManagerPlaybackLifecyclePort,
        songPublication: PlaybackSongPublicationPort = PlayerManagerPlaybackSongPublicationPort,
        transportPort: SongPlaybackStartTransportPort = PlayerManagerSongPlaybackStartTransportPort
    ): SongPlaybackStart {
        val prefetch = PlaybackStartPrefetch(
            engine, nowPlaying, queueStore, currentMedia, playbackDemand, playbackMediaItems, youtubePrefetch, genericUrlPrefetch
        )
        val resolvedStart = ResolvedMediaStart(
            playbackFade, playbackVolume, playbackAttempt, statePersistence, listenTogetherGate, transportPort, prefetch,
            selection = ResolvedMediaSelection(
                nowPlaying, playbackAttempt, playbackCandidates, currentMedia, playbackCacheDescriptors, playbackMediaItems
            ),
            publication = ResolvedMediaPublication(
                runtimeSession, nowPlaying, statePersistence, playbackProgressOwner, currentMedia, externalLyricOutput,
                listenTogetherGate, eventChannels, lifecycle
            ),
            loader = PlayerMediaLoader(
                engine, runtimeSession, playbackStatus, playbackAttempt, playbackProgressOwner, playbackResume,
                playbackStartupWatchdog, managedStart, progressUpdates
            )
        )
        val playbackRun = PlaybackStartRun(
            runtimeSession, playbackAttempt, playbackResume,
            resolution = PlaybackSourceResolution(
                playerPreferences, playbackAttempt, listenTogetherGate, listenTogetherStreams, songUrlResolver, modGate
            ),
            unplayable = UnplayableSongHandling(
                queueStore, playbackAttempt, statePersistence, listenTogetherGate, serverRecovery, eventChannels,
                failureRecovery, modGate, transportPort
            ),
            resolvedStart = resolvedStart
        )
        return SongPlaybackStart(
            admission = PlaybackStartAdmission(
                engine, runtimeSession, playerPreferences, queueStore, playbackAttempt, playbackProgressOwner, urlRefresh, transportPort
            ),
            prefetch = prefetch,
            announcement = PlaybackStartAnnouncement(
                nowPlaying, playbackVolume, playbackResume, currentMedia, statePersistence, lifecycle, songPublication
            ),
            opening = PlaybackRequestOpening(
                engine, runtimeSession, playbackAttempt, listenTogetherGate, lateLongFormResume, prefetch
            ),
            hydration = PlaybackSongHydration(
                engine, runtimeSession, nowPlaying, queueStore, playbackAttempt, statePersistence, mutations,
                metadataPublication, songPublication, localRepo, downloads
            ),
            urlRefresher = urlRefresher,
            playbackProgressOwner = playbackProgressOwner,
            dlnaPlayback = dlnaPlayback,
            pendingLoad = PendingMediaLoad(
                engine, nowPlaying, playbackVolume, playbackStatus, playbackAttempt, playbackStartupWatchdog,
                playbackRuntimeWatchdog, playbackCandidates, progressUpdates
            ),
            playbackRun = playbackRun
        )
    }

    fun createPlaybackTransport(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackFade: PlaybackFadePreferencesOwner,
        playbackVolume: PlaybackVolumeOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        statePersistence: PlayerStatePersistence,
        playbackProgressOwner: PlaybackProgressOwner,
        playbackResume: PlaybackResumeOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        playbackCandidates: PlaybackCandidateFailover,
        urlRefresh: PlaybackUrlRefreshState,
        currentMedia: CurrentPlaybackMediaOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        playbackDemand: PlaybackDemandTracker,
        youtubePrefetch: YouTubePrefetchOwner,
        dlnaPlayback: DlnaPlaybackBridge,
        serverRecovery: ServerPlaybackRecovery,
        urlRefresher: PlaybackUrlRefresher,
        managedStart: ManagedPlaybackStart,
        progressUpdates: PlaybackProgressUpdates,
        songPlaybackStart: SongPlaybackStart,
        eventChannels: PlayerEventChannels
    ): PlaybackTransport = PlaybackTransport(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        playerPreferences = playerPreferences,
        playbackFade = playbackFade,
        playbackVolume = playbackVolume,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackAttempt = playbackAttempt,
        statePersistence = statePersistence,
        playbackProgressOwner = playbackProgressOwner,
        playbackResume = playbackResume,
        playbackStartupWatchdog = playbackStartupWatchdog,
        playbackCandidates = playbackCandidates,
        urlRefresh = urlRefresh,
        currentMedia = currentMedia,
        listenTogetherGate = listenTogetherGate,
        playbackDemand = playbackDemand,
        youtubePrefetch = youtubePrefetch,
        dlnaPlayback = dlnaPlayback,
        serverRecovery = serverRecovery,
        urlRefresher = urlRefresher,
        managedStart = managedStart,
        progressUpdates = progressUpdates,
        songPlaybackStart = songPlaybackStart,
        eventChannels = eventChannels,
        lifecycle = PlayerManagerPlaybackLifecyclePort,
        commandGuard = PlayerManagerPlaybackCommandGuardPort,
        songPublication = PlayerManagerPlaybackSongPublicationPort
    )

    fun createPlaybackQueueNavigation(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playbackFade: PlaybackFadePreferencesOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        statePersistence: PlayerStatePersistence,
        playbackProgressOwner: PlaybackProgressOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        heartbeat: PlaybackHeartbeat,
        managedStart: ManagedPlaybackStart,
        songPlaybackStart: SongPlaybackStart,
        playbackTransport: PlaybackTransport,
        eventChannels: PlayerEventChannels,
        statePersistenceWriter: PlaybackStateWriter,
        genericUrlPrefetch: GenericUrlPrefetchOwner
    ): PlaybackQueueNavigation = PlaybackQueueNavigation(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        playbackFade = playbackFade,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackAttempt = playbackAttempt,
        statePersistence = statePersistence,
        playbackProgressOwner = playbackProgressOwner,
        listenTogetherGate = listenTogetherGate,
        heartbeat = heartbeat,
        managedStart = managedStart,
        songPlaybackStart = songPlaybackStart,
        playbackTransport = playbackTransport,
        eventChannels = eventChannels,
        statePersistenceWriter = statePersistenceWriter,
        lifecycle = PlayerManagerPlaybackLifecyclePort,
        commandGuard = PlayerManagerPlaybackCommandGuardPort,
        songPublication = PlayerManagerPlaybackSongPublicationPort,
        genericUrlPrefetch = genericUrlPrefetch
    )

    fun createPlaybackStartCommands(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        statePersistence: PlayerStatePersistence,
        playbackResume: PlaybackResumeOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        queueSessionBindings: PlayerQueueSessionBindings,
        heartbeat: PlaybackHeartbeat,
        songPlaybackStart: SongPlaybackStart,
        queueNavigation: PlaybackQueueNavigation,
        eventChannels: PlayerEventChannels
    ): PlaybackStartCommands = PlaybackStartCommands(
        engine = engine,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackAttempt = playbackAttempt,
        statePersistence = statePersistence,
        playbackResume = playbackResume,
        playbackProgressOwner = playbackProgressOwner,
        queueSessionBindings = queueSessionBindings,
        heartbeat = heartbeat,
        songPlaybackStart = songPlaybackStart,
        queueNavigation = queueNavigation,
        eventChannels = eventChannels,
        lifecycle = PlayerManagerPlaybackLifecyclePort,
        commandGuard = PlayerManagerPlaybackCommandGuardPort
    )
}
