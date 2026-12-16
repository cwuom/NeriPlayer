package moe.ouom.neriplayer.data.local.storage.host

import moe.ouom.neriplayer.data.local.storage.mapping.toManagedDownloadLibraryUsage
import moe.ouom.neriplayer.data.local.storage.mapping.toStorageUsageStats
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess

import moe.ouom.neriplayer.data.model.storage.FileStats
import moe.ouom.neriplayer.data.model.storage.ManagedDownloadLibraryUsage
import moe.ouom.neriplayer.data.model.storage.StorageCacheKind
import moe.ouom.neriplayer.data.local.storage.scan.measuredStatsOf
import moe.ouom.neriplayer.data.local.storage.source.StorageCacheFileAccess
import moe.ouom.neriplayer.data.local.storage.source.StorageLocations
import moe.ouom.neriplayer.data.local.storage.source.StoragePlatformCacheAccess
import moe.ouom.neriplayer.data.local.storage.source.StorageUsageSource
import moe.ouom.neriplayer.data.local.storage.source.storagePlatformCaches

import android.content.Context
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.DownloadIndexRoomStore
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore

private const val TAG = "StorageUsage"

internal fun storageLocations(context: Context): StorageLocations {
    val databaseFile = context.getDatabasePath(NeriUserDataDatabase.DATABASE_NAME)
    return StorageLocations(
        filesDir = context.filesDir,
        cacheDir = context.cacheDir,
        diagnosticsDir = context.getExternalFilesDir(null) ?: context.filesDir,
        databaseFiles = listOf(databaseFile, File(databaseFile.path + "-wal"), File(databaseFile.path + "-shm")),
        downloadMetadataFiles = listOf(
            "managed_download_snapshot_v1.json", LocalMediaHostAccess.downloads.snapshotCacheFileName,
            "pending_download_queue_v1.json", "cancelled_download_keys_v1.json",
            "downloaded_song_catalog_v3.json", "downloaded_song_catalog_v4.json"
        ).map { File(context.filesDir, it) }
    )
}

internal class AndroidStorageUsageSource(private val context: Context) : StorageUsageSource {
    // 扫描层会把失败换成空结果，原因只能在这里留下
    override suspend fun downloadLibraryUsage(): ManagedDownloadLibraryUsage = runCatching {
        LocalMediaHostAccess.downloads.buildDownloadLibrarySnapshot(context, forceRefresh = true)
            .toManagedDownloadLibraryUsage()
    }.logFailure(TAG) { "Download library usage unavailable, showing it as empty" }.getOrThrow()

    override suspend fun platformCacheStats() = runCatching {
        PlatformPlaylistCacheRoomStore(NeriUserDataDatabase.getInstance(context))
            .storageStats(storagePlatformCaches.values.toList())
            .mapValues { (_, stats) -> stats.toStorageUsageStats() }
    }.logFailure(TAG) { "Platform cache usage unavailable, showing it as empty" }.getOrThrow()

    override suspend fun downloadIndexStats() = runCatching {
        DownloadIndexRoomStore(NeriUserDataDatabase.getInstance(context)).storageStats()
            .toStorageUsageStats()
    }.logFailure(TAG) { "Download index usage unavailable, showing it as empty" }.getOrThrow()
}

internal class AndroidStoragePlatformCaches(private val context: Context) : StoragePlatformCacheAccess {
    private val store by lazy { PlatformPlaylistCacheRoomStore(NeriUserDataDatabase.getInstance(context)) }

    override suspend fun allocatedBytes(platforms: List<String>): Long =
        store.storageStats(platforms).values.sumOf { it.allocatedPageBytes }

    override suspend fun clear(platforms: List<String>) = runCatching { store.clearSelected(platforms) }
        .logFailure(TAG) { "Failed to clear platform caches: $platforms" }.getOrThrow()
}

class AndroidStorageCacheFiles(private val context: Context) : StorageCacheFileAccess {
    override fun stats(file: File): FileStats = measuredStatsOf(file)

    override suspend fun clear(file: File, kind: StorageCacheKind): Boolean {
        currentCoroutineContext().ensureActive()
        return when (kind) {
            StorageCacheKind.DownloadStaging -> false
            StorageCacheKind.LogFiles -> NPLogger.clearLogFiles(context)
            StorageCacheKind.CrashLogs -> LocalMediaHostAccess.crashLogs.clear(context)
            else -> clearDirectory(file)
        }
    }

    private suspend fun clearDirectory(file: File): Boolean = try {
        if (Files.isSymbolicLink(file.toPath())) false
        else {
            val deleted = deleteCacheEntry(file)
            currentCoroutineContext().ensureActive()
            if (deleted) file.mkdirs()
            deleted
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "Failed to clear cache directory ${file.name}", error)
        false
    }
}

private suspend fun deleteCacheEntry(file: File): Boolean {
    currentCoroutineContext().ensureActive()
    if (Files.isSymbolicLink(file.toPath())) return file.delete()
    if (!file.isDirectory) return if (file.isFile) file.delete() else !file.exists()
    val children = file.listFiles() ?: return false
    for (child in children) deleteCacheEntry(child)
    currentCoroutineContext().ensureActive()
    // 任一子项仍存在时目录删除会失败，同时继续尝试清理其它子项
    return file.delete()
}
