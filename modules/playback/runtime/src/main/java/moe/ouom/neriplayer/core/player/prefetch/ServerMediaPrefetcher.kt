@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.engine.datasource.CacheReadTrafficDataSource
import moe.ouom.neriplayer.core.player.engine.datasource.SpaceAwareCacheDataSink
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lifecycle.shouldUsePlaybackMediaCache
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.runtime.prefetch.canPrefetchServerMedia
import moe.ouom.neriplayer.core.player.runtime.prefetch.serverMediaPrefetchBytes
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

/** 服务端预取依赖的播放器状态；[ServerMediaPrefetcher.canStartServerPrefetch] 在主线程现读 */
internal interface ServerMediaPrefetchPort {
    fun subsonicRepository(): SubsonicRepository?
    fun isPlayerInitialized(): Boolean
    fun player(): ExoPlayer
    fun repeatMode(): Int
    fun currentIndex(): Int
    fun currentPlaylist(): List<SongItem>
    fun context(): Context
}

/** 已通过前置检查的一次服务端预取，由调用方放进预取槽后台执行 */
internal fun interface ServerPrefetchTask {
    suspend fun run()
}

/** 服务端下一首的媒体预取：只在不计流量、缓冲充足且仍是下一首时写入播放缓存 */
internal class ServerMediaPrefetcher(
    private val port: ServerMediaPrefetchPort,
    private val cachePort: PrefetchCachePort,
    private val demand: PlaybackDemandTracker,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /** 缓存、仓库或账号不可用时返回 null，调用方不占用预取槽 */
    fun prepare(song: SongItem): ServerPrefetchTask? {
        if (cachePort.cache() == null || !shouldUsePlaybackMediaCache(cachePort.currentCacheSize())) return null
        val repository = port.subsonicRepository() ?: return null
        val ref = ServerSongRef.from(song) ?: return null
        val revision = repository.accounts.profile(ref.profileId)?.revision ?: return null
        return ServerPrefetchTask { prefetch(song, repository, ref, revision) }
    }

    private suspend fun prefetch(song: SongItem, repository: SubsonicRepository, ref: ServerSongRef, revision: Long) {
        try {
            withTimeout(30_000L) {
                if (!awaitPrefetchWindow(repository, ref, revision)) return@withTimeout
                val result = repository.playback(song) as? SongUrlResult.Success ?: return@withTimeout
                prefetchResolved(song, repository, ref, revision, result)
            }
        } catch (_: TimeoutCancellationException) {
            NPLogger.d("NERI-PlayerManager", "server prefetch reached its time budget: key=${ref.cacheKey}")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { NPLogger.d("NERI-PlayerManager", "server media prefetch unavailable: key=${ref.cacheKey}") }
    }

    /** READY 可能早于前向缓冲达到安全阈值；等待期间账号配置变了就放弃 */
    private suspend fun awaitPrefetchWindow(repository: SubsonicRepository, ref: ServerSongRef, revision: Long): Boolean {
        while (!canStartServerPrefetch(ref.cacheKey)) {
            if (!isSameProfileRevision(repository, ref, revision)) return false
            delay(250L)
        }
        return true
    }

    private suspend fun prefetchResolved(
        song: SongItem,
        repository: SubsonicRepository,
        ref: ServerSongRef,
        revision: Long,
        result: SongUrlResult.Success
    ) {
        val bytes = serverMediaPrefetchBytes(result.expectedContentLength, cachePort.currentCacheSize())
        if (bytes <= 0L) return
        val context = currentCoroutineContext()
        val mutationAllowed = {
            context.isActive && isSameProfileRevision(repository, ref, revision) &&
                !demand.shouldYieldPrefetch(ref.cacheKey)
        }
        context.ensureActive()
        if (!canStartServerPrefetch(ref.cacheKey) || !mutationAllowed()) return
        if (!prepareCacheForPrefetch(song, ref, result, bytes, mutationAllowed)) return
        val read = prefetchServerIntoPlayerCache(result.url, ref.cacheKey, bytes) {
            isSameProfileRevision(repository, ref, revision)
        }
        NPLogger.d("NERI-PlayerManager", "server media prefetch finished: key=${ref.cacheKey}, bytes=$read, target=$bytes")
    }

    private fun isSameProfileRevision(repository: SubsonicRepository, ref: ServerSongRef, revision: Long): Boolean =
        repository.accounts.profile(ref.profileId)?.revision == revision

    private suspend fun prepareCacheForPrefetch(
        song: SongItem,
        ref: ServerSongRef,
        result: SongUrlResult.Success,
        bytes: Long,
        mutationAllowed: () -> Boolean
    ): Boolean {
        val descriptor = cachePort.synchronizeDescriptor(
            ref.cacheKey, result.audioInfo, result.expectedContentLength, result.representationIdentity,
            ownerSong = song, shouldApplyMutation = mutationAllowed
        )
        if (!descriptor.allowsCustomCacheKey()) return false
        if (cachePort.cache()?.isCached(ref.cacheKey, 0L, bytes) == true) return false
        return cachePort.prepareForPrefetch(ref.cacheKey, mutationAllowed) == CachePrefetchReadiness.READY_FOR_PREFETCH
    }

    suspend fun canStartServerPrefetch(cacheKey: String): Boolean {
        if (!playerAllowsPrefetch(cacheKey)) return false
        // 可写性会读取磁盘余量，只有播放和网络条件都满足才在 IO 上查询。查询期间可能换到计流量的网络，所以网络最后再看一次
        return withContext(ioDispatcher) { cachePort.isPlaybackCacheWritable() && port.context().isOnUnmeteredNetwork() }
    }

    private suspend fun playerAllowsPrefetch(cacheKey: String): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!port.isPlayerInitialized() || demand.shouldYieldPrefetch(cacheKey)) return@withContext false
        val player = port.player()
        if (nextServerCacheKey(player.shuffleModeEnabled) != cacheKey) return@withContext false
        canPrefetchWithPlayerState(player)
    }

    /** 随机播放已物理重排队列，下一首同样按队列顺序取；单曲循环和随机回绕时没有确定的下一首 */
    private fun nextServerCacheKey(shuffleEnabled: Boolean): String? {
        val playlist = port.currentPlaylist()
        return PlayerQueueNavigationOwner.prefetchNextIndex(
            queueSize = playlist.size,
            currentIndex = port.currentIndex(),
            repeatMode = port.repeatMode(),
            shuffleEnabled = shuffleEnabled,
            skips = queueSkipsIn(playlist)
        )?.let(playlist::getOrNull)?.let(ServerSongRef::from)?.cacheKey
    }

    private fun canPrefetchWithPlayerState(player: ExoPlayer): Boolean {
        val unmetered = port.context().isOnUnmeteredNetwork()
        return canPrefetchServerMedia(cachePort.cache() != null, unmetered,
            player.isPlaying, player.playbackState == Player.STATE_READY, player.totalBufferedDuration,
            remainingDurationMs(player))
    }

    private fun remainingDurationMs(player: ExoPlayer): Long =
        if (player.duration > 0L) (player.duration - player.currentPosition).coerceAtLeast(0L) else -1L

    /** 走播放缓存写入，取消、让路或超时都会关闭 worker */
    private suspend fun prefetchServerIntoPlayerCache(url: String, cacheKey: String, targetBytes: Long,
                                                      configurationValid: () -> Boolean): Long {
        // 投机读取只用当前可写的空间，不为它回收其他缓存。看磁盘可能要等，网络放在它后面看
        if (StatFs(port.context().cacheDir.absolutePath).availableBytes < targetBytes + 1024 * 1024L) return 0L
        if (!canStartServerPrefetch(cacheKey)) return 0L
        val mediaCache = cachePort.cache() ?: return 0L
        return readIntoPlayerCache(mediaCache, url, cacheKey, targetBytes, configurationValid)
    }

    private suspend fun readIntoPlayerCache(mediaCache: Cache, url: String, cacheKey: String, targetBytes: Long,
                                            configurationValid: () -> Boolean): Long {
        val calls = PrefetchCallFactory(PlayerDependencies.repositories.sharedOkHttpClient)
        val upstream = cachePort.upstreamFactory()?.forServerPrefetch(calls) ?: return 0L
        val source = CacheDataSource.Factory().setCache(mediaCache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheReadDataSourceFactory(
                CacheReadTrafficDataSource.Factory(PlayerDependencies.repositories.trafficStatsRepo)
            )
            .setCacheWriteDataSinkFactory(
                SpaceAwareCacheDataSink.Factory(CacheDataSink.Factory().setCache(mediaCache)) {
                    cachePort.canWriteCache()
                }
            )
            // 不等待播放或其他写入者持有的缓存锁
            .setFlags(0)
            .createDataSource()
        val spec = DataSpec.Builder().setUri(url.toUri()).setKey(cacheKey).setPosition(0L).setLength(targetBytes).build()
        try {
            return coroutineScope {
                val owner = currentCoroutineContext().job
                val monitor = launch {
                    while (isActive) {
                        delay(100L)
                        if (!configurationValid() || !canStartServerPrefetch(cacheKey)) {
                            owner.cancel(CancellationException("Server prefetch yielded to playback or network policy"))
                        }
                    }
                }
                try {
                    withTimeout(10_000L) {
                        readServerPrefetch(source, spec, targetBytes, calls) {
                            !demand.shouldYieldPrefetch(cacheKey)
                        }
                    }
                } finally { monitor.cancel() }
            }
        } finally {
            calls.cancel()
            upstream.close()
        }
    }
}

