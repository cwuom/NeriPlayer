package moe.ouom.neriplayer.core.player.prefetch

import androidx.annotation.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.runtime.prefetch.YouTubePrefetchRunner
import moe.ouom.neriplayer.core.player.runtime.prefetch.YouTubePrefetchTask
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.buildYouTubePlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.buildYouTubeRepresentationIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId

private const val YOUTUBE_WARMUP_MIN_PREFETCH_BYTES = 256L * 1024L
private const val YOUTUBE_WARMUP_FIRST_TRACK_PREFETCH_BYTES = 1536L * 1024L
private const val YOUTUBE_WARMUP_SECOND_TRACK_PREFETCH_BYTES = 1024L * 1024L
private const val YOUTUBE_WARMUP_FOLLOWING_TRACK_PREFETCH_BYTES = 512L * 1024L
private const val YOUTUBE_PREFETCH_MAX_CONCURRENCY = 2
private const val YOUTUBE_PLAYABLE_URL_WARMUP_MAX_IDS = 2

private data class YouTubeWarmupTarget(
    val videoId: String,
    val quality: String,
    val cacheKeys: List<String>
)

private data class YouTubePrefetchSpec(
    val videoId: String,
    val preferredQuality: String,
    val slot: Int,
    val windowSize: Int,
    val source: String
)

@VisibleForTesting
internal fun selectYouTubePrefetchVideoIds(
    videoIds: List<String>,
    maxIds: Int = YOUTUBE_PLAYABLE_URL_WARMUP_MAX_IDS
): List<String> = videoIds.take(maxIds.coerceAtLeast(0))

@VisibleForTesting
internal fun selectYouTubePlayableUrlWarmupIds(
    videoIds: List<String>,
    maxIds: Int = YOUTUBE_PLAYABLE_URL_WARMUP_MAX_IDS
): List<String> = selectYouTubePrefetchVideoIds(videoIds, maxIds)

/** YouTube 预取依赖的播放器状态和仓库操作；每次调用现读，作用域和音质偏好会随时变化 */
internal interface YouTubePrefetchPort {
    fun ioScope(): CoroutineScope
    fun isYouTubeEnabled(): Boolean
    fun isApplicationInitialized(): Boolean
    fun preferredQuality(): String
    fun isYouTubeTrack(song: SongItem): Boolean
    fun cacheKey(videoId: String, preferredQuality: String): String

    /** 不联网也能直接放的缓存键，第一个就是 [cacheKey] */
    fun playableCacheKeys(videoId: String, preferredQuality: String): List<String>
    fun warmBootstrap()
    fun kickoffPlayableAudioPrefetch(videoId: String, preferredQuality: String)
    fun cancelPendingPrefetchResolves(exceptVideoId: String?)
    suspend fun resolvePlayableAudio(videoId: String, preferredQuality: String): YouTubePlayableAudio?
}

/**
 * YouTube 队列窗口预取：先预解析当前与下一首的播放地址，再把媒体开头写进播放缓存。
 * 窗口任务和曲目集合沿用原先的线程约定，不额外加锁
 */
