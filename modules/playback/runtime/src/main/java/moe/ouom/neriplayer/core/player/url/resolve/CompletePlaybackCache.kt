@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.cache.CachedQualityRecheck
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.cache.platformSourceOf
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/**
 * 已经整首缓存好的音频；[playNow] 为假时先联网取更合适的，取不到再放它。
 * [awaitsBetterQuality] 表示联网是为了换成平台现在肯给的更好音质
 */
internal class CachedSongPlayback(
    val result: SongUrlResult.Success,
    val playNow: Boolean,
    val awaitsBetterQuality: Boolean = false
)

/** 联网取流之前，先看这首歌有没有整首缓存好的音频 */
internal class CompletePlaybackCache(
    private val engine: PlayerEngineHandles,
    private val playbackMediaItems: PlaybackMediaItems,
    private val playbackUrlCache: PlaybackUrlCache,
    private val qualityRecheck: CachedQualityRecheck
) {
    /**
     * [primaryKey] 是按当前音质算出的缓存键。
     * [requireM4a] 时普通 YouTube 缓存只有本身就是 M4A 才能直接放；
     * [recovery] 是出错后指定了取法的重试，不能换成别的缓存；
     * [modsGoFirst] 时联网要听模组的，别的音质的缓存只在断网时用。刚启动时模组还在加载，所以用到才问
     */
    suspend fun find(
        song: SongItem,
        primaryKey: String,
        requireM4a: Boolean,
        recovery: YouTubePlaybackRecoveryStrategy?,
        modsGoFirst: () -> Boolean,
        shouldApplyCacheMutation: () -> Boolean
    ): CachedSongPlayback? {
        for (key in listOfNotNull(primaryKey, PlaybackMediaItemFactory.sharedBiliKey(song, primaryKey))) {
            read(song, key, shouldApplyCacheMutation)?.let { cached -> return playUnlessBetterIsReady(song, key, cached) }
        }
        if (requireM4a) return findNormalYouTubeCopy(song, primaryKey, recovery, shouldApplyCacheMutation)
        if (recovery != null) return null
        return findSiblingCopy(song, primaryKey, modsGoFirst, shouldApplyCacheMutation)
    }

    private fun playUnlessBetterIsReady(
        song: SongItem,
        cacheKey: String,
        cached: SongUrlResult.Success
    ): CachedSongPlayback {
        if (qualityRecheck.hasBetterQualityOnline(cacheKey)) {
            return CachedSongPlayback(cached, playNow = false, awaitsBetterQuality = true)
        }
        qualityRecheck.checkInBackground(song, cacheKey, cached.audioInfo)
        return CachedSongPlayback(cached, playNow = true)
    }

    /** 为换更好的音质联网之后决定放哪份：平台又只给试听、别的音源或不更好的音质时，仍放缓存 */
    fun chooseAfterResolve(primaryKey: String, cached: CachedSongPlayback, resolved: SongUrlResult): SongUrlResult {
        if (!cached.awaitsBetterQuality) return resolved
        // 取到更好的也不清标记：这次可能只是预取，正式播放还要靠它换过去；换好后旧缓存连同标记一起删掉
        if (resolved is SongUrlResult.Success && resolved.isBetterThan(cached.result)) return resolved
        qualityRecheck.settle(cached.result.cacheKeyOverride ?: primaryKey)
        return cached.result
    }

    private fun SongUrlResult.Success.isBetterThan(cached: SongUrlResult.Success): Boolean {
        val source = cached.audioInfo?.source ?: return true
        if (isPreviewClip || audioInfo?.source != source) return false
        val rank = listenTogetherQualityRank(source, audioInfo?.qualityKey) ?: return false
        return rank > (listenTogetherQualityRank(source, cached.audioInfo?.qualityKey) ?: -1)
    }

    private suspend fun findNormalYouTubeCopy(
        song: SongItem,
        primaryKey: String,
        recovery: YouTubePlaybackRecoveryStrategy?,
        shouldApplyCacheMutation: () -> Boolean
    ): CachedSongPlayback? {
        val normalKey = playbackMediaItems.computeCacheKey(
            song = song,
            youtubeQualityOverride = recovery?.preferredQualityOverride,
            youtubePreferM4aOverride = false
        )
        if (normalKey == primaryKey) return null
        val cached = read(song, normalKey, shouldApplyCacheMutation) ?: return null
        return CachedSongPlayback(cached, playNow = isMp4CompatibleMime(cached.mimeType))
    }

    /** 换了网络或改了换源开关后键名会变，但同一首歌可能已经整首缓存在另一个键下 */
    private suspend fun findSiblingCopy(
        song: SongItem,
        primaryKey: String,
        modsGoFirst: () -> Boolean,
        shouldApplyCacheMutation: () -> Boolean
    ): CachedSongPlayback? {
        val offline = !isPlaybackNetworkUsable(engine.application)
        if (!offline && modsGoFirst()) return null
        val playable = playbackMediaItems.reusableCacheKeys(song, primaryKey, lowerToo = offline)
        firstOwnRecording(song, playable, shouldApplyCacheMutation)?.let { (key, cached) ->
            NPLogger.d("NERI-PlayerManager", "当前音质没有缓存，改用同一首歌的完整缓存: wanted=$primaryKey, used=$key")
            return playUnlessBetterIsReady(song, key, cached)
        }
        if (offline) return null
        // 只缓存过流量用的低一档：先联网取，取不到或平台给的并不更好时再放它
        val lower = playbackMediaItems.reusableCacheKeys(song, primaryKey, lowerToo = true) - playable.toSet()
        return firstOwnRecording(song, lower, shouldApplyCacheMutation)?.let { (_, cached) ->
            CachedSongPlayback(cached, playNow = false, awaitsBetterQuality = true)
        }
    }

    /** 整首缓存在本机、确定是这首歌自己平台那份录音的缓存键，不管哪种音质；只查看，不影响播放 */
    suspend fun ownRecordingKey(song: SongItem): String? {
        val primary = playbackMediaItems.computeCacheKey(song)
        val keys = listOf(primary) + playbackMediaItems.reusableCacheKeys(song, primary, lowerToo = true)
        return firstOwnRecording(song, keys) { false }?.first
    }

    /** 早期版本可能把换源得到的音频也记在这些键下，那不是同一份录音 */
    private suspend fun firstOwnRecording(
        song: SongItem,
        keys: List<String>,
        shouldApplyCacheMutation: () -> Boolean
    ): Pair<String, SongUrlResult.Success>? {
        for (key in keys) {
            val cached = read(song, key, shouldApplyCacheMutation) ?: continue
            if (cached.audioInfo?.source == platformSourceOf(song)) return key to cached
        }
        return null
    }

    /** 正好记在 [cacheKey] 下的那一份 */
    suspend fun read(
        song: SongItem,
        cacheKey: String,
        shouldApplyCacheMutation: () -> Boolean
    ): SongUrlResult.Success? = playbackUrlCache.tryReadVerifiedOfflineCacheResult(
        cacheKey = cacheKey,
        song = song,
        forceRefresh = false,
        shouldApplyCacheMutation = shouldApplyCacheMutation
    )
}

private fun isMp4CompatibleMime(mimeType: String?): Boolean {
    val clean = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return clean == "audio/mp4" || clean == "audio/m4a" || clean == "audio/x-m4a"
}