/** 现在能不能多用流量；没有联网或者查不到时也算不能 */
internal fun Context.isOnUnmeteredNetwork(): Boolean {
    val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    return runCatching { connectivity?.activeNetwork != null && !connectivity.isActiveNetworkMetered }.getOrDefault(false)
}

/** 走的是不是移动网络，不管按不按流量计费；开着 VPN 时看它底下的网络 */
/** 不按流量计费，也不是移动网络：有的运营商把移动网络标成不计费 */
internal fun Context.isOnFreeNetwork(): Boolean = isOnUnmeteredNetwork() && !isOnMobileData()

internal fun Context.isOnMobileData(): Boolean {
    val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    return runCatching {
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }.getOrDefault(false)
}

/** 预取 worker 独占数据源关闭和线程中断，取消同时传递到本次 HTTP 调用 */
internal suspend fun readServerPrefetch(
    source: androidx.media3.datasource.DataSource,
    spec: DataSpec,
    targetBytes: Long,
    calls: PrefetchCallFactory,
    shouldContinue: () -> Boolean = { true }
): Long = coroutineScope {
    suspendCancellableCoroutine { continuation ->
        val worker = launch(Dispatchers.IO) {
            try {
                val bytes = runInterruptible {
                    var total = 0L
                    ensureActive()
                    if (shouldContinue()) {
                        source.open(spec)
                        val buffer = ByteArray(64 * 1024)
                        while (total < targetBytes && shouldContinue()) {
                            ensureActive()
                            val read = source.read(buffer, 0, minOf(buffer.size.toLong(), targetBytes - total).toInt())
                            if (read == C.RESULT_END_OF_INPUT || read < 0) break
                            total += read
                        }
                    }
                    total
                }
                continuation.resume(bytes)
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            } finally { runCatching { source.close() } }
        }
        continuation.invokeOnCancellation {
            calls.cancel()
            worker.cancel()
        }
    }
}
