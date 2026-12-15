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
        context: Context,
        fromDirectoryUri: String?,
        toDirectoryUri: String?,
        minimumSourceEntryCount: Int = 0,
        targetPreviouslyCommitted: Boolean = false,
        persistedTargetNames: Map<String, String> = emptyMap(),
        onSourceAudioCountResolved: suspend (Int) -> Unit = {},
        onTargetNamePlanResolved: suspend (Map<String, String>) -> Unit = {},
        onTargetVerified: suspend () -> Unit = {},
        persistedReplacementJournal: ManagedMigrationReplacementJournal? = null,
        replacementJournalWorkId: String = "",
        onReplacementJournalUpdated: suspend (ManagedMigrationReplacementJournal) -> Unit = {},
        persistedProgress: MigrationProgress? = null,
        progressOwnerWorkId: String? = null,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt> = emptyMap(),
        onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit = {},
        onCopyReceiptInvalidated: suspend (String) -> Unit = {},
        onCopyReceiptsFlush: suspend () -> Unit = {},
        pendingArtifactsPreflightVerified: Boolean = false
    ): MigrationResult = migrateManagedDownloadsImpl(context, fromDirectoryUri, toDirectoryUri, minimumSourceEntryCount, targetPreviouslyCommitted, persistedTargetNames, onSourceAudioCountResolved, onTargetNamePlanResolved, onTargetVerified, persistedReplacementJournal, replacementJournalWorkId, onReplacementJournalUpdated, persistedProgress, progressOwnerWorkId, persistedCopyReceipts, onCopyReceipt, onCopyReceiptInvalidated, onCopyReceiptsFlush, pendingArtifactsPreflightVerified)

    internal suspend fun migrateManagedDownloads(
        context: Context,
        fromDirectoryUri: String?,
        toDirectoryUri: String?,
        minimumSourceEntryCount: Int = 0,
        targetPreviouslyCommitted: Boolean = false,
        onSourceAudioCountResolved: suspend (Int) -> Unit = {}
    ): MigrationResult = migrateManagedDownloadsImpl(
        context = context,
        fromDirectoryUri = fromDirectoryUri,
        toDirectoryUri = toDirectoryUri,
        minimumSourceEntryCount = minimumSourceEntryCount,
        targetPreviouslyCommitted = targetPreviouslyCommitted,
        onSourceAudioCountResolved = onSourceAudioCountResolved
    )

    internal suspend fun migrateManagedDownloadsImpl(
        context: Context,
        fromDirectoryUri: String?,
        toDirectoryUri: String?,
        minimumSourceEntryCount: Int = 0,
        targetPreviouslyCommitted: Boolean = false,
        persistedTargetNames: Map<String, String> = emptyMap(),
        onSourceAudioCountResolved: suspend (Int) -> Unit = {},
        onTargetNamePlanResolved: suspend (Map<String, String>) -> Unit = {},
        onTargetVerified: suspend () -> Unit = {},
        persistedReplacementJournal: ManagedMigrationReplacementJournal? = null,
        replacementJournalWorkId: String = "",
        onReplacementJournalUpdated: suspend (ManagedMigrationReplacementJournal) -> Unit = {},
        persistedProgress: MigrationProgress? = null,
        progressOwnerWorkId: String? = null,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt> = emptyMap(),
        onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit = {},
        onCopyReceiptInvalidated: suspend (String) -> Unit = {},
        onCopyReceiptsFlush: suspend () -> Unit = {},
        pendingArtifactsPreflightVerified: Boolean = false
    ): MigrationResult = withContext(Dispatchers.IO) {
        val normalizedProgressOwner = progressOwnerWorkId
            ?.trim()
            ?.takeIf(String::isNotBlank)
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
                request = ManagedDownloadMigrationRequest(
                    context = context,
                    fromDirectoryUri = fromDirectoryUri,
                    toDirectoryUri = toDirectoryUri,
                    minimumSourceEntryCount = minimumSourceEntryCount,
                    targetPreviouslyCommitted = targetPreviouslyCommitted,
                    persistedTargetNames = persistedTargetNames,
                    onSourceAudioCountResolved = onSourceAudioCountResolved,
                    onTargetNamePlanResolved = onTargetNamePlanResolved,
                    onTargetVerified = onTargetVerified,
                    persistedReplacementJournal = persistedReplacementJournal,
                    replacementJournalWorkId = replacementJournalWorkId,
                    onReplacementJournalUpdated = onReplacementJournalUpdated,
                    persistedProgress = persistedProgress,
                    normalizedProgressOwner = normalizedProgressOwner,
                    persistedCopyReceipts = persistedCopyReceipts,
                    onCopyReceipt = onCopyReceipt,
                    onCopyReceiptInvalidated = onCopyReceiptInvalidated,
                    onCopyReceiptsFlush = onCopyReceiptsFlush,
                    pendingArtifactsPreflightVerified = pendingArtifactsPreflightVerified
                ),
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
    val minimumSourceEntryCount: Int,
    val targetPreviouslyCommitted: Boolean,
    val persistedTargetNames: Map<String, String>,
    val onSourceAudioCountResolved: suspend (Int) -> Unit,
    val onTargetNamePlanResolved: suspend (Map<String, String>) -> Unit,
    val onTargetVerified: suspend () -> Unit,
    val persistedReplacementJournal: ManagedMigrationReplacementJournal?,
    val replacementJournalWorkId: String,
    val onReplacementJournalUpdated: suspend (ManagedMigrationReplacementJournal) -> Unit,
    val persistedProgress: MigrationProgress?,
    val normalizedProgressOwner: String?,
    val persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
    val onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit,
    val onCopyReceiptInvalidated: suspend (String) -> Unit,
    val onCopyReceiptsFlush: suspend () -> Unit,
    val pendingArtifactsPreflightVerified: Boolean
)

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
