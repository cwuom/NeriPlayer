package moe.ouom.neriplayer.core.player.prefetch

import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.runtime.prefetch.GenericUrlPrefetchCache
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericMediaPrefetchBytes
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericMediaPrefetchCacheKey
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericUrlPrefetchTtlMs
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.isServerSong

/** 下一首地址预取依赖的播放器状态和解析能力；每次调用现读，队列和偏好随时会变 */
internal interface GenericUrlPrefetchPort {
    fun ioScope(): CoroutineScope
    fun isApplicationInitialized(): Boolean
    fun isShuffleEnabled(): Boolean
    fun repeatMode(): Int
    fun currentIndex(): Int
    fun currentPlaylist(): List<SongItem>
    fun isLocalSong(song: SongItem): Boolean
    fun isYouTubeTrack(song: SongItem): Boolean
    fun isDirectStreamUrl(url: String?): Boolean
    fun cacheKey(song: SongItem): String

    /** 投机解析：不读预取缓存，不触发解析副作用，也不改动缓存 */
    suspend fun resolveForPrefetch(song: SongItem): SongUrlResult
    fun currentTrackDurationMs(): Long
    fun isNeteaseLocalFallbackEnabled(): Boolean
    fun isReadableLocalMediaUri(url: String): Boolean
    suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult?
}

/**
 * 顺序播放时预解析下一首的地址，直链再预取媒体开头；服务端曲目交给 [ServerMediaPrefetcher]，共用同一个预取槽。
 * 预取槽沿用原先的线程约定，不额外加锁
 */
