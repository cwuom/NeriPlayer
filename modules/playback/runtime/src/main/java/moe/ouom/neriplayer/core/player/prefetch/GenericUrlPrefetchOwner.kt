package moe.ouom.neriplayer.core.player.prefetch

import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.runtime.prefetch.GENERIC_URL_PREFETCH_RETRY_COUNT
import moe.ouom.neriplayer.core.player.runtime.prefetch.GenericUrlPrefetchCache
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericMediaPrefetchBytes
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericMediaPrefetchCacheKey
import moe.ouom.neriplayer.core.player.runtime.prefetch.resolveGenericUrlPrefetchTtlMs
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.cache.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.isServerSong

/** 下一首地址预取依赖的播放器状态和解析能力；每次调用现读，队列和偏好随时会变 */
internal interface GenericUrlPrefetchPort {
    fun ioScope(): CoroutineScope
    fun isApplicationInitialized(): Boolean

    /** 当前曲已就绪且不在切歌途中，这时预取才不会和起播抢网络 */
    fun isCurrentTrackReady(): Boolean
    fun isShuffleEnabled(): Boolean
    fun repeatMode(): Int
    fun currentIndex(): Int
    fun currentPlaylist(): List<SongItem>
    fun isLocalSong(song: SongItem): Boolean
    fun isYouTubeTrack(song: SongItem): Boolean
    fun isDirectStreamUrl(url: String?): Boolean
    fun cacheKey(song: SongItem): String

    /** 投机解析：不读预取缓存，不触发解析副作用，也不改动缓存；重试次数和失败类别经 [retryBudget] 往返 */
    suspend fun resolveForPrefetch(song: SongItem, retryBudget: SongUrlRetryBudget): SongUrlResult
    fun currentTrackDurationMs(): Long
    fun isNeteaseLocalFallbackEnabled(): Boolean
    fun isReadableLocalMediaUri(url: String): Boolean
    suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult?

    /** 网易云拒绝结论成立的前提；预取发出后其中任何一项变了，结论就不能交给起播 */
    fun refusalContext(): PrefetchRefusalContext
}

/** 拒绝只对发出请求的账号和当时允许的替代音源成立：换账号、进出一起听或改换源设置后都要重新完整解析 */
internal data class PrefetchRefusalContext(
    val neteaseAccountKey: String?,
    val alternateSourcesDeferred: Boolean,
    val localFallbackEnabled: Boolean,
    val autoBiliSourceEnabled: Boolean,
    val modRevision: Int = 0
)

