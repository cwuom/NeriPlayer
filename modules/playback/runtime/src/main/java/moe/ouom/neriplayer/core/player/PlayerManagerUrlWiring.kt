package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackPlayerErrorHandling
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackPlayerListener
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackPlayerErrorPort
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackPlayerListenerPort
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.hold.PlaybackSourceHold
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.resolve.BiliPlaybackUrls
import moe.ouom.neriplayer.core.player.url.resolve.LocalPlaybackUrls
import moe.ouom.neriplayer.core.player.url.resolve.ModPlaybackUrls
import moe.ouom.neriplayer.core.player.url.resolve.NeteasePlaybackUrls
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.url.PlayerManagerPlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.refresh.PlayerManagerPlaybackUrlRefreshPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.resolve.ShareablePlaybackStreams
import moe.ouom.neriplayer.core.player.url.resolve.SongUrlResolver
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.cache.CachedQualityRecheck
import moe.ouom.neriplayer.core.player.url.cache.PlatformQualityRecheckPort
import moe.ouom.neriplayer.core.player.url.resolve.YouTubePlaybackUrls
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.url.resolve.CompletePlaybackCache
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.NeteaseLocalCopyIndex
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

internal object PlayerManagerUrlWiring {
    fun createPlaybackMediaItems(
        engine: PlayerEngineHandles,
        playerPreferences: PlayerPreferencesOwner,
        trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
        playbackCacheDescriptors: PlaybackCacheDescriptors
    ): PlaybackMediaItems = PlaybackMediaItems(engine, playerPreferences, trafficAwarePlaybackQuality, playbackCacheDescriptors)

    fun createPlatformSources(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playbackAttempt: PlaybackAttemptOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
        neteaseFallbackResolver: NeteaseFallbackResolver,
        listenTogetherStreams: ListenTogetherStreams
    ): PlatformPlaybackUrls {
        val mods = ModPlaybackUrls(
            { PlayerDependencies.repositories.modAudio }, trafficAwarePlaybackQuality::effectiveQualityFor,
            { isPlaybackNetworkUsable(engine.application) }, PlayerManagerPlaybackUrlEventsPort
        )
        val netease = NeteasePlaybackUrls(
            engine, { PlayerManager.neteaseClient }, trafficAwarePlaybackQuality,
            neteaseFallbackResolver, listenTogetherStreams, PlayerManagerPlaybackUrlEventsPort, mods,
            alternateAccountClients = {
                val cookieRepo = PlayerDependencies.repositories.neteaseCookieRepo
                val activeAccountId = cookieRepo.getActiveAccountIdOnce()
                val currentMusicU = PlayerManager.neteaseClient.getCookies()["MUSIC_U"]
                cookieRepo.getAccountsOnce()
                    .filterNot { account ->
                        if (activeAccountId != null) {
                            account.accountId == activeAccountId
                        } else {
                            account.cookies["MUSIC_U"] == currentMusicU
                        }
                    }
                    .map { account -> { NeteaseClient.withCookies(account.cookies) } }
            }
        )
        val bili = BiliPlaybackUrls(
            engine, runtimeSession, { PlayerManager.biliClient }, { PlayerManager.biliRepo },
            trafficAwarePlaybackQuality, nowPlaying, playbackAttempt, listenTogetherGate,
            PlayerManagerPlaybackUrlEventsPort
        )
        return PlatformPlaybackUrls(
            netease = netease,
            bili = bili,
            youtube = YouTubePlaybackUrls(
                engine, { PlayerManager.youtubeMusicPlaybackRepository }, trafficAwarePlaybackQuality,
                playbackProgressOwner, PlayerManagerPlaybackUrlEventsPort
            ),
            qualityRecheck = CachedQualityRecheck(
                PlatformQualityRecheckPort(engine, runtimeSession, nowPlaying, trafficAwarePlaybackQuality, netease, bili)
            ),
            mods = mods
        )
    }

    fun createShareableStreams(sources: PlatformPlaybackUrls): ShareablePlaybackStreams =
        ShareablePlaybackStreams(sources.netease, sources.bili, sources.youtube)

    fun createUrlCache(
        engine: PlayerEngineHandles,
        playbackCacheDescriptors: PlaybackCacheDescriptors,
        playbackMediaItems: PlaybackMediaItems,
        currentMedia: CurrentPlaybackMediaOwner,
        nowPlaying: NowPlayingStateOwner,
        playbackAttempt: PlaybackAttemptOwner
    ): PlaybackUrlCache = PlaybackUrlCache(
        engine = engine,
        playbackCacheDescriptors = playbackCacheDescriptors,
        playbackMediaItems = playbackMediaItems,
        currentMedia = currentMedia,
        nowPlaying = nowPlaying,
        playbackAttempt = playbackAttempt,
        events = PlayerManagerPlaybackUrlEventsPort
    )

    fun createSongUrlResolver(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playbackAttempt: PlaybackAttemptOwner,
        listenTogetherGate: ListenTogetherPlaybackGate,
        listenTogetherStreams: ListenTogetherStreams,
        playbackMediaItems: PlaybackMediaItems,
        playbackUrlCache: PlaybackUrlCache,
        genericUrlPrefetch: GenericUrlPrefetchOwner,
        storagePermissionEvents: StoragePermissionEvents,
        serverPlayback: ServerPlayback,
        sources: PlatformPlaybackUrls
    ): SongUrlResolver {
        val libraryCopies = NeteaseLocalCopyIndex.of { LocalPlaylistRepository.getInstance(engine.application) }
        val localPlayback = LocalPlaybackUrls(
            engine, { PlayerDependencies.downloads }, nowPlaying, currentMedia,
            storagePermissionEvents, PlayerManagerPlaybackUrlEventsPort, libraryCopies::find
        )
        return SongUrlResolver(
            engine = engine,
            currentMedia = currentMedia,
            playbackAttempt = playbackAttempt,
            listenTogetherGate = listenTogetherGate,
            listenTogetherStreams = listenTogetherStreams,
            playbackMediaItems = playbackMediaItems,
            completeCache = CompletePlaybackCache(engine, playbackMediaItems, playbackUrlCache, sources.qualityRecheck),
            localPlayback = localPlayback,
            genericUrlPrefetch = genericUrlPrefetch,
            storagePermissionEvents = storagePermissionEvents,
            serverPlayback = serverPlayback,
            netease = sources.netease,
            bili = sources.bili,
            youtube = sources.youtube,
            mods = sources.mods
        )
    }

