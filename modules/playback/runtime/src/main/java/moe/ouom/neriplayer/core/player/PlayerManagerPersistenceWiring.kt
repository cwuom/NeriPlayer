package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.dlna.playback.PlayerManagerDlnaPlaybackBridgePort
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.heartbeat.PlayerManagerPlaybackHeartbeatPort
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.settings.OutputSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerManagerOutputSettingsObserversPort
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResume
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeController
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeOwner
import moe.ouom.neriplayer.core.player.network.PlayerManagerPlaybackNetworkResumePort
import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import moe.ouom.neriplayer.core.player.persistence.metadata.LocalSongAssetWriter
import moe.ouom.neriplayer.core.player.persistence.PlaybackQueueCommands
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistenceSnapshot
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerLocalSongAssetWriterPort
import moe.ouom.neriplayer.core.player.persistence.PlayerManagerPlaybackQueueCommandsPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongCustomMetadataPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongLyricPersistencePort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongMetadataPublicationPort
import moe.ouom.neriplayer.core.player.persistence.metadata.PlayerManagerSongMetadataSearchPort
import moe.ouom.neriplayer.core.player.persistence.PlayerManagerStatePersistencePort
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongCustomMetadata
import moe.ouom.neriplayer.core.player.persistence.metadata.SongLyricPersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataSearch
import moe.ouom.neriplayer.core.player.persistence.playbackStateGson
import moe.ouom.neriplayer.core.player.playback.seek.PlaybackSeek
import moe.ouom.neriplayer.core.player.playback.seek.PlayerManagerPlaybackSeekPort
import moe.ouom.neriplayer.core.player.playback.PlayerManagerServerPlaybackRecoveryPort
import moe.ouom.neriplayer.core.player.playback.ServerPlaybackRecovery
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.service.lifecycle.PlaybackServiceRestart
import moe.ouom.neriplayer.core.player.service.lifecycle.PlayerManagerPlaybackServiceRestartPort
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlayerManagerListenTogetherStreamsPort
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog

internal object PlayerManagerPersistenceWiring {
    fun createOutputSettingsObservers(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        playerPreferences: PlayerPreferencesOwner
    ): OutputSettingsObservers = OutputSettingsObservers(
        engine = engine,
        runtimeSession = runtimeSession,
        playerPreferences = playerPreferences,
        settingsRepo = { settingsRepo },
        port = PlayerManagerOutputSettingsObserversPort
    )

    fun createServerPlaybackRecovery(
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        urlRefresh: PlaybackUrlRefreshState,
        persistence: PlayerStatePersistence
    ): ServerPlaybackRecovery = ServerPlaybackRecovery(
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        playerPreferences = playerPreferences,
        playbackProgressOwner = playbackProgressOwner,
        urlRefresh = urlRefresh,
        persistence = persistence,
        port = PlayerManagerServerPlaybackRecoveryPort
    )

    fun createPlaybackServiceRestart(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        playbackVolume: PlaybackVolumeOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        persistence: PlayerStatePersistence
    ): PlaybackServiceRestart = PlaybackServiceRestart(
        engine = engine,
        nowPlaying = nowPlaying,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        playbackVolume = playbackVolume,
        playbackStartupWatchdog = playbackStartupWatchdog,
        persistence = persistence,
        port = PlayerManagerPlaybackServiceRestartPort
    )

    fun createPlaybackSeek(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        externalLyricOutput: ExternalLyricOutputOwner,
        persistence: PlayerStatePersistence,
        dlnaPlayback: DlnaPlaybackBridge
    ): PlaybackSeek = PlaybackSeek(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        playerPreferences = playerPreferences,
        playbackProgressOwner = playbackProgressOwner,
        externalLyricOutput = externalLyricOutput,
        persistence = persistence,
        dlnaPlayback = dlnaPlayback,
        port = PlayerManagerPlaybackSeekPort
    )

    fun createPlaybackNetworkResumeController() = PlaybackNetworkResumeController(
        mainScope = { PlayerManager.mainScope },
        application = { PlayerManager.application }
    )

    fun createPlaybackNetworkResume(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner
    ): PlaybackNetworkResume = PlaybackNetworkResume(
        engine = engine,
        nowPlaying = nowPlaying,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        monitor = PlaybackNetworkResumeOwner,
        port = PlayerManagerPlaybackNetworkResumePort
    )

    fun createListenTogetherStreams(
        nowPlaying: NowPlayingStateOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality
    ): ListenTogetherStreams = ListenTogetherStreams(
        nowPlaying = nowPlaying,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        listenTogetherGate = listenTogetherGate,
        trafficAwarePlaybackQuality = trafficAwarePlaybackQuality,
        neteaseClient = { PlayerManager.neteaseClient },
        port = PlayerManagerListenTogetherStreamsPort
    )

    fun createPlaybackHeartbeat(
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        queueEdits: PlayerQueueEditOwner,
        playbackStatus: PlaybackStatusOwner,
        listenTogetherGate: ListenTogetherPlaybackGate
    ): PlaybackHeartbeat = PlaybackHeartbeat(
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        queueEdits = queueEdits,
        playbackStatus = playbackStatus,
        listenTogetherGate = listenTogetherGate,
        backgroundIo = PlayerDependencies::launchBackgroundIo,
        port = PlayerManagerPlaybackHeartbeatPort
    )

