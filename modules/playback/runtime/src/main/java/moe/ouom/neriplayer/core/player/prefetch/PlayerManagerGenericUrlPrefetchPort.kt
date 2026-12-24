package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.url.resolve.isDirectStreamUrl as isDirectPlaybackStreamUrl
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal object PlayerManagerGenericUrlPrefetchPort : GenericUrlPrefetchPort {
    override fun ioScope(): CoroutineScope = PlayerManager.ioScope

    override fun isApplicationInitialized(): Boolean = PlayerManager.isApplicationInitialized()

    // 与 READY 回调里的预取条件一致：投屏时本机不播放，切歌途中的旧状态也不算；
    // 局域网一起听由 LAN 引擎发声并往同一个状态流写 READY，本机播放器并没有就绪
    override fun isCurrentTrackReady(): Boolean =
        PlayerManager.playerPlaybackStateFlow.value == Player.STATE_READY &&
            PlayerManager.playbackAttempt.acceptsPlayerCallback() &&
            !DlnaCastManager.isCastingActive() &&
            !LanPlaybackBinding.externalAudio

    override fun isShuffleEnabled(): Boolean = PlayerManager.player.shuffleModeEnabled

    override fun repeatMode(): Int = PlayerManager.repeatModeSetting

    override fun currentIndex(): Int = PlayerManager.currentIndex

    override fun currentPlaylist(): List<SongItem> = PlayerManager.currentPlaylist

    override fun isLocalSong(song: SongItem): Boolean = PlayerManager.isLocalSong(song)

    override fun isYouTubeTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun isDirectStreamUrl(url: String?): Boolean = isDirectPlaybackStreamUrl(url)

    override fun cacheKey(song: SongItem): String =
        PlayerManager.trafficAwarePlaybackQuality.readForNextSong { PlayerManager.computeCacheKey(song) }

    override suspend fun resolveForPrefetch(song: SongItem, retryBudget: SongUrlRetryBudget): SongUrlResult =
        PlayerManager.trafficAwarePlaybackQuality.forNextSong {
            PlayerManager.songUrlResolver.resolveSongUrl(
                song = song,
                allowGenericPrefetchCache = false,
                sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false }),
                shouldApplyCacheMutation = { false },
                retryBudget = retryBudget
            )
        }

    override fun currentTrackDurationMs(): Long = maxOf(
        PlayerManager.playbackDurationFlow.value,
        PlayerManager.currentSongFlow.value?.durationMs ?: 0L
    )

    override fun isNeteaseLocalFallbackEnabled(): Boolean = PlayerManager.playerPreferences.quality.neteaseLocalSourceFallbackEnabled

    override fun isReadableLocalMediaUri(url: String): Boolean = PlayerManager.isReadableLocalMediaUri(url)

    override suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult? =
        PlayerManager.neteaseFallbackResolver.tryResolveNeteaseMatchedLocalSource(song)

    override fun refusalContext(): PrefetchRefusalContext = PrefetchRefusalContext(
        // 按登录凭据的摘要区分账号，不保留凭据本身
        neteaseAccountKey = PlayerManager.neteaseClient.commentCacheSessionKey(),
        alternateSourcesDeferred = PlayerManager.songUrlResolver.defersNeteaseAlternateSources(),
        localFallbackEnabled = isNeteaseLocalFallbackEnabled(),
        autoBiliSourceEnabled = PlayerManager.neteaseFallbackResolver.isAutoBiliSourceEnabled(),
        modRevision = PlayerDependencies.repositories.modAudio?.revision ?: 0
    )
}
