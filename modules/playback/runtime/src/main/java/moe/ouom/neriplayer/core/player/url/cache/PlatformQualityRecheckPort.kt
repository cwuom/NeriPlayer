package moe.ouom.neriplayer.core.player.url.cache

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.resolve.BiliPlaybackUrls
import moe.ouom.neriplayer.core.player.url.resolve.NeteasePlaybackUrls
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

/** 只有网易云和 B 站会因登录和会员给出不同音质；YouTube 的音质由视频本身决定，不复查 */
@OptIn(UnstableApi::class)
internal class PlatformQualityRecheckPort(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val quality: TrafficAwarePlaybackQuality,
    private val netease: NeteasePlaybackUrls,
    private val bili: BiliPlaybackUrls
) : CachedQualityRecheckPort {
    override fun cache(): Cache? = engine.cache

    override fun ioScope(): CoroutineScope = runtimeSession.ioScope

    override fun isNetworkUsable(): Boolean = isPlaybackNetworkUsable(engine.application)

    override fun canStoreAudio(): Boolean = engine.playbackMediaCacheOwner?.canWriteCache == true

    override fun isCurrentSong(song: SongItem): Boolean = nowPlaying.currentSong.value?.sameIdentityAs(song) == true

    override fun wantedQuality(song: SongItem): String = when (platformSourceOf(song)) {
        PlaybackAudioSource.NETEASE -> quality.effectiveNeteaseQuality()
        PlaybackAudioSource.BILIBILI -> quality.effectiveBiliQuality()
        else -> ""
    }

    override suspend fun availableQuality(song: SongItem, betterThan: String): String? =
        when (platformSourceOf(song)) {
            PlaybackAudioSource.NETEASE -> netease.availableQuality(song, betterThan)
            PlaybackAudioSource.BILIBILI -> bili.availableQuality(song)
            else -> null
        }
}