internal class GenericUrlPrefetchOwner(
    private val port: GenericUrlPrefetchPort,
    private val cachePort: PrefetchCachePort,
    private val media: PlayerCacheMediaPrefetcher,
    private val serverPrefetch: ServerMediaPrefetcher,
    private val demand: PlaybackDemandTracker,
    private val clock: () -> Long,
    private val cache: GenericUrlPrefetchCache = GenericUrlPrefetchCache()
) {
    var inFlightJob: Job? = null
        private set
    var inFlightKey: String? = null
        private set

    fun prefetchNextTrack() {
        if (!port.isApplicationInitialized()) return

        if (port.isShuffleEnabled() || port.repeatMode() == Player.REPEAT_MODE_ONE) {
            cancel(reason = "non_sequential_playback_mode")
            return
        }

        val nextIndex = when {
            port.currentIndex() + 1 in port.currentPlaylist().indices -> port.currentIndex() + 1
            port.repeatMode() == Player.REPEAT_MODE_ALL && port.currentPlaylist().size > 1 -> 0
            else -> -1
        }
        val nextSong = port.currentPlaylist().getOrNull(nextIndex)
        if (nextSong?.isServerSong() == true) {
            prefetchNextServerTrack(nextSong)
            return
        }
        if (nextSong == null ||
            port.isLocalSong(nextSong) ||
            port.isYouTubeTrack(nextSong) ||
            port.isDirectStreamUrl(nextSong.streamUrl)
        ) {
            cancel(reason = "no_supported_next_track")
            return
        }

        val cacheKey = port.cacheKey(nextSong)
        assert(cacheKey.isNotBlank()) { "generic URL prefetch cache key must not be blank" }
        if (cache.containsFresh(cacheKey, clock())) return
        if (inFlightJob?.isActive == true && inFlightKey == cacheKey) {
            return
        }

        cancel(reason = "replace_target")
        inFlightKey = cacheKey
        val launchedJob = port.ioScope().launch {
            try {
                val result = port.resolveForPrefetch(nextSong)
                // 本地兜底命中的受限歌曲同样值得预取, 否则消费方会白等一个不落盘的任务
                if (result is SongUrlResult.Success &&
                    !result.url.startsWith(OFFLINE_CACHE_URL_PREFIX) &&
                    (port.isDirectStreamUrl(result.url) || LocalSongSupport.isLocalMediaUri(result.url))
                ) {
                    cache.put(
                        key = cacheKey,
                        result = result,
                        nowMs = clock(),
                        ttlMsOverride = resolveGenericUrlPrefetchTtlMs(
                            currentTrackDurationMs = port.currentTrackDurationMs()
                        )
                    )
                    if (port.isDirectStreamUrl(result.url)) {
                        prefetchTrackMedia(
                            result = result,
                            cacheKey = cacheKey,
                            song = nextSong
                        )
                    }
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "generic URL prefetch completed: song=${nextSong.name}, key=$cacheKey"
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "generic URL prefetch failed: song=${nextSong.name}, key=$cacheKey",
                    error
                )
            }
        }
        inFlightJob = launchedJob
        launchedJob.invokeOnCompletion {
            if (inFlightJob === launchedJob) {
                inFlightJob = null
                inFlightKey = null
            }
        }
    }

    fun cancel(reason: String) {
        val activeJob = inFlightJob
        if (activeJob?.isActive == true) {
            NPLogger.d(
                "NERI-PlayerManager",
                "cancel generic URL prefetch: reason=$reason, key=$inFlightKey"
            )
        }
        activeJob?.cancel()
        inFlightJob = null
        inFlightKey = null
    }

    fun cancelUnlessReusableFor(
        song: SongItem,
        reason: String
    ) {
        if (song.isServerSong()) {
            // 起播复用已写入的字节，不和投机写入者争抢
            cancel(reason)
            return
        }
        val activeJob = inFlightJob?.takeIf { it.isActive } ?: return
        val reusableKey = song
            .takeUnless { port.isLocalSong(it) || port.isYouTubeTrack(it) || port.isDirectStreamUrl(it.streamUrl) }
            ?.let(port::cacheKey)
        if (reusableKey != null && reusableKey == inFlightKey) {
            NPLogger.d(
                "NERI-PlayerManager",
                "keep reusable generic URL prefetch: reason=$reason, key=$reusableKey"
            )
            return
        }
        activeJob.cancel()
        inFlightJob = null
        inFlightKey = null
    }

    suspend fun consume(
        cacheKey: String,
        song: SongItem
    ): SongUrlResult.Success? {
        // 服务端地址是本地引用，起播不能等待投机媒体 IO
        if (song.isServerSong()) return null
        consumeValid(cacheKey, song)?.let { return it }
        val activeJob = inFlightJob
            ?.takeIf { it.isActive && inFlightKey == cacheKey }
            ?: return null
        activeJob.join()
        return consumeValid(cacheKey, song)
    }

    /** 播放器释放时静默取消在途预取，并丢弃已预取的地址 */
    fun release() {
        inFlightJob?.cancel()
        inFlightJob = null
        inFlightKey = null
        cache.clear()
    }

    @VisibleForTesting
    fun adoptInFlightForTest(job: Job?, key: String?) {
        inFlightJob = job
        inFlightKey = key
    }

    private fun prefetchNextServerTrack(song: SongItem) {
        val cacheKey = port.cacheKey(song)
        if (inFlightJob?.isActive == true && inFlightKey == cacheKey) return
        cancel("replace_server_target")
        val task = serverPrefetch.prepare(song) ?: return
        inFlightKey = cacheKey
        val launched = port.ioScope().launch { task.run() }
        inFlightJob = launched
        launched.invokeOnCompletion {
            if (inFlightJob === launched) {
                inFlightJob = null
                inFlightKey = null
            }
        }
    }

    private suspend fun prefetchTrackMedia(
        result: SongUrlResult.Success,
        cacheKey: String,
        song: SongItem
    ) {
        val mediaCacheKey = resolveGenericMediaPrefetchCacheKey(cacheKey, result)
        if (result.audioInfo == null) return
        if (demand.shouldYieldPrefetch(mediaCacheKey)) return
        val descriptorResult = cachePort.synchronizeDescriptor(
            cacheKey = mediaCacheKey,
            audioInfo = result.audioInfo,
            expectedContentLength = result.expectedContentLength,
            representationIdentity = result.representationIdentity,
            ownerSong = song,
            shouldApplyMutation = { !demand.shouldYieldPrefetch(mediaCacheKey) }
        )
        if (!descriptorResult.allowsCustomCacheKey()) {
            NPLogger.w(
                "NERI-PlayerManager",
                "skip generic media prefetch because cache descriptor was not synchronized: " +
                    "song=${song.name}, key=$mediaCacheKey, result=$descriptorResult"
            )
            return
        }
        when (
            cachePort.prepareForPrefetch(
                cacheKey = mediaCacheKey,
                shouldApplyMutation = { !demand.shouldYieldPrefetch(mediaCacheKey) }
            )
        ) {
            CachePrefetchReadiness.COMPLETE -> return
            CachePrefetchReadiness.UNAVAILABLE -> return
            CachePrefetchReadiness.READY_FOR_PREFETCH -> Unit
        }
        val prefetchedBytes = runCatching {
            media.prefetchIntoPlayerCache(
                url = result.url,
                cacheKey = mediaCacheKey,
                targetBytes = resolveGenericMediaPrefetchBytes(result.expectedContentLength)
            )
        }.getOrElse { error ->
            NPLogger.w(
                "NERI-PlayerManager",
                "generic media prefetch failed: song=${song.name}, key=$mediaCacheKey, " +
                "error=${error.message}"
            )
            return
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "generic media prefetch finished: song=${song.name}, key=$mediaCacheKey, " +
                "prefetchedBytes=$prefetchedBytes, targetBytes=" +
                resolveGenericMediaPrefetchBytes(result.expectedContentLength)
        )
    }

    private suspend fun consumeValid(
        cacheKey: String,
        song: SongItem
    ): SongUrlResult.Success? {
        val result = cache.consume(cacheKey, clock()) ?: return null
        // 预取到消费之间开关可能被关掉或文件失效, 复验不过就丢弃走全新解析
        if (result.isNeteaseLocalFallback &&
            LocalSongSupport.isLocalMediaUri(result.url)
        ) {
            val verifiedFallback = if (
                port.isNeteaseLocalFallbackEnabled() && port.isReadableLocalMediaUri(result.url)
            ) {
                port.resolveNeteaseMatchedLocalSource(song)
            } else {
                null
            }
            if (verifiedFallback is SongUrlResult.Success) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "generic URL prefetch local fallback revalidated: key=$cacheKey"
                )
                return verifiedFallback
            }
            NPLogger.d(
                "NERI-PlayerManager",
                "drop stale local prefetch result: key=$cacheKey"
            )
            return null
        }
        NPLogger.d("NERI-PlayerManager", "generic URL prefetch cache hit: key=$cacheKey")
        return result
    }
}
