@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId

/** 默认没有播放缓存，媒体预取一律跳过；缓存校验只记录调用并返回预设结果 */
internal class FakePrefetchCachePort : PrefetchCachePort {
    var readiness = CachePrefetchReadiness.READY_FOR_PREFETCH
    var synchronization = CachedPlaybackDescriptorSynchronizationResult.APPLIED
    val completeKeys = mutableSetOf<String>()
    val preparedKeys = mutableListOf<String>()
    val synchronizedKeys = mutableListOf<String>()

    var cacheInstance: Cache? = null
    var cacheSize = 0L

    override fun cache(): Cache? = cacheInstance
    override fun currentCacheSize(): Long = cacheSize
    override fun canWriteCache(): Boolean = true
    override fun upstreamFactory(): ConditionalHttpDataSourceFactory? = null
    override fun hasCompleteCache(cacheKey: String): Boolean = cacheKey in completeKeys

    override suspend fun prepareForPrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean
    ): CachePrefetchReadiness {
        preparedKeys += cacheKey
        return readiness
    }

    override suspend fun synchronizeDescriptor(
        cacheKey: String,
        audioInfo: PlaybackAudioInfo?,
        expectedContentLength: Long?,
        representationIdentity: String?,
        ownerSong: SongItem?,
        shouldApplyMutation: () -> Boolean
    ): CachedPlaybackDescriptorSynchronizationResult {
        synchronizedKeys += cacheKey
        return synchronization
    }
}

internal class FakeGenericUrlPrefetchPort(private val scope: CoroutineScope) : GenericUrlPrefetchPort {
    var applicationInitialized = true
    var shuffleEnabled = false
    var repeat = Player.REPEAT_MODE_OFF
    var index = 0
    var playlist: List<SongItem> = emptyList()
    var localFallbackEnabled = false
    var readableLocalUris = emptySet<String>()
    var resolve: suspend (SongItem) -> SongUrlResult = { SongUrlResult.Failure }
    var localFallback: suspend (SongItem) -> SongUrlResult? = { null }
    val resolvedSongs = mutableListOf<SongItem>()

    override fun ioScope(): CoroutineScope = scope
    override fun isApplicationInitialized(): Boolean = applicationInitialized
    override fun isShuffleEnabled(): Boolean = shuffleEnabled
    override fun repeatMode(): Int = repeat
    override fun currentIndex(): Int = index
    override fun currentPlaylist(): List<SongItem> = playlist
    override fun isLocalSong(song: SongItem): Boolean = song.mediaUri?.startsWith("content://") == true
    override fun isYouTubeTrack(song: SongItem): Boolean = extractYouTubeMusicVideoId(song.mediaUri) != null
    override fun isDirectStreamUrl(url: String?): Boolean = url?.startsWith("https://") == true
    override fun cacheKey(song: SongItem): String = "key-${song.id}"

    override suspend fun resolveForPrefetch(song: SongItem): SongUrlResult {
        resolvedSongs += song
        return resolve(song)
    }

    override fun currentTrackDurationMs(): Long = 180_000L
    override fun isNeteaseLocalFallbackEnabled(): Boolean = localFallbackEnabled
    override fun isReadableLocalMediaUri(url: String): Boolean = url in readableLocalUris
    override suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult? = localFallback(song)
}

/** 服务端预取在单元测试里只需验证前置检查，播放器相关调用不应被触达 */
internal class FakeServerMediaPrefetchPort : ServerMediaPrefetchPort {
    var repository: SubsonicRepository? = null

    override fun subsonicRepository(): SubsonicRepository? = repository
    override fun isPlayerInitialized(): Boolean = false
    override fun player(): ExoPlayer = error("player is not available in unit tests")
    override fun repeatMode(): Int = Player.REPEAT_MODE_OFF
    override fun currentIndex(): Int = 0
    override fun currentPlaylist(): List<SongItem> = emptyList()
    override fun context(): Context = error("context is not available in unit tests")
}

internal class FakeYouTubePrefetchPort(private val scope: CoroutineScope) : YouTubePrefetchPort {
    var enabled = true
    var applicationInitialized = true
    var quality = "high"
    var resolve: suspend (String) -> YouTubePlayableAudio? = { null }
    val bootstrapWarmups = mutableListOf<Unit>()
    val kickedOff = mutableListOf<Pair<String, String>>()
    val cancelledResolves = mutableListOf<String?>()
    val resolvedVideoIds = mutableListOf<String>()

    override fun ioScope(): CoroutineScope = scope
    override fun isYouTubeEnabled(): Boolean = enabled
    override fun isApplicationInitialized(): Boolean = applicationInitialized
    override fun preferredQuality(): String = quality
    override fun isYouTubeTrack(song: SongItem): Boolean = extractYouTubeMusicVideoId(song.mediaUri) != null
    override fun cacheKey(videoId: String, preferredQuality: String): String = "yt-$videoId-$preferredQuality"

    override fun warmBootstrap() {
        bootstrapWarmups += Unit
    }

    override fun kickoffPlayableAudioPrefetch(videoId: String, preferredQuality: String) {
        kickedOff += videoId to preferredQuality
    }

    override fun cancelPendingPrefetchResolves(exceptVideoId: String?) {
        cancelledResolves += exceptVideoId
    }

    override suspend fun resolvePlayableAudio(videoId: String, preferredQuality: String): YouTubePlayableAudio? {
        resolvedVideoIds += videoId
        return resolve(videoId)
    }
}