internal class YouTubePrefetchOwner(
    private val port: YouTubePrefetchPort,
    private val cachePort: PrefetchCachePort,
    private val media: PlayerCacheMediaPrefetcher,
    private val demand: PlaybackDemandTracker,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
) {
    private val activeWindow = AtomicReference<Job?>()
    val windowJob: Job? get() = activeWindow.get()
    var windowVideoIds: Set<String> = emptySet()
        get() = if (windowJob == null) emptySet() else field
        private set
    private val streamWarmupJobs = ConcurrentHashMap<String, Job>()
    private var urlWarmup: Pair<YouTubeWarmupTarget, Job>? = null

    fun prefetchQueueWindow(
        playlist: List<SongItem>,
        startIndex: Int,
        source: String
    ) {
        if (!canRunPrefetch(source)) {
            return
        }
        val targets = resolveYouTubeWarmupTargets(
            playlist = playlist,
            currentSongIndex = startIndex,
            preferredQuality = port.preferredQuality()
        )
        if (!targets.hasWork) {
            return
        }
        // 地址解析会触发 player API 和签名解码, 先保证当前曲目与下一首, 后续曲目交给字节预取按需推进
        val ids = selectYouTubePrefetchVideoIds(targets.prefetchVideoIds)
        val candidates = ids.map { warmupTarget(it, targets.preferredQuality) }
        windowJob?.cancel()
        windowVideoIds = ids.toSet()
        val launchedJob = port.ioScope().launch {
            val missing = candidates.filterNot {
                ensureActive()
                isFullyCached(it)
            }.map { it.videoId }
            if (missing.isEmpty()) return@launch
            // 文件检查期间可能已切歌，回到播放命令所在的线程再启动解析
            withContext(mainDispatcher) {
                ensureActive()
                windowVideoIds = missing.toSet()
                port.warmBootstrap()
                kickoffPlayableAudioPrefetches(missing, targets.preferredQuality, source)
            }
            launchMediaWindow(missing, targets.preferredQuality, source)
        }
        activeWindow.set(launchedJob)
        launchedJob.invokeOnCompletion {
            // IO 上结束的旧任务不能清掉新窗口，否则切歌时会漏掉取消
            activeWindow.compareAndSet(launchedJob, null)
        }
    }

    private fun CoroutineScope.launchMediaWindow(priorityVideoIds: List<String>, quality: String, source: String) {
        val specs = priorityVideoIds.mapIndexed { slot, videoId ->
            YouTubePrefetchSpec(
                videoId = videoId,
                preferredQuality = quality,
                slot = slot,
                windowSize = priorityVideoIds.size,
                source = source
            )
        }.associateBy { it.videoId }
        YouTubePrefetchRunner(
            task = YouTubePrefetchTask { videoId ->
                val spec = specs[videoId] ?: return@YouTubePrefetchTask
                prefetchPlayableAudio(spec)
            },
            maxConcurrency = YOUTUBE_PREFETCH_MAX_CONCURRENCY
        ).launch(this, priorityVideoIds)
    }

    fun prefetchPlayableUrlWindow(
        playlist: List<SongItem>,
        startIndex: Int,
        source: String
    ) {
        if (!canRunPrefetch(source)) {
            return
        }
        val targets = resolveYouTubeImmediatePlaybackWarmupTargets(
            playlist = playlist,
            currentSongIndex = startIndex,
            preferredQuality = port.preferredQuality()
        )
        val videoId = selectYouTubePlayableUrlWarmupIds(targets.prefetchVideoIds).firstOrNull() ?: return
        launchUrlWarmup(warmupTarget(videoId, targets.preferredQuality), source, bootstrap = true)
    }

    fun kickoffPlaybackIntentWarmup(
        song: SongItem,
        source: String
    ) {
        if (!canRunPrefetch(source)) {
            return
        }
        if (!port.isYouTubeTrack(song)) {
            return
        }
        val videoId = youTubeVideoId(song) ?: return
        launchUrlWarmup(warmupTarget(videoId, port.preferredQuality()), source, bootstrap = false)
    }

    private fun launchUrlWarmup(target: YouTubeWarmupTarget, source: String, bootstrap: Boolean) {
        val previous = urlWarmup
        if (previous != null && previous.first == target && previous.second.isActive) return
        previous?.second?.cancel()
        val job = port.ioScope().launch {
            val cached = isFullyCached(target)
            withContext(mainDispatcher) {
                ensureActive()
                if (cached) return@withContext
                if (bootstrap) port.warmBootstrap()
                kickoffPlayableAudioPrefetches(listOf(target.videoId), target.quality, source)
            }
        }
        urlWarmup = target to job
    }

    private fun cancelUrlWarmupExcept(videoId: String?) {
        val active = urlWarmup ?: return
        if (active.first.videoId == videoId) return
        active.second.cancel()
        urlWarmup = null
    }

    fun cancelUnlessReusableFor(
        song: SongItem,
        reason: String
    ) {
        val activePrefetchJob = windowJob
        if (!port.isYouTubeTrack(song)) {
            cancelUrlWarmupExcept(null)
            clearWindow(activePrefetchJob)
            return
        }
        val videoId = youTubeVideoId(song)
        cancelUrlWarmupExcept(videoId)
        if (canReuseWindow(activePrefetchJob, videoId)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "keep reusable YouTube prefetch: reason=$reason, videoId=$videoId, ids=${windowVideoIds.joinToString()}"
            )
            return
        }
        clearWindow(activePrefetchJob)
    }

    fun cancelForPlaybackDemand(
        song: SongItem,
        reason: String
    ) {
        val targetVideoId = if (port.isYouTubeTrack(song)) youTubeVideoId(song) else null
        cancelUrlWarmupExcept(targetVideoId)
        // 字节预取和地址解析预取是两套任务, 只停前者会让整队解析继续占着闸门
        port.cancelPendingPrefetchResolves(targetVideoId)
        val activePrefetchJob = windowJob ?: return
        NPLogger.d(
            "NERI-PlayerManager",
            "cancel YouTube prefetch for playback demand: reason=$reason, targetVideoId=$targetVideoId, ids=${windowVideoIds.joinToString()}"
        )
        clearWindow(activePrefetchJob)
    }

    fun cancelQueueWindow() {
        cancelUrlWarmupExcept(null)
        clearWindow(windowJob)
    }

    @VisibleForTesting
    fun adoptWindowForTest(job: Job?, videoIds: Set<String>) {
        activeWindow.set(job)
        windowVideoIds = videoIds
    }

    private fun canRunPrefetch(source: String): Boolean {
        if (!port.isYouTubeEnabled()) {
            NPLogger.d("NERI-PlayerManager", "skip disabled YouTube prefetch: source=$source")
            return false
        }
        if (port.isApplicationInitialized()) {
            return true
        }
        NPLogger.d("NERI-PlayerManager", "skip YouTube prefetch before initialization: source=$source")
        return false
    }

    /** 整首都在缓存里就不必再向 YouTube 要播放地址 */
    private fun isFullyCached(target: YouTubeWarmupTarget): Boolean =
        target.cacheKeys.any(cachePort::hasCompleteCache)

    private fun warmupTarget(videoId: String, quality: String) =
        YouTubeWarmupTarget(videoId, quality, port.playableCacheKeys(videoId, quality))

    private fun youTubeVideoId(song: SongItem): String? = song.audioId
        ?.takeIf(String::isNotBlank)
        ?: extractYouTubeMusicVideoId(song.mediaUri)

    private fun canReuseWindow(activePrefetchJob: Job?, videoId: String?): Boolean =
        activePrefetchJob?.isActive == true &&
            !videoId.isNullOrBlank() &&
            windowVideoIds.contains(videoId)

    private fun clearWindow(activePrefetchJob: Job?) {
        activePrefetchJob?.cancel()
        activeWindow.set(null)
        windowVideoIds = emptySet()
    }

    private suspend fun shouldStartMediaCachePrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean = { true }
    ): Boolean {
        return when (cachePort.prepareForPrefetch(cacheKey, shouldApplyMutation)) {
            CachePrefetchReadiness.COMPLETE -> false
            CachePrefetchReadiness.READY_FOR_PREFETCH -> true
            CachePrefetchReadiness.UNAVAILABLE -> {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "skip YouTube media prefetch because the cache cannot be repaired safely: key=$cacheKey"
                )
                false
            }
        }
    }

    private fun kickoffPlayableAudioPrefetches(
        videoIds: List<String>,
        preferredQuality: String,
        source: String
    ) {
        videoIds.forEach { videoId ->
            port.kickoffPlayableAudioPrefetch(videoId, preferredQuality)
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "kickoff YouTube playable URL prefetches: source=$source, ids=${videoIds.joinToString()}, preferredQuality=$preferredQuality"
        )
    }

    private suspend fun prefetchPlayableAudio(spec: YouTubePrefetchSpec) {
        val cacheKey = port.cacheKey(spec.videoId, spec.preferredQuality)
        if (demand.shouldYieldPrefetch(cacheKey)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "skip YouTube media prefetch because playback demand is active: videoId=${spec.videoId}, cacheKey=$cacheKey, source=${spec.source}"
            )
            return
        }
        if (!shouldStartMediaCachePrefetch(
                cacheKey = cacheKey,
                shouldApplyMutation = { !demand.shouldYieldPrefetch(cacheKey) }
            )
        ) {
            return
        }
        val existingJob = streamWarmupJobs[cacheKey]
        if (existingJob?.isActive == true) {
            return
        }
        runStreamWarmup(spec, cacheKey)
    }

    /** 同一缓存键只登记一个写入任务；结束时按任务身份注销，不误删后来者 */
    private suspend fun runStreamWarmup(spec: YouTubePrefetchSpec, cacheKey: String) {
        val createdJob = currentCoroutineContext()[Job]
        registerStreamWarmup(cacheKey, createdJob)
        val startedAtMs = System.currentTimeMillis()
        try {
            prefetchDirectStream(spec, cacheKey, startedAtMs)
        } catch (error: Exception) {
            if (error is CancellationException) {
                throw error
            }
            NPLogger.fallback(
                "NERI-PlayerManager",
                "YouTube media prefetch failed: videoId=${spec.videoId}, cacheKey=$cacheKey, slot=${spec.slot}, source=${spec.source}",
                error
            )
        } finally {
            unregisterStreamWarmup(cacheKey, createdJob)
        }
    }

    private fun registerStreamWarmup(cacheKey: String, createdJob: Job?) {
        if (createdJob != null) {
            streamWarmupJobs[cacheKey] = createdJob
        }
    }

    private fun unregisterStreamWarmup(cacheKey: String, createdJob: Job?) {
        if (createdJob != null) {
            streamWarmupJobs.remove(cacheKey, createdJob)
        }
    }

    private suspend fun prefetchDirectStream(spec: YouTubePrefetchSpec, cacheKey: String, startedAtMs: Long) {
        val playableAudio = port.resolvePlayableAudio(spec.videoId, spec.preferredQuality) ?: return
        if (playableAudio.streamType != YouTubePlayableStreamType.DIRECT) {
            NPLogger.d(
                "NERI-PlayerManager",
                "skip media prefetch for non-direct YouTube stream: " +
                    "videoId=${spec.videoId}, type=${playableAudio.streamType}, source=${spec.source}"
            )
            return
        }
        if (!synchronizeStreamDescriptor(cacheKey, playableAudio)) {
            return
        }
        if (demand.shouldYieldPrefetch(cacheKey)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "skip YouTube media prefetch after resolve because playback demand is active: videoId=${spec.videoId}, cacheKey=$cacheKey, source=${spec.source}"
            )
            return
        }
        if (!shouldStartMediaCachePrefetch(
                cacheKey = cacheKey,
                shouldApplyMutation = { !demand.shouldYieldPrefetch(cacheKey) }
            )
        ) {
            return
        }
        writeStreamPrefix(spec, cacheKey, playableAudio, startedAtMs)
    }

    private suspend fun synchronizeStreamDescriptor(
        cacheKey: String,
        playableAudio: YouTubePlayableAudio
    ): Boolean {
        val playbackAudioInfo = buildYouTubePlaybackAudioInfo(playableAudio) { it.toString() }
        val representationIdentity = buildYouTubeRepresentationIdentity(playableAudio)
        val synchronization = cachePort.synchronizeDescriptor(
            cacheKey = cacheKey,
            audioInfo = playbackAudioInfo,
            expectedContentLength = playableAudio.contentLength,
            representationIdentity = representationIdentity,
            ownerSong = null,
            shouldApplyMutation = {
                !demand.shouldYieldPrefetch(cacheKey)
            }
        )
        if (synchronization.allowsCustomCacheKey()) {
            return true
        }
        NPLogger.w(
            "NERI-PlayerManager",
            "skip YouTube media prefetch because cache descriptor was not synchronized: " +
                "key=$cacheKey, result=$synchronization"
        )
        return false
    }

    private suspend fun writeStreamPrefix(
        spec: YouTubePrefetchSpec,
        cacheKey: String,
        playableAudio: YouTubePlayableAudio,
        startedAtMs: Long
    ) {
        val targetBytes = resolveYouTubeWarmupPrefetchBytes(
            slot = spec.slot,
            windowSize = spec.windowSize,
            contentLength = playableAudio.contentLength
        )
        if (targetBytes <= 0L) {
            return
        }
        val prefetchedBytes = media.prefetchIntoPlayerCache(
            url = playableAudio.url,
            cacheKey = cacheKey,
            targetBytes = targetBytes
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "YouTube media prefetch finished: videoId=${spec.videoId}, cacheKey=$cacheKey, slot=${spec.slot}, source=${spec.source}, prefetchedBytes=$prefetchedBytes, targetBytes=$targetBytes, contentLength=${playableAudio.contentLength}, elapsedMs=${System.currentTimeMillis() - startedAtMs}"
        )
    }
}

