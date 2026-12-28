package moe.ouom.neriplayer.core.download

import android.content.Context
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationProgressReporter
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle

abstract class ManagedDownloadStorageMigrationCompatTestSupport {

    internal suspend fun cleanReplacementBackup(
        context: Context,
        root: File,
        backup: File,
        updates: MutableList<MigrationProgress>
    ) = ManagedDownloadStorage.migrationDeletionForTest().cleanupMigrationReplacementBackups(
        context = context,
        targetRoot = ManagedDownloadRootHandle.FileRoot(root),
        copiedEntries = listOf(
            CopiedMigrationEntry(
                original = ManagedMigrationEntry(
                    subdirectory = null,
                    entry = ManagedDownloadStoredEntryMapper.fromFile(File(root, "source.mp3"))
                ),
                copiedEntry = ManagedDownloadStoredEntryMapper.fromFile(File(root, "target.mp3")),
                createdNew = false,
                replacementBackup = ManagedDownloadStoredEntryMapper.fromFile(backup)
            )
        ),
        progressTracker = ManagedMigrationProgressReporter(
            totalFiles = 1,
            totalBytes = backup.length(),
            metadataFilesTotal = 0,
            onProgress = { updates.add(it) }
        )
    )




    internal fun deleteFile(reference: TrustedManagedRef): StorageMutationResult {
        val fileReference = reference.reference as? StorageReference.FileRef
            ?: return StorageMutationResult.Unsupported("file reference required")
        val file = File(fileReference.logicalPath)
        return if (!file.exists()) {
            StorageMutationResult.Missing
        } else if (file.delete()) {
            StorageMutationResult.Deleted
        } else {
            StorageMutationResult.ProviderFailure(IOException("delete failed"))
        }
    }















































































}
