package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.lifecycle.PlayerManagerStorageCacheMaintenancePort
import moe.ouom.neriplayer.core.player.lifecycle.StorageCacheMaintenance
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlaybackBehaviorSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerManagerPlaybackBehaviorSettingsPort
import moe.ouom.neriplayer.core.player.lyrics.LyricOffsetEditor
import moe.ouom.neriplayer.core.player.lyrics.LyricsLoader
import moe.ouom.neriplayer.core.player.lyrics.PlayerManagerLyricOffsetEditorPort
import moe.ouom.neriplayer.core.player.playback.LateLongFormResume
import moe.ouom.neriplayer.core.player.playback.PlayerManagerLateLongFormResumePort
import moe.ouom.neriplayer.core.player.playlist.CurrentSongFavorites
import moe.ouom.neriplayer.core.player.playlist.PlayerManagerCurrentSongFavoritesPort
import moe.ouom.neriplayer.core.player.report.AppPlatformPlayHistoryPort
import moe.ouom.neriplayer.core.player.report.PlatformPlayHistoryObserver
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.resolver.netease.PlayerManagerNeteaseFallbackResolverPort
import moe.ouom.neriplayer.core.player.url.PlayerManagerServerPlaybackPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.settingsRepo

internal object PlayerManagerLeafWiring {
    fun createLyricsLoader(
        engine: PlayerEngineHandles,
        preferences: PlayerPreferencesOwner,
        caches: PlayerLyricsCaches
    ): LyricsLoader = LyricsLoader(
        engine, preferences, caches,
        { PlayerManager.neteaseClient }, { PlayerManager.biliClient }, { PlayerManager.youtubeMusicClient },
        { PlayerManager.lrcLibClient }, { PlayerManager.amllTtmlClient },
        { PlayerDependencies.repositories.editableLyricsMatcher }
    )

    fun createLyricOffsetEditor(
        queue: PlayerQueueStateStore,
        nowPlaying: NowPlayingStateOwner,
        output: ExternalLyricOutputOwner,
        mutations: SongMetadataMutations
    ): LyricOffsetEditor = LyricOffsetEditor(
        queue, nowPlaying, output, { PlayerManager.localRepo }, { PlayerDependencies.downloads },
        { PlayerDependencies.repositories.playlistUsageRepo }, mutations, PlayerManagerLyricOffsetEditorPort
    )

    fun createCurrentSongFavorites(
        engine: PlayerEngineHandles,
        session: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        playlists: LocalPlaylistsMirror
    ): CurrentSongFavorites = CurrentSongFavorites(
        engine, session, nowPlaying, playlists, { PlayerManager.localRepo }, PlayerManagerCurrentSongFavoritesPort
    )

    fun createServerPlayback(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        refresh: PlaybackUrlRefreshState
    ): ServerPlayback = ServerPlayback(
        { PlayerDependencies.repositories.subsonicRepository }, engine, nowPlaying, refresh, PlayerManagerServerPlaybackPort
    )

    fun createStorageCacheMaintenance(
        engine: PlayerEngineHandles,
        nowPlaying: NowPlayingStateOwner,
        media: CurrentPlaybackMediaOwner,
        attempt: PlaybackAttemptOwner,
        playbackLock: Any
    ): StorageCacheMaintenance = StorageCacheMaintenance(
        engine, nowPlaying, media, attempt, playbackLock,
        { PlayerDependencies.repositories.playHistoryRepo }, PlayerManagerStorageCacheMaintenancePort
    )

    fun createLateLongFormResume(
        session: PlayerRuntimeSession,
        attempt: PlaybackAttemptOwner,
        status: PlaybackStatusOwner,
        nowPlaying: NowPlayingStateOwner
    ): LateLongFormResume = LateLongFormResume(
        { PlayerDependencies.repositories.playHistoryRepo }, session, attempt, status, nowPlaying, PlayerManagerLateLongFormResumePort
    )

    fun createPlatformPlayHistoryObserver(
        session: PlayerRuntimeSession,
        nowPlaying: NowPlayingStateOwner,
        status: PlaybackStatusOwner
    ): PlatformPlayHistoryObserver = PlatformPlayHistoryObserver(
        session, { settingsRepo }, nowPlaying, status,
        AppPlatformPlayHistoryPort({ PlayerDependencies.repositories.neteaseClient }, { PlayerDependencies.repositories.biliClient })
    )

    fun createPlaybackBehaviorSettingsObservers(
        session: PlayerRuntimeSession,
        engine: PlayerEngineHandles,
        preferences: PlayerPreferencesOwner,
        queue: PlayerQueueStateStore,
        playlists: LocalPlaylistsMirror
    ): PlaybackBehaviorSettingsObservers = PlaybackBehaviorSettingsObservers(
        session, engine, preferences, queue, playlists, { PlayerManager.localRepo }, { settingsRepo },
        PlayerManagerPlaybackBehaviorSettingsPort
    )

    fun createNeteaseFallbackResolver(
        preferences: PlayerPreferencesOwner,
        engine: PlayerEngineHandles
    ): NeteaseFallbackResolver = NeteaseFallbackResolver(
        preferences, { PlayerManager.biliClient }, { PlayerManager.biliRepo }, engine, { PlayerManager.localRepo },
        { PlayerDependencies.downloads }, PlayerManagerNeteaseFallbackResolverPort
    )
}
