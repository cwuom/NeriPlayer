package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteExecutor
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedDownloadMigrationCopyWorker
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.isReferenceAllowedForManagedDelete
import moe.ouom.neriplayer.core.download.storage.operation.content.readTextInternal
import moe.ouom.neriplayer.core.download.storage.operation.content.rewriteManagedMetadataReferences
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationDeletion
import moe.ouom.neriplayer.core.download.storage.operation.migrationDeleteParallelism
import moe.ouom.neriplayer.core.download.storage.operation.migrationMimeTypeFor
import moe.ouom.neriplayer.core.download.storage.operation.migrationRewriteParallelism
import moe.ouom.neriplayer.core.download.storage.operation.restoreStoredEntryLastModified
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

internal fun createManagedReferenceDeleteExecutor(): ManagedDownloadReferenceDeleteExecutor = ManagedDownloadReferenceDeleteExecutor(
    tag = TAG,
    isReferenceAllowed = { reference, trustedReferences, managedFileRoots, managedTreeRoots ->
        isReferenceAllowedForManagedDelete(
            reference = reference,
            trustedReferences = trustedReferences.mapTo(
                linkedSetOf(),
                TrustedManagedRef::externalReference
            ),
            managedFileRoots = managedFileRoots,
            managedTreeRoots = managedTreeRoots
        )
    },
    contentReferenceBatchDeleteOperation = { context, references ->
        val batchResult = ManagedDownloadReferenceIo.deleteContentReferencesBatch(
            context = context,
            uris = references.map { reference ->
                (reference.reference as StorageReference.SafRef).uri
            }
        )
        batchResult.results.takeIf { batchResult.supported }?.map { result ->
            when (result) {
                ManagedDownloadReferenceIo.DeleteResult.Deleted ->
                    StorageMutationResult.Deleted
                ManagedDownloadReferenceIo.DeleteResult.Missing ->
                    StorageMutationResult.Missing
                ManagedDownloadReferenceIo.DeleteResult.PermissionLost ->
                    StorageMutationResult.PermissionLost
                is ManagedDownloadReferenceIo.DeleteResult.ProviderFailure ->
                    StorageMutationResult.ProviderFailure(result.error)
            }
        }
    }
)

internal fun createManagedMigrationCopyWorker(
    entryReader: ManagedMigrationEntryReader,
    commitWriter: ManagedDownloadStorageCommitWriter
): ManagedDownloadMigrationCopyWorker = ManagedDownloadMigrationCopyWorker(
    tag = TAG,
    entryReader = entryReader,
    mimeTypeFor = ::migrationMimeTypeFor,
    writeRootStream = { context, root, displayName, mimeType, input, sourceEntry, targetNames, targetEntry, onProgress ->
        commitWriter.writeMigrationRootStream(
            context = context,
            root = root,
            displayName = displayName,
            mimeType = mimeType,
            input = input,
            sourceEntry = sourceEntry,
            targetNames = targetNames,
            targetEntry = targetEntry,
            onProgress = onProgress
        )
    },
    writeSubdirectoryStream = { context, root, subdirectory, displayName, mimeType, input, sourceEntry, targetNames, targetEntry, onProgress ->
        commitWriter.writeMigrationSubdirectoryStream(
            context = context,
            root = root,
            subdirectory = subdirectory,
            displayName = displayName,
            mimeType = mimeType,
            input = input,
            sourceEntry = sourceEntry,
            targetNames = targetNames,
            targetEntry = targetEntry,
            onProgress = onProgress
        )
    },
    writeReplacementRootStream = { context, root, displayName, mimeType, input, sourceEntry, targetNames, targetEntry, replacementPlan, onProgress ->
        commitWriter.writeMigrationRootStream(
            context = context,
            root = root,
            displayName = displayName,
            mimeType = mimeType,
            input = input,
            sourceEntry = sourceEntry,
            targetNames = targetNames,
            targetEntry = targetEntry,
            onProgress = onProgress,
            replacementPlan = replacementPlan
        )
    },
    writeReplacementSubdirectoryStream = { context, root, subdirectory, displayName, mimeType, input, sourceEntry, targetNames, targetEntry, replacementPlan, onProgress ->
        commitWriter.writeMigrationSubdirectoryStream(
            context = context,
            root = root,
            subdirectory = subdirectory,
            displayName = displayName,
            mimeType = mimeType,
            input = input,
            sourceEntry = sourceEntry,
            targetNames = targetNames,
            targetEntry = targetEntry,
            onProgress = onProgress,
            replacementPlan = replacementPlan
        )
    }
)

internal fun createManagedMigrationFinalizer(
    entryReader: ManagedMigrationEntryReader,
    migrationDeletion: ManagedDownloadStorageMigrationDeletion,
    commitWriter: ManagedDownloadStorageCommitWriter
): ManagedDownloadMigrationFinalizer = ManagedDownloadMigrationFinalizer(
    tag = TAG,
    rewriteParallelism = ::migrationRewriteParallelism,
    deleteParallelism = ::migrationDeleteParallelism,
    readText = { context, reference -> readTextInternal(context, reference) },
    entryReader = entryReader,
    writeRootText = { context, root, displayName, content ->
        commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = displayName,
            content = content
        )
    },
    writeRootTextWithKnownEntry = { context, root, displayName, content, knownEntry ->
        commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = displayName,
            content = content,
            knownTargetEntry = knownEntry
        )
    },
    replaceRootTextIfUnchanged = { context, root, displayName, content, knownEntry, guard ->
        commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = displayName,
            content = content,
            knownTargetEntry = knownEntry,
            existingContentGuard = guard
        )
    },
    createRootTextIfAbsent = { context, root, displayName, content ->
        commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = displayName,
            content = content,
            expectedAbsent = true
        )
    },
    protectBackupsBeforeCreate = { context, root, displayName ->
        when (root) {
            is moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle.TreeRoot ->
                moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend(context)
                    .protectBackupsBeforeCreate(root.tree.uri, displayName)
            // 普通文件目录的写入不留 .backup，没有要保护的
            is moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle.FileRoot -> true
        }
    },
    restoreLastModified = { _, entry, lastModifiedMs ->
        restoreStoredEntryLastModified(entry, lastModifiedMs)
    },
    deleteReference = { context, reference, root ->
        migrationDeletion.deleteEnumeratedMigrationReference(
            context = context,
            reference = reference,
            root = root
        )
    },
    deleteReferences = {
            context,
            references,
            root,
            onDeleteStarted,
            onDeleteFinished,
            sourceGuard ->
        migrationDeletion.deleteEnumeratedMigrationReferences(
            context = context,
            references = references,
            root = root,
            onDeleteStarted = onDeleteStarted,
            onDeleteFinished = onDeleteFinished,
            sourceGuard = sourceGuard
        )
    },
    rewriteMetadataReferences = ::rewriteManagedMetadataReferences,
    rewriteMetadataReferencesPrepared = { rawJson, referenceMap, sortedReplacements ->
        ManagedDownloadMetadataCodec.rewriteManagedMetadataReferences(
            rawJson = rawJson,
            referenceMap = referenceMap,
            sortedReplacements = sortedReplacements
        )
    },
    restoreReplacement = { context, root, copied ->
        commitWriter.restoreMigrationReplacement(
            context = context,
            root = root,
            copied = copied
        )
    }
)
