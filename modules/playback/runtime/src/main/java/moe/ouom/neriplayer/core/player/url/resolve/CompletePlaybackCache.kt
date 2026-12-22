@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.cache.platformSourceOf
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 已经整首缓存好的音频；[playNow] 为假时先联网取更合适的，取不到再放它 */
internal class CachedSongPlayback(val result: SongUrlResult.Success, val playNow: Boolean)

/** 联网取流之前，先看这首歌有没有整首缓存好的音频 */
internal class CompletePlaybackCache(
    private val engine: PlayerEngineHandles,
    private val playbackMediaItems: PlaybackMediaItems,
    private val playbackUrlCache: PlaybackUrlCache
) {
    /**
     * [primaryKey] 是按当前音质算出的缓存键。
     * [requireM4a] 时普通 YouTube 缓存只有本身就是 M4A 才能直接放；
     * [recovery] 是出错后指定了取法的重试，不能换成别的缓存
     */
    suspend fun find(
        song: SongItem,
        primaryKey: String,
        requireM4a: Boolean,
        recovery: YouTubePlaybackRecoveryStrategy?,
        shouldApplyCacheMutation: () -> Boolean
    ): CachedSongPlayback? {
        read(song, primaryKey, shouldApplyCacheMutation)?.let { return CachedSongPlayback(it, playNow = true) }
        if (requireM4a) return findNormalYouTubeCopy(song, primaryKey, recovery, shouldApplyCacheMutation)
        if (recovery != null) return null
        return findSiblingCopy(song, primaryKey, shouldApplyCacheMutation)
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
        shouldApplyCacheMutation: () -> Boolean
    ): CachedSongPlayback? {
        val keys = playbackMediaItems.reusableCacheKeys(
            song = song,
            primaryKey = primaryKey,
            offline = !isPlaybackNetworkUsable(engine.application)
        )
        for (key in keys) {
            val cached = read(song, key, shouldApplyCacheMutation) ?: continue
            // 早期版本可能把换源得到的音频也记在这些键下，那不是同一份录音
            if (cached.audioInfo?.source != platformSourceOf(song)) continue
            NPLogger.d("NERI-PlayerManager", "当前音质没有缓存，改用同一首歌的完整缓存: wanted=$primaryKey, used=$key")
            return CachedSongPlayback(cached, playNow = true)
        }
        return null
    }

    private suspend fun read(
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
