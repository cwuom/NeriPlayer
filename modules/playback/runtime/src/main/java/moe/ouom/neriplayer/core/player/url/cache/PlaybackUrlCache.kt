@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedResourceIntegrity
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.inspectCachedResourceSpans
import moe.ouom.neriplayer.core.player.url.matchesCachedContentLength
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.shouldReplaceCachedPreviewResource
import moe.ouom.neriplayer.core.player.url.toPlaybackAudioInfo

internal class PlaybackUrlCache(
    private val engine: PlayerEngineHandles,
    private val playbackCacheDescriptors: PlaybackCacheDescriptors,
    private val playbackMediaItems: PlaybackMediaItems,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val events: PlaybackUrlEventsPort
) {
    internal suspend fun tryReadVerifiedOfflineCacheResult(
        cacheKey: String,
        song: SongItem,
        forceRefresh: Boolean = false,
        shouldApplyCacheMutation: () -> Boolean = { true }
    ): SongUrlResult.Success? {
        if (cacheKey.isBlank() || engine.playbackMediaCacheOwner?.maxCacheSize == 0L) return null
        if (engine.cache?.isKeptForAnotherPart(cacheKey, song) == true) return null
        val cacheKeyIsUnsafe = playbackCacheDescriptors.loadPlaybackCacheKeySafety(cacheKey)
        val cacheIntegrity = if (forceRefresh) {
            NPLogger.d(
                "NERI-PlayerManager",
                "resolveSongUrl: bypass complete cache for forced refresh: $cacheKey"
            )
            CachedResourceIntegrity(isComplete = false, requiresRepair = false, coveredLength = 0L)
        } else {
            inspectExoPlayerCache(cacheKey)
        }
        if (cacheIntegrity.requiresRepair) {
            invalidateCachedResourceForPlaybackRecovery(
                cacheKey = cacheKey,
                reason = "resolve_integrity_check",
                shouldApplyMutation = shouldApplyCacheMutation
            )
        }
        if (forceRefresh || !cacheIntegrity.isComplete || cacheKeyIsUnsafe) return null
        val cachedDescriptor = engine.cache?.readCachedPlaybackDescriptor(cacheKey)
        val cachedAudioInfo = cachedDescriptor?.toPlaybackAudioInfo { events.getLocalizedString(it) }
        val cachedContentLength = engine.cache?.let {
            ContentMetadata.getContentLength(it.getContentMetadata(cacheKey))
        } ?: 0L
        if (cachedAudioInfo == null || !cachedDescriptor.matchesCachedContentLength(cachedContentLength)) {
            NPLogger.w(
                "NERI-PlayerManager",
                "完整缓存描述符缺失或长度不匹配，淘汰旧资源并重新解析: key=$cacheKey"
            )
            invalidateCachedResourceForPlaybackRecovery(
                cacheKey = cacheKey,
                reason = "missing_playback_descriptor",
                shouldApplyMutation = shouldApplyCacheMutation
            )
            return null
        }
        return SongUrlResult.Success(
            url = "$OFFLINE_CACHE_URL_PREFIX$cacheKey",
            durationMs = song.durationMs.takeIf { it > 0L },
            audioInfo = cachedAudioInfo,
            mimeType = cachedAudioInfo.mimeType,
            expectedContentLength = cachedDescriptor.expectedContentLength,
            representationIdentity = cachedDescriptor.representationIdentity,
            cacheKeyOverride = cacheKey
        )
    }

    internal fun inspectExoPlayerCache(
        cacheKey: String
    ): CachedResourceIntegrity {
        val mediaCache = engine.cache ?: return CachedResourceIntegrity(isComplete = false, requiresRepair = false, coveredLength = 0L)
        return try {
            val cachedSpans = mediaCache.getCachedSpans(cacheKey)
            if (cachedSpans.isEmpty()) {
                return CachedResourceIntegrity(isComplete = false, requiresRepair = false, coveredLength = 0L)
            }

            val contentLength = ContentMetadata.getContentLength(
                mediaCache.getContentMetadata(cacheKey)
            )
            if (contentLength <= 0L) {
                NPLogger.d("NERI-PlayerManager", "缓存命中但缺少内容长度，视为未完成缓存: $cacheKey")
                return CachedResourceIntegrity(isComplete = false, requiresRepair = false, coveredLength = 0L)
            }

            val integrity = inspectCachedResourceSpans(cachedSpans, contentLength)
            when {
                integrity.requiresRepair -> NPLogger.w(
                    "NERI-PlayerManager",
                    "缓存 span 文件缺失或长度异常，标记为损坏: key=$cacheKey, " +
                        "covered=${integrity.coveredLength}/$contentLength"
                )

                integrity.isComplete -> NPLogger.d(
                    "NERI-PlayerManager",
                    "缓存完整可用: $cacheKey, length=$contentLength, spans=${cachedSpans.size}"
                )

                else -> NPLogger.d(
                    "NERI-PlayerManager",
                    "缓存未完整覆盖: $cacheKey, " +
                        "covered=${integrity.coveredLength}/$contentLength"
                )
            }
            integrity
        } catch (e: Exception) {
            NPLogger.w("NERI-PlayerManager", "检查缓存完整性失败，按损坏处理: key=$cacheKey", e)
            CachedResourceIntegrity(isComplete = false, requiresRepair = true, coveredLength = 0L)
        }
    }

    internal suspend fun prepareExoPlayerCacheForPrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean = { true }
    ): CachePrefetchReadiness {
        val currentCache = engine.cache ?: return CachePrefetchReadiness.UNAVAILABLE

        if (playbackCacheDescriptors.loadPlaybackCacheKeySafety(cacheKey)) {
            if (engine.cache !== currentCache) return CachePrefetchReadiness.UNAVAILABLE
            return if (
                invalidateCachedResourceForPlaybackRecovery(
                    cacheKey = cacheKey,
                    reason = "prefetch_unsafe_cache_key",
                    shouldApplyMutation = shouldApplyMutation
                )
            ) {
                CachePrefetchReadiness.READY_FOR_PREFETCH
            } else {
                CachePrefetchReadiness.UNAVAILABLE
            }
        }

        val integrity = inspectExoPlayerCache(cacheKey)
        if (engine.cache !== currentCache) return CachePrefetchReadiness.UNAVAILABLE
        if (integrity.isComplete) return CachePrefetchReadiness.COMPLETE
        if (!integrity.requiresRepair) return CachePrefetchReadiness.READY_FOR_PREFETCH

        return if (
            invalidateCachedResourceForPlaybackRecovery(
                cacheKey = cacheKey,
                reason = "prefetch_integrity_check",
                shouldApplyMutation = shouldApplyMutation
            )
        ) {
            CachePrefetchReadiness.READY_FOR_PREFETCH
        } else {
            CachePrefetchReadiness.UNAVAILABLE
        }
    }

    internal suspend fun invalidateMismatchedCachedResource(
        cacheKey: String,
        expectedContentLength: Long?,
        shouldApplyMutation: () -> Boolean = { true }
    ) = withContext(Dispatchers.IO) {
        val expectedLength = expectedContentLength?.takeIf { it > 0L } ?: return@withContext
        val mediaCache = engine.awaitPlaybackMediaCache() ?: return@withContext

        try {
            val cachedSpans = mediaCache.getCachedSpans(cacheKey)
            if (cachedSpans.isEmpty()) return@withContext

            val cachedContentLength = ContentMetadata.getContentLength(
                mediaCache.getContentMetadata(cacheKey)
            )
            if (!shouldReplaceCachedPreviewResource(cachedContentLength, expectedLength)) {
                return@withContext
            }

            NPLogger.w(
                "NERI-PlayerManager",
                "缓存疑似预览片段，移除旧缓存以便重新拉取完整资源: key=$cacheKey, cached=$cachedContentLength, expected=$expectedLength"
            )
            if (!shouldApplyMutation()) return@withContext
            mediaCache.removeResource(cacheKey)
        } catch (e: Exception) {
            NPLogger.w(
                "NERI-PlayerManager",
                "移除不匹配缓存失败: key=$cacheKey",
                e
            )
        }
    }

    internal fun currentPlaybackCacheKeyForRecovery(): String? {
        offlineCacheKeyFromUrl(currentMedia.mediaUrl.value)?.let { return it }

        if (engine.isPlayerInitialized()) {
            engine.player.currentMediaItem?.localConfiguration?.customCacheKey
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }

        val song = nowPlaying.currentSong.value ?: return null
        if (LocalSongSupport.isLocalSong(song, engine.application)) return null
        return playbackAttempt.currentCandidate()?.cacheKeyOverride
            ?.takeIf { it.isNotBlank() }
            ?: playbackMediaItems.computeCacheKey(song).takeIf { it.isNotBlank() }
    }

    internal suspend fun invalidateCachedResourceForPlaybackRecovery(
        cacheKey: String,
        reason: String,
        shouldApplyMutation: () -> Boolean = { true }
    ): Boolean = withContext(Dispatchers.IO) {
        if (cacheKey.isBlank()) return@withContext false
        val mediaCache = engine.awaitPlaybackMediaCache() ?: return@withContext false
        if (engine.cache !== mediaCache || !shouldApplyMutation()) return@withContext false
        try {
            if (engine.cache !== mediaCache || !shouldApplyMutation()) return@withContext false
            mediaCache.removeResource(cacheKey)
            if (engine.cache !== mediaCache) return@withContext false
            if (mediaCache.getCachedSpans(cacheKey).isNotEmpty()) {
                playbackCacheDescriptors.markPlaybackCacheKeyUnsafe(mediaCache, cacheKey)
                NPLogger.w(
                    "NERI-PlayerManager",
                    "异常播放缓存未完全移除: key=$cacheKey, reason=$reason"
                )
                return@withContext false
            }
            if (engine.cache !== mediaCache || !shouldApplyMutation()) return@withContext false
            if (!playbackCacheDescriptors.clearPlaybackCacheKeyUnsafe(mediaCache, cacheKey)) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "异常播放缓存标记未清除，跳过缓存复用: key=$cacheKey, reason=$reason"
                )
                return@withContext false
            }
            NPLogger.w(
                "NERI-PlayerManager",
                "已移除异常播放缓存: key=$cacheKey, reason=$reason"
            )
            true
        } catch (e: Exception) {
            if (engine.cache === mediaCache) {
                playbackCacheDescriptors.markPlaybackCacheKeyUnsafe(mediaCache, cacheKey)
            }
            NPLogger.w(
                "NERI-PlayerManager",
                "移除异常播放缓存失败: key=$cacheKey, reason=$reason",
                e
            )
            false
        }
    }
}

internal const val OFFLINE_CACHE_URL_PREFIX = "http://offline.cache/"

internal fun offlineCacheKeyFromUrl(url: String?): String? {
    return url
        ?.takeIf { it.startsWith(OFFLINE_CACHE_URL_PREFIX) }
        ?.removePrefix(OFFLINE_CACHE_URL_PREFIX)
        ?.takeIf { it.isNotBlank() }
}
