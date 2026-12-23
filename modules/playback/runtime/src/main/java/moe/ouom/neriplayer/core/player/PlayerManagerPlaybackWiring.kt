package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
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
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.PlaybackQueueNavigation
import moe.ouom.neriplayer.core.player.playback.PlaybackTransport
import moe.ouom.neriplayer.core.player.playback.PlayerManagerPlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.ServerPlaybackRecovery
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.seek.PlaybackSeek
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.ModPlaybackGate
import moe.ouom.neriplayer.core.player.playback.start.PlaybackStartCommands
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerPlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.PlayerManagerSongPlaybackStartTransportPort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStart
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
        eventChannels: PlayerEventChannels
    ): SongPlaybackStart = SongPlaybackStart(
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
        playbackRuntimeWatchdog = playbackRuntimeWatchdog,
        playbackCandidates = playbackCandidates,
        urlRefresh = urlRefresh,
        currentMedia = currentMedia,
        externalLyricOutput = externalLyricOutput,
        listenTogetherGate = listenTogetherGate,
        playbackDemand = playbackDemand,
        youtubePrefetch = youtubePrefetch,
        genericUrlPrefetch = genericUrlPrefetch,
        dlnaPlayback = dlnaPlayback,
        serverRecovery = serverRecovery,
        urlRefresher = urlRefresher,
        songUrlResolver = songUrlResolver,
        listenTogetherStreams = listenTogetherStreams,
        playbackCacheDescriptors = playbackCacheDescriptors,
        playbackMediaItems = playbackMediaItems,
        lateLongFormResume = lateLongFormResume,
        mutations = mutations,
        localRepo = { PlayerManager.localRepo },
        downloads = { PlayerDependencies.downloads },
        metadataPublication = metadataPublication,
        managedStart = managedStart,
        progressUpdates = progressUpdates,
        eventChannels = eventChannels,
        failureRecovery = playbackFailureRecoveryOwner,
        modGate = ModPlaybackGate(PlayerManager.trafficAwarePlaybackQuality::chooseFor) { PlayerDependencies.repositories.modGate },
        lifecycle = PlayerManagerPlaybackLifecyclePort,
        songPublication = PlayerManagerPlaybackSongPublicationPort,
        transportPort = PlayerManagerSongPlaybackStartTransportPort
    )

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
        queueSessionBindings = queueSessionBindings,
        heartbeat = heartbeat,
        songPlaybackStart = songPlaybackStart,
        queueNavigation = queueNavigation,
        eventChannels = eventChannels,
        lifecycle = PlayerManagerPlaybackLifecyclePort,
        commandGuard = PlayerManagerPlaybackCommandGuardPort
    )
}