    fun createUrlRefresher(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        currentMedia: CurrentPlaybackMediaOwner,
        playbackStatus: PlaybackStatusOwner,
        playbackResume: PlaybackResumeOwner,
        playbackAttempt: PlaybackAttemptOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        urlRefresh: PlaybackUrlRefreshState,
        playbackMediaItems: PlaybackMediaItems,
        playbackCacheDescriptors: PlaybackCacheDescriptors,
        playbackUrlCache: PlaybackUrlCache,
        songUrlResolver: SongUrlResolver,
        playbackCandidates: PlaybackCandidateFailover,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        neteaseFallbackResolver: NeteaseFallbackResolver,
        sourceHold: PlaybackSourceHold,
        statePersistence: PlayerStatePersistence,
        queueStore: PlayerQueueStateStore
    ): PlaybackUrlRefresher = PlaybackUrlRefresher(
        engine = engine,
        runtimeSession = runtimeSession,
        nowPlaying = nowPlaying,
        currentMedia = currentMedia,
        playbackStatus = playbackStatus,
        playbackResume = playbackResume,
        playbackAttempt = playbackAttempt,
        playbackProgressOwner = playbackProgressOwner,
        urlRefresh = urlRefresh,
        playbackMediaItems = playbackMediaItems,
        playbackCacheDescriptors = playbackCacheDescriptors,
        playbackUrlCache = playbackUrlCache,
        songUrlResolver = songUrlResolver,
        playbackCandidates = playbackCandidates,
        playbackStartupWatchdog = playbackStartupWatchdog,
        neteaseFallbackResolver = neteaseFallbackResolver,
        sourceHold = sourceHold,
        statePersistence = statePersistence,
        queueStore = queueStore,
        downloads = { PlayerDependencies.downloads },
        events = PlayerManagerPlaybackUrlEventsPort,
        port = PlayerManagerPlaybackUrlRefreshPort
    )

    fun createPlaybackPlayerListener(
        engine: PlayerEngineHandles,
        runtimeSession: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playbackAttempt: PlaybackAttemptOwner,
        playbackResume: PlaybackResumeOwner,
        playbackVolume: PlaybackVolumeOwner,
        playbackStatus: PlaybackStatusOwner,
        playbackProgressOwner: PlaybackProgressOwner,
        playbackStartupWatchdog: PlaybackStartupWatchdog,
        playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
        genericUrlPrefetch: GenericUrlPrefetchOwner,
        statePersistence: PlayerStatePersistence,
        currentMedia: CurrentPlaybackMediaOwner,
        queueStore: PlayerQueueStateStore,
        listenTogetherGate: ListenTogetherPlaybackGate,
        playbackCandidates: PlaybackCandidateFailover,
        serverPlayback: ServerPlayback,
        urlRefresher: PlaybackUrlRefresher,
        urlCache: PlaybackUrlCache
    ): PlaybackPlayerListener {
        val errorHandling = PlaybackPlayerErrorHandling(
            engine = engine,
            runtimeSession = runtimeSession,
            nowPlaying = nowPlaying,
            playbackAttempt = playbackAttempt,
            playbackResume = playbackResume,
            playbackStatus = playbackStatus,
            playbackProgressOwner = playbackProgressOwner,
            playbackStartupWatchdog = playbackStartupWatchdog,
            playbackRuntimeWatchdog = playbackRuntimeWatchdog,
            playbackCandidates = playbackCandidates,
            serverPlayback = serverPlayback,
            currentMedia = currentMedia,
            urlRefresher = urlRefresher,
            urlCache = urlCache,
            playbackFailureRecoveryOwner = playbackFailureRecoveryOwner,
            downloads = { PlayerDependencies.downloads },
            events = PlayerManagerPlaybackUrlEventsPort,
            port = PlayerManagerPlaybackPlayerErrorPort
        )
        return PlaybackPlayerListener(
            engine = engine,
            runtimeSession = runtimeSession,
            nowPlaying = nowPlaying,
            playbackAttempt = playbackAttempt,
            playbackResume = playbackResume,
            playbackVolume = playbackVolume,
            playbackStatus = playbackStatus,
            playbackProgressOwner = playbackProgressOwner,
            playbackStartupWatchdog = playbackStartupWatchdog,
            playbackRuntimeWatchdog = playbackRuntimeWatchdog,
            genericUrlPrefetch = genericUrlPrefetch,
            statePersistence = statePersistence,
            currentMedia = currentMedia,
            queueStore = queueStore,
            listenTogetherGate = listenTogetherGate,
            errorHandling = errorHandling,
            port = PlayerManagerPlaybackPlayerListenerPort
        )
    }
}

internal class PlatformPlaybackUrls(
    val netease: NeteasePlaybackUrls,
    val bili: BiliPlaybackUrls,
    val youtube: YouTubePlaybackUrls,
    val qualityRecheck: CachedQualityRecheck,
    val mods: ModPlaybackUrls
)
