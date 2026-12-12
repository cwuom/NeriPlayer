package moe.ouom.neriplayer.core.download.storage.recovery

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.download.storage.queue.DownloadRecoveryRoomStore
import moe.ouom.neriplayer.core.download.storage.working.ManagedDownloadWorkingStore
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import java.io.File
import java.util.UUID
import moe.ouom.neriplayer.core.download.PendingDownloadQueueEntry
import moe.ouom.neriplayer.core.download.PendingResumableDownload
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.WorkingResumeFingerprint

internal object ManagedDownloadRecoveryFiles {
    private const val TAG = "ManagedDownloadStorage"

    /** [stagingDir] 会被启动清理与下载恢复各自调用，旧断点迁移必须全局串行 */
    private val stagingMigrationLock = Any()

    /** 复制回退使用的临时副本后缀；进程被杀时只能靠下一次迁移把它扫掉 */
    private const val MIGRATION_TEMPORARY_SUFFIX = ".migrating"

    /** 超过这个时长仍未完成的临时副本视为残留，避免误删其他进程正在复制的副本 */
    private const val STALE_MIGRATION_TEMPORARY_MS = 60L * 60L * 1000L

    fun buildWorkingFileName(
        songKey: String,
        fileName: String,
        operationId: String? = null
    ): String {
        return ManagedDownloadWorkingStore.buildWorkingFileName(songKey, fileName, operationId)
    }

    fun buildWorkingSongKeyHash(songKey: String): String {
        return ManagedDownloadWorkingStore.buildWorkingSongKeyHash(songKey)
    }

    fun createWorkingFile(
        context: Context,
        songKey: String,
        fileName: String,
        operationId: String? = null
    ): File {
        return ManagedDownloadWorkingStore.createWorkingFile(
            context.filesDir,
            songKey,
            fileName,
            operationId
        )
    }

    fun createSidecarStagingFile(
        context: Context,
        songKey: String,
        suffix: String,
        operationId: String? = null
    ): File {
        val directory = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { operation ->
                val safeId = operation.replace(Regex("[^A-Za-z0-9._-]"), "_")
                File(stagingDir(context), safeId)
            }
            ?: stagingDir(context)
        if (!directory.exists()) {
            directory.mkdirs()
        }
        val safeSuffix = suffix
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(24)
            .ifBlank { "artifact" }
        return File(
            directory,
            "npdl_sidecar_${buildWorkingSongKeyHash(songKey)}_" +
                "${UUID.randomUUID()}.$safeSuffix"
        )
    }

    fun buildWorkingHlsCheckpointFile(workingFile: File): File {
        return ManagedDownloadWorkingStore.buildWorkingHlsCheckpointFile(workingFile)
    }

    fun buildWorkingResumeMetadataFile(workingFile: File): File {
        return ManagedDownloadWorkingStore.buildWorkingResumeMetadataFile(workingFile)
    }

    fun shouldPreserveWorkingFileForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return ManagedDownloadWorkingStore.shouldPreserveWorkingFileForResume(entry, nowMs)
    }

    fun shouldPreserveWorkingCheckpointForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return ManagedDownloadWorkingStore.shouldPreserveWorkingCheckpointForResume(entry, nowMs)
    }

    fun shouldPreserveWorkingResumeMetadataForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return ManagedDownloadWorkingStore.shouldPreserveWorkingResumeMetadataForResume(entry, nowMs)
    }

    fun saveWorkingResumeMetadata(
        workingFile: File,
        song: SongItem,
        operationId: String? = null
    ): Boolean {
        return ManagedDownloadWorkingStore.saveWorkingResumeMetadata(workingFile, song, operationId)
    }

    fun readWorkingResumeFingerprint(workingFile: File): WorkingResumeFingerprint? {
        return ManagedDownloadWorkingStore.readWorkingResumeFingerprint(workingFile)
    }

    fun updateWorkingResumeFingerprint(
        workingFile: File,
        fingerprint: WorkingResumeFingerprint
    ): Boolean {
        return ManagedDownloadWorkingStore.updateWorkingResumeFingerprint(workingFile, fingerprint)
    }

    fun deleteWorkingResumeMetadata(workingFile: File?) {
        ManagedDownloadWorkingStore.deleteWorkingResumeMetadata(workingFile)
    }

    fun deleteWorkingDownloadArtifacts(workingFile: File?) {
        ManagedDownloadWorkingStore.deleteWorkingDownloadArtifacts(workingFile)
    }

    fun deletePendingWorkingDownloadArtifacts(
        context: Context,
        songKeys: Collection<String>
    ): Set<String> {
        return deletePendingWorkingDownloadArtifactsInDirectory(
            stagingDir = stagingDir(context),
            songKeys = songKeys
        )
    }

    fun deletePendingWorkingDownloadArtifactsInDirectory(
        stagingDir: File,
        songKeys: Collection<String>
    ): Set<String> {
        return ManagedDownloadWorkingStore.deletePendingWorkingDownloadArtifactsInDirectory(stagingDir, songKeys)
    }

    fun listPendingResumableDownloads(context: Context): List<PendingResumableDownload> {
        return listPendingResumableDownloadsInDirectory(stagingDir(context))
    }

    fun listPendingResumableDownloadsInDirectory(
        stagingDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): List<PendingResumableDownload> {
        return ManagedDownloadWorkingStore.listPendingResumableDownloadsInDirectory(stagingDir, nowMs)
    }

    fun cleanupStagingFiles(context: Context): StartupRecoveryResult {
        return cleanupStagingFilesInDirectory(stagingDir(context))
    }

    fun cleanupStagingFilesInDirectory(
        stagingDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): StartupRecoveryResult {
        return ManagedDownloadWorkingStore.cleanupStagingFilesInDirectory(stagingDir, nowMs)
    }

    fun upsertPendingDownloadQueue(
        context: Context,
        songs: List<SongItem>,
        userInitiated: Boolean = false,
        requiresWifiNetwork: Boolean = true,
        downloadAudioQuality: DownloadAudioQualitySelection? = null
    ): List<String> {
        return runBlocking(Dispatchers.IO) {
            roomStore(context).upsertPendingDownloadQueue(
                songs = songs,
                userInitiated = userInitiated,
                requiresWifiNetwork = requiresWifiNetwork,
                downloadAudioQuality = downloadAudioQuality
            )
        }
    }

    fun listPendingQueuedDownloads(context: Context): List<PendingDownloadQueueEntry> {
        return runBlocking(Dispatchers.IO) {
            roomStore(context).listPendingQueuedDownloads()
        }
    }

    fun countPendingQueuedDownloads(context: Context): Int {
        return runBlocking(Dispatchers.IO) {
            roomStore(context).countPendingQueuedDownloads()
        }
    }

    fun findQueuedOperationIdForSong(context: Context, songKey: String): String? {
        return runBlocking(Dispatchers.IO) {
            roomStore(context).findQueuedOperationIdForSong(songKey)
        }
    }

    fun removePendingDownloadQueueEntries(context: Context, songKeys: Collection<String>) {
        runBlocking(Dispatchers.IO) {
            roomStore(context).removePendingDownloadQueueEntries(songKeys)
        }
    }

    fun removePendingDownloadQueueOperationIds(
        context: Context,
        operationIds: Collection<String>
    ) {
        runBlocking(Dispatchers.IO) {
            roomStore(context).removePendingDownloadQueueOperationIds(operationIds)
        }
    }

    fun clearPendingDownloadQueue(context: Context) {
        runBlocking(Dispatchers.IO) {
            roomStore(context).clearPendingDownloadQueue()
        }
    }

    fun parseWorkingResumeMetadataSong(rawJson: String): SongItem? {
        return runCatching {
            ManagedDownloadStorageJsonCodec.workingResumeMetadataSongFromJson(rawJson)
        }.onFailure {
            NPLogger.w(TAG, "解析下载恢复元数据失败: ${it.message}")
        }.getOrNull()
    }

    private fun stagingDir(context: Context): File {
        val dir = File(context.filesDir, DOWNLOAD_STAGING_DIR_NAME)
        migrateLegacyStagingDir(context, dir)
        return dir
    }

    private fun migrateLegacyStagingDir(context: Context, targetDir: File) {
        val legacyDir = File(context.cacheDir, DOWNLOAD_STAGING_DIR_NAME)
        if (legacyDir.absolutePath == targetDir.absolutePath) {
            return
        }
        val result = migrateStagingDirectory(legacyDir, targetDir)
        if (result.failedCount > 0) {
            NPLogger.w(
                TAG,
                "迁移下载暂存目录未完成: moved=${result.movedCount}, " +
                    "skipped=${result.skippedCount}, failed=${result.failedCount}，" +
                    "旧目录保留在 ${legacyDir.absolutePath}"
            )
        } else if (result.movedCount > 0 || result.skippedCount > 0) {
            NPLogger.d(
                TAG,
                "迁移下载暂存目录完成: moved=${result.movedCount}, skipped=${result.skippedCount}"
            )
        }
    }

    /**
     * 把旧版本写在 cacheDir 的断点目录搬到 filesDir。
     *
     * renameTo 在目录被占用或跨卷时会失败，失败后必须退化为复制 + 长度校验，
     * 否则旧断点会静默滞留在 cacheDir（清理逻辑只扫 filesDir）并且没有被上报的机会。
     *
     * 整个迁移串行执行：启动时的存储清理和下载管理器恢复会各自调用 [stagingDir]，
     * 并发进入时两个调用者都可能通过 `target.exists()` 检查，随后互相踩踏。
     */
    internal fun migrateStagingDirectory(
        legacyDir: File,
        targetDir: File,
        renameTo: (File, File) -> Boolean = { source, target -> source.renameTo(target) },
        deleteSource: (File) -> Boolean = { source -> source.deleteRecursively() }
    ): LegacyStagingMigrationResult = synchronized(stagingMigrationLock) {
        migrateStagingDirectoryLocked(legacyDir, targetDir, renameTo, deleteSource)
    }

    private fun migrateStagingDirectoryLocked(
        legacyDir: File,
        targetDir: File,
        renameTo: (File, File) -> Boolean,
        deleteSource: (File) -> Boolean
    ): LegacyStagingMigrationResult {
        // 进程在复制回退期间被杀时，清理分支不会执行，临时副本会一直留在暂存目录里；
        // 新一轮迁移在锁内先扫掉这些残留，否则它们会永久占着空间
        sweepAbandonedMigrationTemporaries(targetDir)
        val legacyEntries = legacyDir.listFiles().orEmpty()
        if (legacyEntries.isEmpty()) {
            return LegacyStagingMigrationResult()
        }
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            NPLogger.w(TAG, "创建下载暂存目录失败，跳过旧断点迁移: ${targetDir.absolutePath}")
            return LegacyStagingMigrationResult(failedCount = legacyEntries.size)
        }

        var movedCount = 0
        var skippedCount = 0
        var failedCount = 0
        legacyEntries.forEach { entry ->
            val target = File(targetDir, entry.name)
            if (target.exists()) {
                skippedCount++
                return@forEach
            }
            when (moveStagingEntry(entry, target, renameTo, deleteSource)) {
                StagingMoveOutcome.MOVED -> movedCount++
                StagingMoveOutcome.SKIPPED -> skippedCount++
                StagingMoveOutcome.FAILED -> failedCount++
            }
        }
        if (failedCount == 0) {
            // 只有目录已经空了才会成功，跳过项仍然留在旧目录里，不会被静默删除
            runCatching { legacyDir.delete() }
        }
        return LegacyStagingMigrationResult(
            movedCount = movedCount,
            skippedCount = skippedCount,
            failedCount = failedCount
        )
    }

    /**
     * 复制回退先写到唯一的临时路径，校验通过后再改名成正式目标。
     *
     * 直接复制到 target 有两个问题：进程在复制过程中被杀会留下不完整目录，下一次迁移又因
     * `target.exists()` 整目录跳过，旧断点再也补不回来；失败清理时若删的是共享的 target，
     * 还会把并发迁移者已经落地的正确结果一起删掉。临时路径互不重叠，失败时只清理自己那份。
     */
    private fun moveStagingEntry(
        source: File,
        target: File,
        renameTo: (File, File) -> Boolean,
        deleteSource: (File) -> Boolean
    ): StagingMoveOutcome {
        if (renameTo(source, target)) {
            return StagingMoveOutcome.MOVED
        }
        val stagingParent = target.parentFile ?: return StagingMoveOutcome.FAILED
        val temporary = File(stagingParent, "${target.name}.${UUID.randomUUID()}$MIGRATION_TEMPORARY_SUFFIX")
        return try {
            if (source.isDirectory) {
                source.copyRecursively(temporary, overwrite = false)
                // 复制会重置修改时间；工作文件与断点元数据超过 7 天会被判过期清理，
                // 不还原时间等于把已经过期的旧断点洗成新的。
                copyLastModifiedRecursively(source, temporary)
            } else {
                source.copyTo(temporary, overwrite = false)
                if (temporary.length() != source.length()) {
                    temporary.delete()
                    return StagingMoveOutcome.FAILED
                }
                temporary.setLastModified(source.lastModified())
            }
            if (target.exists()) {
                // 另一个迁移者已经落地同名目标，保留它的结果，丢弃自己的副本
                temporary.deleteRecursively()
                return StagingMoveOutcome.SKIPPED
            }
            if (!temporary.renameTo(target)) {
                temporary.deleteRecursively()
                return StagingMoveOutcome.FAILED
            }
            // deleteRecursively 失败只返回 false，不抛异常；忽略它会让调用方以为迁移完成，
            // 而旧文件其实还留在 cacheDir
            if (!deleteSource(source)) {
                NPLogger.w(TAG, "迁移旧下载断点后未能删除源文件: ${source.absolutePath}")
                return StagingMoveOutcome.FAILED
            }
            StagingMoveOutcome.MOVED
        } catch (error: Exception) {
            NPLogger.w(TAG, "迁移旧下载断点失败: ${source.name}: ${error.message}")
            runCatching { temporary.deleteRecursively() }
            StagingMoveOutcome.FAILED
        }
    }

    /**
     * 只清理明显陈旧的临时副本：迁移在锁内串行，同进程不会有活的写入者，
     * 但保留一个时间窗可以避免误删其他进程正在复制的那一份。
     */
    private fun sweepAbandonedMigrationTemporaries(
        targetDir: File,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val entries = targetDir.listFiles() ?: return
        entries.forEach { entry ->
            if (!entry.name.endsWith(MIGRATION_TEMPORARY_SUFFIX)) return@forEach
            if (nowMs - entry.lastModified() < STALE_MIGRATION_TEMPORARY_MS) return@forEach
            runCatching { entry.deleteRecursively() }
                .onSuccess { NPLogger.d(TAG, "清理中断迁移残留的临时副本: ${entry.name}") }
        }
    }

    private fun copyLastModifiedRecursively(source: File, target: File) {
        source.listFiles()?.forEach { child ->
            val copied = File(target, child.name)
            if (copied.exists()) {
                copyLastModifiedRecursively(child, copied)
            }
        }
        target.setLastModified(source.lastModified())
    }

    private fun roomStore(context: Context): DownloadRecoveryRoomStore {
        return DownloadRecoveryRoomStore(
            context = context.applicationContext
        )
    }
}

internal data class LegacyStagingMigrationResult(
    val movedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0
)

private enum class StagingMoveOutcome {
    MOVED,
    SKIPPED,
    FAILED
}