    fun createPlaybackQueueCommands(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        queueEdits: PlayerQueueEditOwner,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        heartbeat: PlaybackHeartbeat,
        persistence: PlayerStatePersistence,
        genericUrlPrefetch: GenericUrlPrefetchOwner
    ): PlaybackQueueCommands = PlaybackQueueCommands(
        engine = engine,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        queueEdits = queueEdits,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        heartbeat = heartbeat,
        persistence = persistence,
        genericUrlPrefetch = genericUrlPrefetch,
        port = PlayerManagerPlaybackQueueCommandsPort
    )

    fun createPlayerStatePersistence(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        queueSessionBindings: PlayerQueueSessionBindings,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playerPreferences: PlayerPreferencesOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        statePersistClock: PlaybackStatePersistClock,
        statePersistenceWriter: PlaybackStateWriter,
        statePersistenceCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
        heartbeat: PlaybackHeartbeat,
        listenTogetherStreams: ListenTogetherStreams
    ): PlayerStatePersistence = PlayerStatePersistence(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        queueSessionBindings = queueSessionBindings,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        playerPreferences = playerPreferences,
        listenTogetherGate = listenTogetherGate,
        statePersistClock = statePersistClock,
        statePersistenceWriter = statePersistenceWriter,
        statePersistenceCoordinator = statePersistenceCoordinator,
        heartbeat = heartbeat,
        listenTogetherStreams = listenTogetherStreams,
        downloads = { PlayerDependencies.downloads },
        gson = playbackStateGson,
        port = PlayerManagerStatePersistencePort
    )

    fun createLocalSongAssetWriter(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        publication: SongMetadataPublication,
        mutations: SongMetadataMutations,
        localMetadataBaseline: LocalMetadataBaseline
    ): LocalSongAssetWriter = LocalSongAssetWriter(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        publication = publication,
        mutations = mutations,
        localMetadataBaseline = localMetadataBaseline,
        localRepo = { PlayerManager.localRepo },
        downloads = { PlayerDependencies.downloads },
        port = PlayerManagerLocalSongAssetWriterPort
    )

    fun createSongMetadataSearch(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        publication: SongMetadataPublication,
        assetWriter: LocalSongAssetWriter,
        mutations: SongMetadataMutations,
        localMetadataBaseline: LocalMetadataBaseline,
        lyricsCaches: PlayerLyricsCaches
    ): SongMetadataSearch = SongMetadataSearch(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        publication = publication,
        assetWriter = assetWriter,
        mutations = mutations,
        localMetadataBaseline = localMetadataBaseline,
        lyricsCaches = lyricsCaches,
        localRepo = { PlayerManager.localRepo },
        neteaseClient = { PlayerManager.neteaseClient },
        cloudMusicSearchApi = { PlayerManager.cloudMusicSearchApi },
        qqMusicSearchApi = { PlayerManager.qqMusicSearchApi },
        downloads = { PlayerDependencies.downloads },
        repositories = { PlayerDependencies.repositories },
        port = PlayerManagerSongMetadataSearchPort
    )

    fun createSongCustomMetadata(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        publication: SongMetadataPublication,
        assetWriter: LocalSongAssetWriter,
        mutations: SongMetadataMutations,
        localMetadataBaseline: LocalMetadataBaseline
    ): SongCustomMetadata = SongCustomMetadata(
        engine = engine,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        publication = publication,
        assetWriter = assetWriter,
        mutations = mutations,
        localMetadataBaseline = localMetadataBaseline,
        localRepo = { PlayerManager.localRepo },
        downloads = { PlayerDependencies.downloads },
        port = PlayerManagerSongCustomMetadataPort
    )

    fun createSongMetadataPublication(
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        playbackAttempt: PlaybackAttemptOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        persistence: PlayerStatePersistence,
        mutations: SongMetadataMutations
    ): SongMetadataPublication = SongMetadataPublication(
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        playbackAttempt = playbackAttempt,
        listenTogetherGate = listenTogetherGate,
        persistence = persistence,
        mutations = mutations,
        localRepo = { PlayerManager.localRepo },
        downloads = { PlayerDependencies.downloads },
        repositories = { PlayerDependencies.repositories },
        port = PlayerManagerSongMetadataPublicationPort
    )

    fun createSongLyricPersistence(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        persistence: PlayerStatePersistence,
        assetWriter: LocalSongAssetWriter,
        mutations: SongMetadataMutations,
        localMetadataBaseline: LocalMetadataBaseline
    ): SongLyricPersistence = SongLyricPersistence(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        persistence = persistence,
        assetWriter = assetWriter,
        mutations = mutations,
        localMetadataBaseline = localMetadataBaseline,
        localRepo = { PlayerManager.localRepo },
        downloads = { PlayerDependencies.downloads },
        repositories = { PlayerDependencies.repositories },
        port = PlayerManagerSongLyricPersistencePort
    )

    fun createDlnaPlaybackBridge(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        queueStore: PlayerQueueStateStore,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playerPreferences: PlayerPreferencesOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        externalLyricOutput: ExternalLyricOutputOwner,
        persistence: PlayerStatePersistence
    ): DlnaPlaybackBridge = DlnaPlaybackBridge(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        queueStore = queueStore,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        currentMedia = currentMedia,
        playerPreferences = playerPreferences,
        playbackProgressOwner = playbackProgressOwner,
        externalLyricOutput = externalLyricOutput,
        persistence = persistence,
        port = PlayerManagerDlnaPlaybackBridgePort
    )
}
