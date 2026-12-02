package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.resolver.netease.tryResolveNeteaseMatchedLocalSource
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.url.resolveSongUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal object PlayerManagerGenericUrlPrefetchPort : GenericUrlPrefetchPort {
    override fun ioScope(): CoroutineScope = PlayerManager.ioScope

    override fun isApplicationInitialized(): Boolean = PlayerManager.isApplicationInitialized()

    override fun isShuffleEnabled(): Boolean = PlayerManager.player.shuffleModeEnabled

    override fun repeatMode(): Int = PlayerManager.repeatModeSetting

    override fun currentIndex(): Int = PlayerManager.currentIndex

    override fun currentPlaylist(): List<SongItem> = PlayerManager.currentPlaylist

    override fun isLocalSong(song: SongItem): Boolean = PlayerManager.isLocalSong(song)

    override fun isYouTubeTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun isDirectStreamUrl(url: String?): Boolean = PlayerManager.isDirectStreamUrl(url)

    override fun cacheKey(song: SongItem): String = PlayerManager.computeCacheKey(song)

    override suspend fun resolveForPrefetch(song: SongItem): SongUrlResult = PlayerManager.resolveSongUrl(
        song = song,
        allowGenericPrefetchCache = false,
        sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false }),
        shouldApplyCacheMutation = { false }
    )

    override fun currentTrackDurationMs(): Long = maxOf(
        PlayerManager.playbackDurationFlow.value,
        PlayerManager.currentSongFlow.value?.durationMs ?: 0L
    )

    override fun isNeteaseLocalFallbackEnabled(): Boolean = PlayerManager.playerPreferences.quality.neteaseLocalSourceFallbackEnabled

    override fun isReadableLocalMediaUri(url: String): Boolean = PlayerManager.isReadableLocalMediaUri(url)

    override suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult? =
        PlayerManager.tryResolveNeteaseMatchedLocalSource(song)
}
