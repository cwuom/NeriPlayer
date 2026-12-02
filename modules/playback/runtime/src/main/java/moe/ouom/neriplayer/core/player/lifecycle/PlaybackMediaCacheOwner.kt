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
    private val lock = Any()
    private var mediaCache: SimpleCache? = null
    private var evictor: LivePlaybackCacheEvictor? = null
    private var cacheAwareKeys: CacheKeyFactory = PlaybackCacheKeyFactory
    private var lastFailureAt: Long? = null
    private var closed = false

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

    fun acquireCache(): Cache? = synchronized(lock) {
        if (closed) return@synchronized null
        mediaCache?.let { return@synchronized it }
        if (maxCacheSize == 0L) return@synchronized null
        val previousFailure = lastFailureAt
        if (previousFailure != null && nowMs() - previousFailure < RETRY_DELAY_MS) return@synchronized null
        val primary = try {
            directory.value
        } catch (error: Exception) {
            failed(error, "media cache storage is not ready; a later request will retry")
            return@synchronized null
        }
        try {
            open(primary)
        } catch (error: Exception) {
            if (SimpleCache.isCacheFolderLocked(primary)) {
                failed(error, "media cache is locked; retaining data and retrying on a later request")
                return@synchronized null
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

    fun updateMaxCacheSize(bytes: Long) = synchronized(lock) {
        val limitWasUnknown = !maxCacheSizeKnown
        maxCacheSize = CacheSizePolicy.normalizeCacheSizeBytes(bytes)
        maxCacheSizeKnown = true
        mediaCache?.let { evictor?.updateLimit(it, maxCacheSize) }
        if (limitWasUnknown && maxCacheSize != 0L) mediaCache?.let(onCacheWritable)
        // 启用缓存后应立即允许重试，不延续禁用前的错误退避
        lastFailureAt = null
        if (mediaCache == null && maxCacheSize != 0L && !closed) acquireCache()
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
        val cache = synchronized(lock) {
            if (closed) return
            closed = true
            mediaCache.also {
                mediaCache = null
                evictor = null
                cacheAwareKeys = PlaybackCacheKeyFactory
            }
        }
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
        const val RETRY_DELAY_MS = 10_000L
        const val USER_DATA_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}
