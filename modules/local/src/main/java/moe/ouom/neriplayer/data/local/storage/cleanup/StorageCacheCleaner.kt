package moe.ouom.neriplayer.data.local.storage.cleanup

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.model.storage.ExtraCacheClearResult
import moe.ouom.neriplayer.data.model.storage.FileStats
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import moe.ouom.neriplayer.data.model.storage.StorageCacheKind
import moe.ouom.neriplayer.data.local.storage.policy.storageScanOrDefault
import moe.ouom.neriplayer.data.local.storage.source.StorageCacheFileAccess
import moe.ouom.neriplayer.data.local.storage.source.LocalImportCacheAccess
import moe.ouom.neriplayer.data.local.storage.source.StorageLocations
import moe.ouom.neriplayer.data.local.storage.source.StoragePlatformCacheAccess
import moe.ouom.neriplayer.data.local.storage.source.storagePlatformCaches

class StorageCacheCleaner(
    private val locations: StorageLocations,
    private val files: StorageCacheFileAccess,
    private val platforms: StoragePlatformCacheAccess,
    private val localImport: LocalImportCacheAccess? = null
) {
    suspend fun clear(options: StorageCacheClearOptions): ExtraCacheClearResult {
        val selected = selectedExtraCaches(options)
        val fileResult = selected.fold(emptyResult()) { total, kind -> total + clearFiles(kind) }
        val selectedPlatforms = selected.mapNotNull(storagePlatformCaches::get)
        return fileResult + clearPlatforms(selectedPlatforms)
    }

    private suspend fun clearFiles(kind: StorageCacheKind): ExtraCacheClearResult {
        if (kind == StorageCacheKind.LocalImport) return storageScanOrDefault(emptyResult(success = false)) {
            localImport?.clear() ?: emptyResult(success = false)
        }
        // 下载暂存包含活动任务和待恢复凭据，普通缓存清理不能判定其所有权
        if (kind == StorageCacheKind.DownloadStaging) return emptyResult(success = false)
        // 清崩溃日志会把它的两个目录一起清掉，要先全部量完，否则后一个量到的已经是空的
        val measured = locations.cacheFiles.getValue(kind).map { it to measure(it) }
        return measured.fold(emptyResult()) { total, (file, before) -> total + clearFile(file, kind, before) }
    }

    private suspend fun measure(file: File): FileStats? {
        currentCoroutineContext().ensureActive()
        return storageScanOrDefault<FileStats?>(null) { files.stats(file) }
    }

    private suspend fun clearFile(file: File, kind: StorageCacheKind, before: FileStats?): ExtraCacheClearResult {
        if (before == null) return emptyResult(success = false)
        if (before == FileStats.Empty) return emptyResult()
        currentCoroutineContext().ensureActive()
        val deleted = storageScanOrDefault(false) { files.clear(file, kind) }
        val after = measure(file) ?: return emptyResult(success = false)
        return ExtraCacheClearResult(
            success = deleted && after == FileStats.Empty,
            freedBytes = (before.sizeBytes - after.sizeBytes).coerceAtLeast(0),
            roomBytesMadeReusable = 0,
            deletedFiles = (before.fileCount - after.fileCount).coerceAtLeast(0)
        )
    }

    private suspend fun clearPlatforms(selected: List<String>): ExtraCacheClearResult {
        if (selected.isEmpty()) return emptyResult()
        val before = storageScanOrDefault(0L) { platforms.allocatedBytes(selected) }
        return storageScanOrDefault(emptyResult(success = false)) {
            platforms.clear(selected)
            ExtraCacheClearResult(true, 0, before, 0)
        }
    }

    private fun emptyResult(success: Boolean = true) = ExtraCacheClearResult(success, 0, 0, 0)

    private operator fun ExtraCacheClearResult.plus(other: ExtraCacheClearResult) = ExtraCacheClearResult(
        success = success && other.success,
        freedBytes = freedBytes + other.freedBytes,
        roomBytesMadeReusable = roomBytesMadeReusable + other.roomBytesMadeReusable,
        deletedFiles = deletedFiles + other.deletedFiles
    )
}

private fun selectedExtraCaches(options: StorageCacheClearOptions): List<StorageCacheKind> = listOf(
    StorageCacheKind.DownloadStaging to options.downloadStaging,
    StorageCacheKind.SharedMedia to options.sharedMedia,
    StorageCacheKind.Lyrics to options.lyricsCache,
    StorageCacheKind.LogFiles to options.logFiles,
    StorageCacheKind.CrashLogs to options.crashLogs,
    StorageCacheKind.LocalImport to options.localImportCache,
    StorageCacheKind.NeteasePlaylist to options.neteasePlaylistCache,
    StorageCacheKind.BiliFavorite to options.biliFavoriteCache,
    StorageCacheKind.BiliArchive to options.biliArchiveCache,
    StorageCacheKind.YouTubePlaylist to options.youtubePlaylistCache,
    StorageCacheKind.ServerBrowse to options.serverBrowseCache,
    StorageCacheKind.Other to options.otherCache
).filter { it.second }.map { it.first }