/**
 * 预解析自动续播的下一首地址，直链再预取媒体开头；服务端曲目交给 [ServerMediaPrefetcher]，共用同一个预取槽。
 * 随机播放已物理重排队列，下一首同样按队列顺序取。预取槽沿用原先的线程约定，不额外加锁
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

    // 只在预取槽仍被占用时读取，每次占槽都会覆盖
    private var inFlightRefusal: RefusalRecord? = null

    /** 在途地址预取确认拒绝时填入当时的前提，等这次预取的起播据此判断结论还算不算数 */
    private class RefusalRecord {
        @Volatile
        var premises: PrefetchRefusalContext? = null
    }

    fun prefetchNextTrack() {
        if (!port.isApplicationInitialized()) return

        if (port.repeatMode() == Player.REPEAT_MODE_ONE) {
            cancel(reason = "repeat_one")
            return
        }
        prefetchSequentialNextTrack()
    }

    /** 队列或随机模式变了，按新顺序重新对准下一首；当前曲还没就绪时留给 READY 回调 */
    fun retargetNextTrack() {
        if (port.isCurrentTrackReady()) prefetchNextTrack()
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
        val reusableKey = reusableCacheKey(song)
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

    /**
     * 交出预取到的地址；正在等的预取确认服务端拒绝时返回 [SongUrlResult.Failure]，
     * 其余情况返回 null，由调用方完整解析
     */
    suspend fun consume(
        cacheKey: String,
        song: SongItem
    ): SongUrlResult? {
        // 服务端地址是本地引用，起播不能等待投机媒体 IO
        if (song.isServerSong()) return null
        consumeValid(cacheKey, song)?.let { return it }
        val activeJob = inFlightJob
            ?.takeIf { it.isActive && inFlightKey == cacheKey }
            ?: return null
        val refusal = inFlightRefusal
        activeJob.join()
        return resultAfterPrefetch(cacheKey, song, refusal)
    }

    private suspend fun resultAfterPrefetch(
        cacheKey: String,
        song: SongItem,
        refusal: RefusalRecord?
    ): SongUrlResult? {
        val refusedUnder = heldRefusal(cacheKey, refusal) ?: return consumeValid(cacheKey, song)
        return localSourceAfterRefusal(song, refusedUnder) ?: SongUrlResult.Failure
    }

    /** 只认刚等到、且前提没变的结论：之前留下的拒绝记录可能已被登录或换源设置推翻 */
    private fun heldRefusal(cacheKey: String, refusal: RefusalRecord?): PrefetchRefusalContext? {
        val refusedUnder = refusal?.premises ?: return null
        return refusedUnder.takeIf { cache.isDefinitiveFailure(cacheKey, clock()) && it == port.refusalContext() }
    }

    /** 预取查过本地匹配之后扫描可能刚提交了可读文件，完整解析在拒绝后也会查本地，交出拒绝前同样再查一次 */
    private suspend fun localSourceAfterRefusal(
        song: SongItem,
        refusedUnder: PrefetchRefusalContext
    ): SongUrlResult.Success? {
        if (!refusedUnder.localFallbackEnabled || refusedUnder.alternateSourcesDeferred) return null
        return port.resolveNeteaseMatchedLocalSource(song) as? SongUrlResult.Success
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
        inFlightRefusal = null
    }

    private fun prefetchSequentialNextTrack() {
        val playlist = port.currentPlaylist()
        val nextSong = PlayerQueueNavigationOwner.prefetchNextIndex(
            queueSize = playlist.size,
            currentIndex = port.currentIndex(),
            repeatMode = port.repeatMode(),
            shuffleEnabled = port.isShuffleEnabled(),
            skips = queueSkipsIn(playlist)
        )?.let(playlist::getOrNull)
        if (nextSong?.isServerSong() == true) {
            prefetchNextServerTrack(nextSong)
            return
        }
        if (nextSong == null || isUnsupportedUrlPrefetchTrack(nextSong)) {
            cancel(reason = "no_supported_next_track")
            return
        }
        prefetchNextUrlTrack(nextSong)
    }

    /** 本地、YouTube 和直链曲目不需要预解析地址 */
    private fun isUnsupportedUrlPrefetchTrack(song: SongItem): Boolean =
        port.isLocalSong(song) || port.isYouTubeTrack(song) || port.isDirectStreamUrl(song.streamUrl)

    private fun reusableCacheKey(song: SongItem): String? = song
        .takeUnless { isUnsupportedUrlPrefetchTrack(it) }
        ?.let(port::cacheKey)

    private fun isInFlight(cacheKey: String): Boolean =
        inFlightJob?.isActive == true && inFlightKey == cacheKey

    /** 占用预取槽；任务结束时只清理仍属于自己的槽位 */
    private fun launchInSlot(
        cacheKey: String,
        refusal: RefusalRecord? = null,
        block: suspend CoroutineScope.() -> Unit
    ) {
        inFlightKey = cacheKey
        inFlightRefusal = refusal
        val launchedJob = port.ioScope().launch(block = block)
        inFlightJob = launchedJob
        launchedJob.invokeOnCompletion {
            if (inFlightJob === launchedJob) {
                inFlightJob = null
                inFlightKey = null
            }
        }
    }

    private fun prefetchNextUrlTrack(nextSong: SongItem) {
        val cacheKey = port.cacheKey(nextSong)
        assert(cacheKey.isNotBlank()) { "generic URL prefetch cache key must not be blank" }
        if (cache.containsFresh(cacheKey, clock())) {
            // 新目标已有结论；改队列前的旧目标不再需要，别让它继续解析和下载
            if (!isInFlight(cacheKey)) cancel(reason = "replace_target")
            return
        }
        if (isInFlight(cacheKey)) {
            return
        }

        cancel(reason = "replace_target")
        val refusal = RefusalRecord()
        launchInSlot(cacheKey, refusal) { resolveNextUrlTrack(nextSong, cacheKey, refusal) }
    }

    private suspend fun resolveNextUrlTrack(nextSong: SongItem, cacheKey: String, refusal: RefusalRecord) {
        try {
            // 请求发出前记下前提：之后再换账号，这次请求仍是按旧账号发出的
            val premises = port.refusalContext()
            val retryBudget = SongUrlRetryBudget(GENERIC_URL_PREFETCH_RETRY_COUNT, ModUrlRequest(ModUrlReason.Next))
            val result = port.resolveForPrefetch(nextSong, retryBudget)
            if (result is SongUrlResult.Failure && retryBudget.lastFailureKind == SongUrlFailureKind.DEFINITIVE) {
                refusal.premises = premises
                rememberDefinitiveFailure(nextSong, cacheKey)
            }
            // 本地兜底命中的受限歌曲同样值得预取, 否则消费方会白等一个不落盘的任务
            if (result is SongUrlResult.Success && isPrefetchableUrl(result.url)) {
                cache.put(
                    key = cacheKey,
                    result = result,
                    nowMs = clock(),
                    ttlMsOverride = prefetchTtlMs(result.expiresAtMs)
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

    /** 服务端已明确拒绝：有效期内不再重复预取，正在等这次预取的起播也直接沿用结论 */
    private fun rememberDefinitiveFailure(song: SongItem, cacheKey: String) {
        cache.putDefinitiveFailure(cacheKey, clock(), prefetchTtlMs())
        NPLogger.d(
            "NERI-PlayerManager",
            "generic URL prefetch confirmed unavailable: song=${song.name}, key=$cacheKey"
        )
    }

    private fun prefetchTtlMs(): Long =
        resolveGenericUrlPrefetchTtlMs(currentTrackDurationMs = port.currentTrackDurationMs())

    /** 来源说过地址能用多久的，过期的不留 */
    private fun prefetchTtlMs(expiresAtMs: Long?): Long =
        if (expiresAtMs == null) prefetchTtlMs() else minOf(prefetchTtlMs(), expiresAtMs - clock())

    private fun isPrefetchableUrl(url: String): Boolean =
        !url.startsWith(OFFLINE_CACHE_URL_PREFIX) &&
            (port.isDirectStreamUrl(url) || LocalSongSupport.isLocalMediaUri(url))

    private fun prefetchNextServerTrack(song: SongItem) {
        val cacheKey = port.cacheKey(song)
        if (isInFlight(cacheKey)) return
        cancel("replace_server_target")
        val task = serverPrefetch.prepare(song) ?: return
        launchInSlot(cacheKey) { task.run() }
    }

    private suspend fun prefetchTrackMedia(
        result: SongUrlResult.Success,
        cacheKey: String,
        song: SongItem
    ) {
        val mediaCacheKey = resolveGenericMediaPrefetchCacheKey(cacheKey, result)
        if (result.audioInfo == null) return
        // 已经整首缓存好，这次只是提前问到更好的音质：为了预取一小段就删掉它，断网时反而没得放
        if (cachePort.hasCompleteCache(mediaCacheKey)) return
        // 试听和换源的媒体另有缓存键，而起播在找到地址之前只登记了歌曲原来的键；它正等着这次的地址，不能让它再等一段下载
        if (demand.shouldYieldPrefetch(mediaCacheKey) || demand.shouldYieldPrefetch(cacheKey)) return
        if (!prepareTrackMediaCache(result, mediaCacheKey, song)) return
        writeTrackMedia(result, mediaCacheKey, song)
    }

    private suspend fun prepareTrackMediaCache(
        result: SongUrlResult.Success,
        mediaCacheKey: String,
        song: SongItem
    ): Boolean {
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
            return false
        }
        return when (
            cachePort.prepareForPrefetch(
                cacheKey = mediaCacheKey,
                shouldApplyMutation = { !demand.shouldYieldPrefetch(mediaCacheKey) }
            )
        ) {
            CachePrefetchReadiness.COMPLETE -> false
            CachePrefetchReadiness.UNAVAILABLE -> false
            CachePrefetchReadiness.READY_FOR_PREFETCH -> true
        }
    }

    private suspend fun writeTrackMedia(
        result: SongUrlResult.Success,
        mediaCacheKey: String,
        song: SongItem
    ) {
        val prefetchedBytes = runCatching {
            media.prefetchIntoPlayerCache(
                url = result.url,
                cacheKey = mediaCacheKey,
                targetBytes = resolveGenericMediaPrefetchBytes(result.expectedContentLength)
            )
        }.getOrElse { error ->
            NPLogger.fallback(
                "NERI-PlayerManager",
                "generic media prefetch failed: id=${song.id}, song=${song.name}, key=$mediaCacheKey",
                error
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
