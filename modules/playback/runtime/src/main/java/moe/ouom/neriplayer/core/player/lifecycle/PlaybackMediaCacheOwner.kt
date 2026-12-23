@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.os.SystemClock
import android.os.StatFs
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.core.player.engine.datasource.SpaceAwareCacheDataSink
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackCacheKeyFactory

/**
 * [directory] 留到首次打开缓存的线程再解析，避免目录迁移落在初始化线程；
 * [initialMaxCacheSize] 为 null 表示上限未知，按默认值淘汰会误删“无限缓存”用户的数据，所以先只读不淘汰
 */
internal class PlaybackMediaCacheOwner(
    private val directory: Lazy<File>,
    private val databaseProvider: DatabaseProvider,
    initialMaxCacheSize: Long?,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val recoveryDirectory: File? = null,
    private val onCacheOpened: (Cache) -> Unit = {},
    /** 已打开的缓存在上限从未知变为已知时调用，打开时因只读跳过的工作在这里补做 */
    private val onCacheWritable: (Cache) -> Unit = {},
    private val availableCacheBytes: (File) -> Long = { active ->
        active.parentFile?.let { StatFs(it.absolutePath).availableBytes } ?: 0L
    }
) : AutoCloseable {
    /** 打开缓存要迁移目录、扫描索引，可能在 IO 上持锁数秒；释放方不能在主线程无限等它 */
    private val lock = ReentrantLock()
    private var mediaCache: SimpleCache? = null
    private var evictor: LivePlaybackCacheEvictor? = null
    private var cacheAwareKeys: CacheKeyFactory = PlaybackCacheKeyFactory
    private var lastFailureAt: Long? = null
    @Volatile
    private var closed = false
    private var released = false

    @Volatile
    var activeDirectory: File? = null
        private set

    @Volatile
    var maxCacheSize: Long = initialMaxCacheSize?.let(CacheSizePolicy::normalizeCacheSizeBytes)
        ?: CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES
        private set

    @Volatile
    private var maxCacheSizeKnown = initialMaxCacheSize != null

    val canWriteCache: Boolean
        get() = maxCacheSizeKnown && maxCacheSize != 0L && runCatching {
            activeDirectory?.let { availableCacheBytes(it) >= USER_DATA_RESERVE_BYTES } == true
        }.getOrDefault(false)

    fun acquireCache(): Cache? = lock.withLock {
        if (closed) return@withLock null
        mediaCache?.let { return@withLock it }
        if (maxCacheSize == 0L) return@withLock null
        val previousFailure = lastFailureAt
        if (previousFailure != null && nowMs() - previousFailure < RETRY_DELAY_MS) return@withLock null
        // 调用方都在 IO 或 loader 线程：先等同进程旧 owner 的后台释放，再准备和打开同一目录
        val handoffComplete = awaitDeferredReleases()
        if (closed) return@withLock null
        val primary = try {
            directory.value
        } catch (error: Exception) {
            failed(error, "media cache storage is not ready; a later request will retry")
            return@withLock null
        }
        try {
            open(primary)
        } catch (error: Exception) {
            if (SimpleCache.isCacheFolderLocked(primary)) {
                if (handoffComplete) {
                    failed(error, "media cache is locked; retaining data and retrying on a later request")
                } else {
                    // 内部交接还没完成，不算失败、不进退避：下一次请求直接重试
                    NPLogger.w("NERI-PlayerCache", "previous media cache owner is still releasing; retrying on the next request", error)
                }
                return@withLock null
            }
            NPLogger.w("NERI-PlayerCache", "media cache unavailable; preserving it and opening the recovery store", error)
            try {
                open(recoveryDirectory ?: File(primary.parentFile, "${primary.name}_recovery"))
            } catch (recoveryError: Exception) {
                failed(recoveryError, "media cache recovery is temporarily unavailable; a later request will retry")
                null
            }
        }
    }

    fun updateMaxCacheSize(bytes: Long) = lock.withLock {
        val limitWasUnknown = !maxCacheSizeKnown
        maxCacheSize = CacheSizePolicy.normalizeCacheSizeBytes(bytes)
        maxCacheSizeKnown = true
        mediaCache?.let { evictor?.updateLimit(it, maxCacheSize) }
        if (limitWasUnknown && maxCacheSize != 0L) mediaCache?.let(onCacheWritable)
        // 启用缓存后应立即允许重试，不延续禁用前的错误退避
        lastFailureAt = null
        if (mediaCache == null && maxCacheSize != 0L && !closed) acquireCache()
    }

    /**
     * 缓存设为 0 后已有音频都要留着，所以核对容量和删除要连在一起做，中途不能改容量
     *
     * 打开缓存或缩容会持锁较久，这时不等，返回 false 留给下一次
     */
    fun removeWhileEnabled(cache: Cache, key: String): Boolean {
        if (!lock.tryLock()) return false
        return try {
            val removable = mediaCache === cache && maxCacheSizeKnown && maxCacheSize != 0L
            if (removable) cache.removeResource(key)
            removable
        } finally {
            lock.unlock()
        }
    }

    fun createDataSourceFactory(
        upstream: DataSource.Factory,
        cacheRead: DataSource.Factory,
        cacheKeys: CacheKeyFactory = CacheKeyFactory.DEFAULT
    ): DataSource.Factory = DataSource.Factory {
        ReopeningPlaybackDataSource { dataSpec ->
            val offline = dataSpec.uri.scheme == "http" && dataSpec.uri.host == "offline.cache"
            val cache = if (maxCacheSize == 0L && !offline) null else acquireCache()
            if (cache == null && offline) throw IOException("offline audio cache is unavailable")
            if (cache == null) upstream.createDataSource() else {
                val factory = CacheDataSource.Factory()
                    .setCache(cache)
                    .setCacheKeyFactory(if (cacheKeys === PlaybackCacheKeyFactory) cacheAwareKeys else cacheKeys)
                    .setCacheReadDataSourceFactory(cacheRead)
                    .setCacheWriteDataSinkFactory(
                        SpaceAwareCacheDataSink.Factory(CacheDataSink.Factory().setCache(cache)) { canWriteCache }
                    )
                    .setUpstreamDataSourceFactory(upstream)
                    .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                if (offline) {
                    // 已解析的离线地址只能读缓存，开关切换不能把占位域名交给网络
                    factory.setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)
                }
                factory.createDataSource()
            }
        }
    }

    override fun close() {
        if (closed) return
        // 先标记关闭：正在打开的线程结束后不会再发布缓存，新请求也直接拿不到
        closed = true
        if (lock.tryLock(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)) {
            try {
                releaseLocked()
            } finally {
                lock.unlock()
            }
            return
        }
        // 打开还在进行：交给后台线程排在它后面释放，调用方（通常是主线程的 onDestroy）不再等
        NPLogger.w("NERI-PlayerCache", "media cache is still opening; releasing it after the open finishes")
        val handoff = CountDownLatch(1)
        deferredReleases += handoff
        Thread({
            try {
                lock.withLock { releaseLocked() }
            } finally {
                deferredReleases -= handoff
                handoff.countDown()
            }
        }, "NeriMediaCacheRelease").apply { isDaemon = true }.start()
    }

    /** 返回 false 表示等待超时或被中断，旧 owner 可能仍占着目录 */
    private fun awaitDeferredReleases(): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HANDOFF_WAIT_MS)
        return try {
            deferredReleases.all { pending -> pending.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun releaseLocked() {
        val cache = mediaCache
        mediaCache = null
        evictor = null
        cacheAwareKeys = PlaybackCacheKeyFactory
        if (released) return
        released = true
        try {
            cache?.release()
        } finally {
            (databaseProvider as? StandaloneDatabaseProvider)?.close()
        }
    }

    private fun open(path: File): SimpleCache {
        restoreMediaCacheIdentity(path)
        verifyMediaCacheIndex(path, databaseProvider)
        val nextEvictor = LivePlaybackCacheEvictor(maxCacheSize)
        val opened = SimpleCache(path, nextEvictor, databaseProvider)
        try {
            opened.checkInitialization()
        } catch (error: Exception) {
            opened.release()
            throw error
        }
        persistMediaCacheIdentity(path, opened.uid)
        evictor = nextEvictor
        cacheAwareKeys = PlaybackCacheKeyFactory.withLegacyAliases(opened)
        mediaCache = opened
        activeDirectory = path
        lastFailureAt = null
        onCacheOpened(opened)
        NPLogger.d("NERI-PlayerCache", "persistent media cache ready: store=${path.name}, limit=$maxCacheSize, bytes=${opened.cacheSpace}")
        return opened
    }

    private fun failed(error: Exception, message: String) {
        lastFailureAt = nowMs()
        NPLogger.w("NERI-PlayerCache", message, error)
    }

    private companion object {
        /** 后台释放尚未完成的旧 owner；进程内只有一个播放缓存目录，替换的 owner 打开前等它们全部结束 */
        val deferredReleases: MutableSet<CountDownLatch> = ConcurrentHashMap.newKeySet()

        /** 正常释放只需要几毫秒；超过这个时间说明打开还在扫描索引 */
        const val CLOSE_WAIT_MS = 200L
        /** 旧 owner 的打开最多扫描几秒索引；超时后本次不用缓存，也不进入失败退避 */
        const val HANDOFF_WAIT_MS = 5_000L
        const val RETRY_DELAY_MS = 10_000L
        const val USER_DATA_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}
