package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.policy.shouldDeferStartupManagedCleanup
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.download.storage.migration.migrationProgressCheckpointIds
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressSession
import moe.ouom.neriplayer.core.download.storage.migration.progress.selectActiveMigrationWorkInfo
import moe.ouom.neriplayer.core.download.storage.migration.progress.selectMigrationProgressCheckpoint
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.core.download.storage.migration.shouldBlockStartupForMigrationRecovery
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotWarmup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.recovery.*

internal class ManagedDownloadStorageBootstrap(
    private val migrationProgressSession: ManagedDownloadMigrationProgressSession,
    private val settings: ManagedDownloadStorageSettings,
    private val snapshotScope: CoroutineScope,
    private val startupRecovery: ManagedDownloadStartupRecovery,
    private val artifactRecovery: ManagedDownloadStorageArtifactRecovery,
    private val rootResolver: ManagedDownloadRootResolver,
    private val snapshotWarmupOperations: ManagedDownloadStorageSnapshotWarmup,
    private val terminalCleanup: ManagedDownloadStorageTerminalCleanup
) {
    internal fun initialize(context: Context) {
        return initializeImpl(context)
    }

    internal fun initializeImpl(context: Context) {
        val appContext = context.applicationContext
        // 先恢复最后一份持久快照，WorkManager 启动时界面就能显示真实迁移位置
        restorePersistedMigrationProgress(appContext, includeJournal = false)
        snapshotScope.launch {
            restorePersistedMigrationProgress(appContext, includeJournal = true)
            DownloadHosts.environment.awaitInteractiveContent()
            val migrationRecoveryPending = hasPendingStartupMigrationRecovery(appContext)
            val result = if (migrationRecoveryPending) {
                // 迁移 worker 必须独占源和目标目录。这里不创建默认目录、清理
                // 临时文件或预热快照，待迁移完成后的最终扫描再重新打开目录
                NPLogger.i(TAG, "检测到迁移恢复凭据，延后启动存储清理与快照预热")
                StartupRecoveryResult()
            } else {
                runCatching {
                    if (settings.configuredDirectoryUri.isNullOrBlank()) {
                        rootResolver.createDefaultRoot(appContext)
                    }
                    val stagingRecovery = cleanupStagingFiles(appContext)
                    val pendingAudioRecovery = resolveStartupPendingAudioRecovery(appContext)
                    val metadataRecovery = resolveStartupMetadataRecovery(appContext)
                    val terminalTemporaryWriteRecovery =
                        terminalCleanup.cleanupPersistedTerminalTemporaryWriteArtifacts(appContext)
                    StartupRecoveryResult(
                        cleanedCount = stagingRecovery.cleanedCount +
                            pendingAudioRecovery.cleanedCount +
                            metadataRecovery.cleanedCount +
                            terminalTemporaryWriteRecovery.cleanedCount,
                        failedCount = stagingRecovery.failedCount +
                            pendingAudioRecovery.failedCount +
                            metadataRecovery.failedCount +
                            terminalTemporaryWriteRecovery.failedCount,
                        externalSignalRequiredCount =
                            stagingRecovery.externalSignalRequiredCount +
                                pendingAudioRecovery.externalSignalRequiredCount +
                                metadataRecovery.externalSignalRequiredCount +
                                terminalTemporaryWriteRecovery.externalSignalRequiredCount
                    )
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    NPLogger.w(TAG, "后台初始化下载存储失败: ${error.javaClass.simpleName}")
                }.getOrDefault(StartupRecoveryResult())
            }
            startupRecovery.record(result)
            if (result.hasRecoveredEntries) {
                startupRecovery.publish(result)
            }
            if (!migrationRecoveryPending) {
                // 进程重启只清空内存索引, 保留持久化缓存供首屏预览和重建回退
                snapshotWarmupOperations.scheduleSnapshotWarmup(appContext)
            }
        }
    }

    internal fun restorePersistedMigrationProgress(
        context: Context,
        includeJournal: Boolean
    ): MigrationProgress? {
        val checkpointStore = ManagedDownloadMigrationCheckpointStore(context)
        val request = runCatching { checkpointStore.readRequest() }.getOrNull()
        val journal = if (includeJournal) {
            runCatching { checkpointStore.readReplacementJournal() }.getOrNull()
        } else {
            null
        }
        if (!shouldBlockStartupForMigrationRecovery(request, journal)) {
            return null
        }
        val progress = selectMigrationProgressCheckpoint(
            checkpointIds = migrationProgressCheckpointIds(
                currentWorkId = "",
                inputCheckpointWorkId = null,
                persistedRequest = request,
                persistedJournal = journal
            ),
            readProgress = checkpointStore::readProgress
        ) ?: return null
        migrationProgressSession.restoreIfIdle(progress)
        return migrationProgressSession.flow.value
    }

    internal fun resolveStartupPendingAudioRecovery(context: Context): StartupRecoveryResult {
        val configuredUri = rootResolver.normalizeDirectoryUri(settings.configuredDirectoryUri)
        val treeRootAvailable = rootResolver.resolveTreeRoot(context, configuredUri) != null
        return if (shouldDeferStartupManagedCleanup(configuredUri, treeRootAvailable)) {
            schedulePendingAudioWriteCleanup(context)
            StartupRecoveryResult()
        } else {
            artifactRecovery.cleanupPendingAudioWrites(context)
        }
    }

    internal fun schedulePendingAudioWriteCleanup(context: Context) {
        val appContext = context.applicationContext
        snapshotScope.launch {
            tryDownloadStorageRecovery("清理待提交音频") {
                artifactRecovery.cleanupPendingAudioWrites(appContext)
            }
        }
    }

    internal fun resolveStartupMetadataRecovery(context: Context): StartupRecoveryResult {
        val configuredUri = rootResolver.normalizeDirectoryUri(settings.configuredDirectoryUri)
        val treeRootAvailable = rootResolver.resolveTreeRoot(context, configuredUri) != null
        if (shouldDeferStartupManagedCleanup(configuredUri, treeRootAvailable)) {
            scheduleUnfinalizedDownloadArtifactCleanup(context)
            return StartupRecoveryResult()
        }
        return artifactRecovery.cleanupUnfinalizedDownloadArtifacts(context)
    }

    internal fun scheduleUnfinalizedDownloadArtifactCleanup(context: Context): Job {
        val appContext = context.applicationContext
        return snapshotScope.launch {
            val result = tryDownloadStorageRecovery("清理未完成下载") {
                artifactRecovery.cleanupUnfinalizedDownloadArtifacts(appContext)
            } ?: return@launch
            if (result.hasRecoveredEntries) {
                startupRecovery.publish(result)
            }
        }
    }
}

internal fun hasPendingStartupMigrationRecovery(context: Context): Boolean {
    return try {
        val checkpointStore = ManagedDownloadMigrationCheckpointStore(context)
        val request = checkpointStore.readRequest()
        val journal = checkpointStore.readReplacementJournal()
        val durableRecovery = shouldBlockStartupForMigrationRecovery(request, journal)
        if (durableRecovery) {
            return true
        }
        selectActiveMigrationWorkInfo(
            workInfos = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(ManagedDownloadMigrationWorker.WORK_NAME)
                .get(),
            preferredWorkId = request?.workId
        ) != null
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(
            TAG,
            "迁移恢复凭据检查失败，延后启动存储清理: ${error.message}",
            error
        )
        true
    }
}