@VisibleForTesting
internal fun resolveYouTubeWarmupPrefetchBytes(
    slot: Int,
    windowSize: Int,
    contentLength: Long?
): Long {
    val boostedBytes = boostYouTubeWarmupBytes(
        baseBytes = youTubeWarmupBaseBytes(slot),
        slot = slot,
        windowSize = windowSize
    )
    return contentLength
        ?.takeIf { it > 0L }
        ?.coerceAtMost(boostedBytes)
        ?: boostedBytes
}

private fun youTubeWarmupBaseBytes(slot: Int): Long = when (slot) {
    0 -> YOUTUBE_WARMUP_FIRST_TRACK_PREFETCH_BYTES
    1 -> YOUTUBE_WARMUP_SECOND_TRACK_PREFETCH_BYTES
    else -> YOUTUBE_WARMUP_FOLLOWING_TRACK_PREFETCH_BYTES
}

private fun boostYouTubeWarmupBytes(baseBytes: Long, slot: Int, windowSize: Int): Long = when {
    windowSize <= 2 -> (baseBytes * 3L) / 2L
    windowSize == 3 && slot == 0 -> {
        baseBytes + YOUTUBE_WARMUP_FOLLOWING_TRACK_PREFETCH_BYTES
    }
    else -> baseBytes
}.coerceAtLeast(YOUTUBE_WARMUP_MIN_PREFETCH_BYTES)
