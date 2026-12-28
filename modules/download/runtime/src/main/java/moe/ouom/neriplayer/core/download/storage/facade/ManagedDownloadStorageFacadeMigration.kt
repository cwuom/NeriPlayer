package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedDownloadMigrationCopyWorker
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedMigrationCopyResult
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationNamePlan
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationProgressReporter
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationTargetIndex
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressSession
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageMigrationScan
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationDeletion
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationReceipts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationRecovery
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException

internal class ManagedDownloadStorageMigration(
    private val migrationCopyWorker: ManagedDownloadMigrationCopyWorker,
    private val migrationFinalizer: ManagedDownloadMigrationFinalizer,
    private val migrationProgressSession: ManagedDownloadMigrationProgressSession,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val migrationDeletion: ManagedDownloadStorageMigrationDeletion,
    private val migrationReceipts: ManagedDownloadStorageMigrationReceipts,
    private val migrationRecovery: ManagedDownloadStorageMigrationRecovery,
    private val migrationScan: ManagedDownloadStorageMigrationScan,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal fun beginMigrationProgressSession(
        ownerWorkId: String,
        persistedProgress: MigrationProgress?
    ): Boolean {
        return migrationProgressSession.tryClaim(ownerWorkId, persistedProgress)
    }

    internal fun endMigrationProgressSession(ownerWorkId: String) {
        migrationProgressSession.finish(ownerWorkId)
    }

    internal suspend fun migrateManagedDownloads(
        request: ManagedDownloadMigrationRequest
    ): MigrationResult = withContext(Dispatchers.IO) {
        val normalizedProgressOwner = request.normalizedProgressOwner
        val persistedProgress = request.saved.progress
        val ownsProgressSession = if (normalizedProgressOwner != null) {
            migrationProgressSession.ensure(normalizedProgressOwner, persistedProgress)
        } else {
            migrationProgressSession.ensureLegacy(persistedProgress)
        }
        if (!ownsProgressSession) {
            throw ManagedDownloadMigrationException.transient(
                "迁移进度会话已被更新的任务接管，等待重试"
            )
        }
        try {
            ManagedDownloadStorageMigrationAttempt(
                request = request,
                migrationCopyWorker = migrationCopyWorker,
                migrationFinalizer = migrationFinalizer,
                migrationProgressSession = migrationProgressSession,
                directoryAccess = directoryAccess,
                migrationDeletion = migrationDeletion,
                migrationReceipts = migrationReceipts,
                migrationRecovery = migrationRecovery,
                migrationScan = migrationScan,
                snapshotPublication = snapshotPublication
            ).execute()
        } catch (error: ManagedDownloadRootProviderException) {
            throw ManagedDownloadMigrationException.transient(
                "DocumentsProvider 暂时无法访问迁移目录",
                error
            )
        } finally {
            if (normalizedProgressOwner == null && ownsProgressSession) {
                migrationProgressSession.finish(null)
            }
        }
    }
}

internal class ManagedDownloadMigrationRequest(
    val context: Context,
    val fromDirectoryUri: String?,
    val toDirectoryUri: String?,
    val minimumSourceEntryCount: Int = 0,
    val targetPreviouslyCommitted: Boolean = false,
    /** 调用方已经核对过未完成的下载，并一直持有目录租约 */
    val pendingArtifactsPreflightVerified: Boolean = false,
    progressOwnerWorkId: String? = null,
    val saved: ManagedMigrationSavedState = ManagedMigrationSavedState(),
    val checkpoints: ManagedMigrationCheckpoints = ManagedMigrationCheckpoints.None
) {
    val normalizedProgressOwner: String? = progressOwnerWorkId
        ?.trim()
        ?.takeIf(String::isNotBlank)
}

/** 上次迁移中断时留下的东西，全新的迁移都是空的 */
internal class ManagedMigrationSavedState(
    val targetNames: Map<String, String> = emptyMap(),
    val replacementJournal: ManagedMigrationReplacementJournal? = null,
    val replacementJournalWorkId: String = "",
    val progress: MigrationProgress? = null,
    val copyReceipts: Map<String, ManagedMigrationCopyReceipt> = emptyMap()
)

/** 迁移走到每一步时告诉调用方，由它写进检查点，中断后才能接着做 */
internal interface ManagedMigrationCheckpoints {
    suspend fun onSourceAudioCountResolved(count: Int) = Unit
    suspend fun onTargetNamePlanResolved(targetNames: Map<String, String>) = Unit

    /** 目标目录已核对完，可以切换过去 */
    suspend fun onTargetVerified() = Unit
    suspend fun onReplacementJournalUpdated(journal: ManagedMigrationReplacementJournal) = Unit
    suspend fun onCopyReceipt(receipt: ManagedMigrationCopyReceipt) = Unit
    suspend fun onCopyReceiptInvalidated(sourceReference: String) = Unit
    suspend fun onCopyReceiptsFlush() = Unit

    object None : ManagedMigrationCheckpoints
}

internal data class PreparedMigrationSource(
    val entries: List<ManagedMigrationEntry>,
    val usePersistedManifest: Boolean,
    val discoveredSourceAudioCount: Int,
    val minimumAudioCount: Int,
    val journal: ManagedMigrationReplacementJournal?
)

internal data class RecoveredMigrationJournal(
    val journal: ManagedMigrationReplacementJournal?,
    val minimumAudioCount: Int
)

internal data class PreparedMigrationCopies(
    val entries: List<ManagedMigrationEntry>,
    val validatedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
    val progressTracker: ManagedMigrationProgressReporter,
    val targetIndex: ManagedMigrationTargetIndex,
    val namePlan: ManagedMigrationNamePlan,
    val journal: ManagedMigrationReplacementJournal?
)

internal data class MigrationCopies(
    val results: List<ManagedMigrationCopyResult>,
    val reusableCopiesByReference: Map<String, CopiedMigrationEntry>
)
