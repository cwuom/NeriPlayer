package moe.ouom.neriplayer.core.download.storage.migration

import android.content.Context
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadMigrationRequest
import moe.ouom.neriplayer.core.download.storage.facade.ManagedMigrationCheckpoints
import moe.ouom.neriplayer.core.download.storage.facade.ManagedMigrationSavedState
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal

/** 测试只写自己关心的那几步，其余照默认 */
internal suspend fun ManagedDownloadStorage.migrateManagedDownloads(
    context: Context,
    fromDirectoryUri: String?,
    toDirectoryUri: String?,
    replacementJournalWorkId: String,
    persistedReplacementJournal: ManagedMigrationReplacementJournal?,
    onReplacementJournalUpdated: suspend (ManagedMigrationReplacementJournal) -> Unit,
    onSourceAudioCountResolved: suspend (Int) -> Unit,
    onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit,
    onCopyReceiptInvalidated: suspend (String) -> Unit,
    onTargetVerified: suspend () -> Unit
) = migrateManagedDownloads(
    ManagedDownloadMigrationRequest(
        context, fromDirectoryUri, toDirectoryUri,
        saved = ManagedMigrationSavedState(
            replacementJournal = persistedReplacementJournal,
            replacementJournalWorkId = replacementJournalWorkId
        ),
        checkpoints = object : ManagedMigrationCheckpoints {
            override suspend fun onSourceAudioCountResolved(count: Int) = onSourceAudioCountResolved.invoke(count)
            override suspend fun onTargetVerified() = onTargetVerified.invoke()
            override suspend fun onReplacementJournalUpdated(journal: ManagedMigrationReplacementJournal) =
                onReplacementJournalUpdated.invoke(journal)
            override suspend fun onCopyReceipt(receipt: ManagedMigrationCopyReceipt) = onCopyReceipt.invoke(receipt)
            override suspend fun onCopyReceiptInvalidated(sourceReference: String) =
                onCopyReceiptInvalidated.invoke(sourceReference)
        }
    )
)
