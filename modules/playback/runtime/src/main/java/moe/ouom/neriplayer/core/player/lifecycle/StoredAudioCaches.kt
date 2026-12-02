@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy

private fun storedAudioDirectories(storage: PlaybackMediaCacheStorage): List<File> {
    val root = storage.retainedLegacyRoot
    val archived = if (Files.isSymbolicLink(root.toPath())) listOf(root) else {
        root.listFiles()?.filter(File::isDirectory) ?: listOf(root).filter(File::exists)
    }
    return (listOf(storage.primaryDirectory, storage.legacyDirectory, storage.recoveryDirectory) + archived)
        .distinctBy { it.absolutePath }
}

internal fun prepareStoredMediaCacheIdentities(storage: PlaybackMediaCacheStorage) {
    storedAudioDirectories(storage).filter(File::exists).forEach { directory ->
        runCatching { restoreMediaCacheIdentity(directory) }.onFailure { error ->
            NPLogger.w("NERI-PlayerCache", "stored audio identity could not be restored; original data preserved", error)
        }
    }
}

/**
 * 初始化线程只登记 owner；目录迁移、索引校验和 SimpleCache 打开在 [warmupScope] 预热，
 * 预热完成前播放数据源的 open 会在 loader 线程上等同一把锁
 */
internal fun PlayerManager.installPlaybackMediaCacheOwner(
    storage: PlaybackMediaCacheStorage,
    databaseProvider: DatabaseProvider,
    maxCacheSize: Long?,
    warmupScope: CoroutineScope
): PlaybackMediaCacheOwner {
    lateinit var owner: PlaybackMediaCacheOwner
    owner = PlaybackMediaCacheOwner(
        lazy {
            prepareStoredMediaCacheIdentities(storage)
            storage.prepare().activeDirectory
        },
        databaseProvider,
        maxCacheSize,
        recoveryDirectory = storage.recoveryDirectory,
        onCacheOpened = { opened ->
            synchronized(mediaCachePublicationLock) {
                if (playbackMediaCacheOwner === owner) {
                    cache = opened
                    migrateRetainedPlaybackCaches(owner, storage)
                }
            }
        },
        // 偏好快照缺失时缓存先以只读打开，旧缓存的导入要等真实上限到达后再做
        onCacheWritable = { opened ->
            synchronized(mediaCachePublicationLock) {
                if (playbackMediaCacheOwner === owner && cache === opened) {
                    migrateRetainedPlaybackCaches(owner, storage)
                }
            }
        }
    )
    playbackMediaCacheOwner = owner
    warmupScope.launch { owner.acquireCache() }
    return owner
}

/**
 * 预热回调持有 owner 锁时发布缓存，释放方在主线程摘除；两边都经过这把锁，
 * 回调不会在摘除之后把已关闭的实例写回全局引用
 */
private val mediaCachePublicationLock = Any()

internal fun PlayerManager.detachPlaybackMediaCache(): Pair<PlaybackMediaCacheOwner?, Cache?> =
    synchronized(mediaCachePublicationLock) {
        val detached = playbackMediaCacheOwner to cache
        playbackMediaCacheOwner = null
        cache = null
        detached
    }

/**
 * 依赖缓存内容的路径先等预热结束，避免把“尚未打开”误判成“没有缓存”；
 * 一律经过 owner 锁，发布缓存与登记旧库导入在回调里同时完成后才读
 */
internal suspend fun PlayerManager.awaitPlaybackMediaCache(): Cache? {
    val owner = playbackMediaCacheOwner ?: return cache
    return withContext(Dispatchers.IO) {
        owner.acquireCache()
        cache
    }
}

internal suspend fun withStoredAudioCaches(
    context: Context,
    active: Cache?,
    activeDirectory: File?,
    operation: suspend (Cache) -> Unit
): Boolean {
    var complete = true
    active?.let { operation(it) }
    val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
    val provider = StandaloneDatabaseProvider(context)
    try {
        for (directory in storedAudioDirectories(storage)) {
            currentCoroutineContext().ensureActive()
            if (directory.absolutePath == activeDirectory?.absolutePath || !directory.exists()) continue
            var cache: SimpleCache? = null
            try {
                restoreMediaCacheIdentity(directory)
                verifyMediaCacheIndex(directory, provider)
                cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
                cache.checkInitialization()
                persistMediaCacheIdentity(directory, cache.uid)
                operation(cache)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                complete = false
                NPLogger.w("NERI-PlayerCache", "stored audio is temporarily unavailable; data preserved", error)
            } finally {
                cache?.release()
            }
        }
    } finally {
        provider.close()
    }
    return complete
}

internal fun PlayerManager.migrateRetainedPlaybackCaches(
    owner: PlaybackMediaCacheOwner,
    storage: PlaybackMediaCacheStorage
) {
    val primary = cache ?: return
    if (!owner.canWriteCache) return
    val activeDirectory = owner.activeDirectory ?: return
    if (storedAudioDirectories(storage).none { it != activeDirectory && it.exists() }) return
    mediaCacheMigrationJob?.cancel()
    mediaCacheMigrationJob = ioScope.launch {
        withStoredAudioCaches(application, primary, activeDirectory) { legacy ->
            if (legacy !== primary) {
                val result = migrateRetainedMediaCacheResources(primary, legacy, canImportResource = { length ->
                    val limit = owner.maxCacheSize
                    limit == CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES || (limit > 0L && length <= limit)
                }) {
                    isActive && owner.canWriteCache && playbackMediaCacheOwner === owner && cache === primary
                }
                NPLogger.d("NERI-PlayerCache", "retained audio import: resources=${result.copiedResources}, bytes=${result.copiedBytes}, deferred=${result.skippedResources + result.failedResources}")
            }
        }
    }
}
