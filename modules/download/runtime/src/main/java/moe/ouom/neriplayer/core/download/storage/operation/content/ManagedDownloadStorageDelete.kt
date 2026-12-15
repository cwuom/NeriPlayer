package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.storage.FULL_LIBRARY_REFERENCE_DELETE_PARALLELISM
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.SAF_REFERENCE_DELETE_PARALLELISM
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadDeleteGuard
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadDeletePolicy
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteExecutor
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteResult
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

internal class ManagedDownloadStorageDeletion(
    private val batchReferenceDeleteMutex: Mutex,
    private val referenceDeleteExecutor: ManagedDownloadReferenceDeleteExecutor,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal suspend fun deleteReferences(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> = deleteReferencesImpl(context, references, onDeleteAttemptFinished)

    internal suspend fun deleteFullLibraryReferences(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> = deleteFullLibraryReferencesImpl(
        context,
        references,
        onDeleteAttemptFinished
    )

    internal suspend fun deleteReferencesImpl(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> =
        withContext(Dispatchers.IO) {
            batchReferenceDeleteMutex.withLock {
                val deletePolicy = buildManagedDeletePolicy(context)
                deleteReferencesInternalConcurrently(
                    context = context,
                    references = resolveTrustedManagedReferences(references, deletePolicy),
                    deletePolicy = deletePolicy,
                    invalidateSnapshot = true,
                    onDeleteAttemptFinished = { reference, deleted ->
                        onDeleteAttemptFinished(reference.externalReference, deleted)
                    }
                )
            }
        }

    internal suspend fun deleteFullLibraryReferencesImpl(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> = withContext(Dispatchers.IO) {
        batchReferenceDeleteMutex.withLock {
            val normalizedReferences = references
                .mapNotNull { reference -> reference?.trim()?.takeIf(String::isNotBlank) }
                .toSet()
            val deletePolicy = buildManagedDeletePolicy(
                context = context,
                trustedReferences = normalizedReferences
            )
            deleteReferencesInternalConcurrently(
                context = context,
                references = resolveTrustedManagedReferences(normalizedReferences, deletePolicy),
                deletePolicy = deletePolicy,
                invalidateSnapshot = true,
                parallelism = FULL_LIBRARY_REFERENCE_DELETE_PARALLELISM,
                onDeleteAttemptFinished = { reference, deleted ->
                    onDeleteAttemptFinished(reference.externalReference, deleted)
                }
            )
        }
    }

    internal fun buildManagedDeletePolicy(
        context: Context,
        allowedRoot: RootHandle? = null,
        trustedReferences: Set<String>? = null
    ): ManagedDownloadDeletePolicy {
        val roots = listOf(allowedRoot ?: directoryAccess.resolveRootBlocking(context))
        val snapshotTrustedReferences = trustedReferences
            ?: if (allowedRoot == null) {
                snapshotPublication.cachedDownloadLibrarySnapshot(context)?.knownReferences.orEmpty()
            } else {
                emptySet()
            }
        return ManagedDownloadDeletePolicy(
            managedFileRoots = roots.mapNotNull { root ->
                (root as? RootHandle.FileRoot)?.dir?.absolutePath
            },
            managedTreeRoots = roots.mapNotNull { root ->
                (root as? RootHandle.TreeRoot)?.tree?.uri?.toString()
            },
            trustedReferences = snapshotTrustedReferences
                .mapTo(linkedSetOf(), ::trustedManagedRef)
        )
    }

    internal fun deleteInternal(
        context: Context,
        reference: String?,
        allowedRoot: RootHandle? = null,
        trustedReferences: Set<String>? = null,
        invalidateSnapshot: Boolean = true
    ): Boolean {
        return deleteReferencesInternal(
            context = context,
            references = listOf(reference),
            allowedRoot = allowedRoot,
            trustedReferences = trustedReferences,
            invalidateSnapshot = invalidateSnapshot
        ).isNotEmpty()
    }

    internal fun deleteReferencesInternal(
        context: Context,
        references: Collection<String?>,
        allowedRoot: RootHandle? = null,
        trustedReferences: Set<String>? = null,
        invalidateSnapshot: Boolean,
        onDeleteStarted: (String) -> Unit = {},
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> {
        val deletePolicy = buildManagedDeletePolicy(
            context = context,
            allowedRoot = allowedRoot,
            trustedReferences = trustedReferences
        )
        val deleteResult = referenceDeleteExecutor.deleteReferences(
            context = context,
            references = resolveTrustedManagedReferences(references, deletePolicy),
            deletePolicy = deletePolicy,
            onDeleteStarted = { reference ->
                onDeleteStarted(reference.externalReference)
            },
            onDeleteAttemptFinished = { reference, deleted ->
                onDeleteAttemptFinished(reference.externalReference, deleted)
            }
        )
        applyDeleteResultToSnapshot(context, deleteResult, invalidateSnapshot)
        return deleteResult.deletedReferences
    }

    internal suspend fun deleteReferencesInternalConcurrently(
        context: Context,
        references: Collection<TrustedManagedRef>,
        deletePolicy: ManagedDownloadDeletePolicy,
        invalidateSnapshot: Boolean,
        parallelism: Int = SAF_REFERENCE_DELETE_PARALLELISM,
        onDeleteAttemptFinished: (TrustedManagedRef, Boolean) -> Unit = { _, _ -> }
    ): Set<String> {
        val deleteResult = referenceDeleteExecutor.deleteReferencesConcurrently(
            context = context,
            references = references,
            deletePolicy = deletePolicy,
            parallelism = parallelism,
            batchParallelism = parallelism,
            onDeleteAttemptFinished = onDeleteAttemptFinished
        )
        applyDeleteResultToSnapshot(context, deleteResult, invalidateSnapshot)
        return deleteResult.deletedReferences
    }

    internal fun applyDeleteResultToSnapshot(
        context: Context,
        deleteResult: ManagedDownloadReferenceDeleteResult,
        invalidateSnapshot: Boolean
    ) {
        if (!invalidateSnapshot) {
            return
        }
        val deletedReferences = deleteResult.deletedReferences
        forgetDeletedReferencesFromCaches(deletedReferences)
        if (deleteResult.hasUnconfirmedDeletes) {
            snapshotPublication.invalidateSnapshotCache(context)
        } else if (deletedReferences.isNotEmpty() && !snapshotPublication.updateSnapshotCacheAfterDelete(context, deletedReferences)) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
    }

    internal fun forgetDeletedReferencesFromCaches(deletedReferences: Set<String>) {
        if (deletedReferences.isEmpty()) return
        treeChildRegistry.forgetDeletedReferences(deletedReferences)
        treeDirectories.forgetDeletedReferences(deletedReferences)
    }

    internal fun deleteTrustedReference(
        context: Context,
        reference: TrustedManagedRef
    ): StorageMutationResult {
        return referenceDeleteExecutor.deleteTrustedContentReference(
            context = context,
            reference = reference
        )
    }
}

internal fun isReferenceAllowedForManagedDelete(
    reference: String,
    trustedReferences: Set<String>,
    managedFileRoots: Collection<String>,
    managedTreeRoots: Collection<String>
): Boolean {
    return isReferenceAllowedForManagedDeleteImpl(reference, trustedReferences, managedFileRoots, managedTreeRoots)
}

internal fun isReferenceAllowedForManagedDeleteImpl(
    reference: String,
    trustedReferences: Set<String>,
    managedFileRoots: Collection<String>,
    managedTreeRoots: Collection<String>
): Boolean {
    return ManagedDownloadDeleteGuard.isReferenceAllowedForManagedDelete(
        reference = reference,
        trustedReferences = trustedReferences,
        managedFileRoots = managedFileRoots,
        managedTreeRoots = managedTreeRoots,
        onTrustedReferenceOutsideManagedRoot = { normalizedReference ->
            NPLogger.w(TAG, "受信引用不在托管根内，拒绝删除: $normalizedReference")
        }
    )
}

internal fun trustedManagedRef(reference: String): TrustedManagedRef {
    val uri = runCatching { reference.toUri() }.getOrNull()
    return if (uri?.scheme.equals("content", ignoreCase = true) && uri != null) {
        TrustedManagedRef(
            reference = StorageReference.SafRef(uri),
            externalReference = reference
        )
    } else {
        val filePath = if (uri?.scheme.equals("file", ignoreCase = true) && uri != null) {
            uri.path ?: reference
        } else {
            reference
        }
        TrustedManagedRef(
            reference = StorageReference.FileRef(filePath),
            externalReference = reference
        )
    }
}

internal fun trustedManagedRefOrNull(reference: String?): TrustedManagedRef? {
    return reference
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?.let(::trustedManagedRef)
}

internal fun resolveTrustedManagedReferences(
    references: Collection<String?>,
    deletePolicy: ManagedDownloadDeletePolicy
): List<TrustedManagedRef> {
    val trustedByReference = deletePolicy.trustedReferences.associateBy(TrustedManagedRef::externalReference)
    return references.mapNotNull { rawReference ->
        val candidate = trustedManagedRefOrNull(rawReference) ?: return@mapNotNull null
        trustedByReference[candidate.externalReference] ?: candidate.takeIf { reference ->
            reference.reference is StorageReference.FileRef &&
                isReferenceAllowedForManagedDelete(
                    reference = reference.externalReference,
                    trustedReferences = emptySet(),
                    managedFileRoots = deletePolicy.managedFileRoots,
                    managedTreeRoots = deletePolicy.managedTreeRoots
                )
        }
    }.distinctBy(TrustedManagedRef::externalReference)
}

internal fun contentReferenceAliasesForTrust(reference: String): Set<String> {
    val uri = runCatching { reference.toUri() }.getOrNull()
        ?: return emptySet()
    if (!uri.scheme.equals("content", ignoreCase = true) || uri.authority.isNullOrBlank()) {
        return emptySet()
    }
    val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        ?: return emptySet()
    return buildSet {
        add(DocumentsContract.buildDocumentUri(uri.authority, documentId).toString())
        if (uri.pathSegments.any { it == "tree" }) {
            add(
                DocumentsContract.buildDocumentUriUsingTree(uri, documentId).toString()
            )
        }
    }
}
