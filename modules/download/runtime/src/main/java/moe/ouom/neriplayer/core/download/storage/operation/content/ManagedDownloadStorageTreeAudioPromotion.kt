package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.STREAM_COPY_BUFFER_SIZE_BYTES
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadCommitIo
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadTreeFileCommitter
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult

internal class ManagedDownloadStorageTreeAudioPromotion(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeFileCommitter: ManagedDownloadTreeFileCommitter,
    private val deletion: ManagedDownloadStorageDeletion,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val safBackend: (Context) -> StorageBackend
) {
    internal fun resolvePendingTemporaryTreeDocument(
        context: Context,
        root: RootHandle.TreeRoot,
        pendingUri: android.net.Uri,
        pendingName: String
    ): DocumentFile? {
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
            context = context,
            root = root,
            create = false
        ) as? RootHandle.TreeRoot ?: return null
        treeChildRegistry.peekTreeChildByReference(
            parent = temporaryRoot.tree,
            reference = pendingUri.toString(),
            includeIncomplete = true
        )?.takeIf { child -> !child.isDirectory }
            ?.let { child ->
                return treeChildRegistry.toDocumentFile(
                    context = context,
                    parent = temporaryRoot.tree,
                    child = child
                )
            }
        treeChildRegistry.peekTreeChildIncludingIncomplete(temporaryRoot.tree, pendingName)
            ?.takeIf { child -> !child.isDirectory && sameTreeDocument(child.documentUri, pendingUri) }
            ?.let { child ->
                return treeChildRegistry.toDocumentFile(
                    context = context,
                    parent = temporaryRoot.tree,
                    child = child
                )
            }
        val cached = treeChildRegistry.cachedTreeChildren(
            context = context,
            parent = temporaryRoot.tree,
            maxCacheAgeMs = 0L
        )
        val child = cached.firstOrNull { candidate ->
            !candidate.isDirectory &&
                candidate.name == pendingName &&
                sameTreeDocument(candidate.documentUri, pendingUri)
        } ?: cached.firstOrNull { candidate ->
            !candidate.isDirectory && sameTreeDocument(candidate.documentUri, pendingUri)
        } ?: return null
        return treeChildRegistry.toDocumentFile(
            context = context,
            parent = temporaryRoot.tree,
            child = child
        )
    }

    internal suspend fun demotePublishedTreeAudioToTemporary(
        context: Context,
        root: RootHandle.TreeRoot,
        audio: StoredEntry,
        pendingName: String,
        temporaryRoot: RootHandle.TreeRoot
    ): StoredEntry? {
        val sourceUri = runCatching { audio.reference.toUri() }.getOrNull() ?: return null
        val backend = safBackend(context)
        val copied = backend.read(StorageReference.SafRef(sourceUri)) { input ->
            val result = backend.writeRecoverable(
                target = StorageTarget.SafTarget(
                    parent = StorageReference.SafRef(temporaryRoot.tree.uri),
                    displayName = pendingName,
                    mimeType = mimeTypeFromName(pendingName, null)
                )
            ) { output ->
                input.copyTo(output, STREAM_COPY_BUFFER_SIZE_BYTES)
            }
            when (result) {
                is StorageWriteResult.Written -> result.stat.toStoredEntryForBackend(null)
                StorageWriteResult.Missing -> throw IOException(
                    "SAF 已发布音频复制源不存在: ${audio.name}"
                )
                StorageWriteResult.OutOfScope -> throw IOException(
                    "SAF 已发布音频复制目标越界: ${audio.name}"
                )
                StorageWriteResult.PermissionLost -> throw SecurityException(
                    "SAF 已发布音频复制权限丢失: ${audio.name}"
                )
                is StorageWriteResult.ProviderFailure -> throw IOException(
                    "SAF 已发布音频复制失败: ${audio.name}",
                    result.error
                )
                is StorageWriteResult.Unsupported -> throw IOException(
                    "SAF 已发布音频复制不支持: ${audio.name}"
                )
            }
        }
        val copiedEntry = when (copied) {
            is StorageLookupResult.Found -> copied.value
            StorageLookupResult.Missing -> return null
            StorageLookupResult.PermissionLost -> throw SecurityException(
                "SAF 已发布音频读权限丢失: ${audio.name}"
            )
            is StorageLookupResult.ProviderFailure -> throw IOException(
                "SAF 已发布音频读取失败: ${audio.name}",
                copied.error
            )
            StorageLookupResult.OutOfScope,
            is StorageLookupResult.Unsupported -> return null
        }
        val deleted = deletion.deleteTrustedReference(
            context,
            TrustedManagedRef(
                reference = StorageReference.SafRef(sourceUri),
                externalReference = sourceUri.toString()
            )
        ).isConfirmedStorageMutation()
        if (!deleted) {
            deletion.deleteTrustedReference(
                context,
                TrustedManagedRef(
                    reference = StorageReference.SafRef(copiedEntry.reference.toUri()),
                    externalReference = copiedEntry.reference
                )
            )
            throw IOException("SAF 已发布音频回退后源清理未确认: ${audio.name}")
        }
        treeChildRegistry.forgetTreeChildName(root.tree, audio.name)
        treeChildRegistry.rememberTreeChild(temporaryRoot.tree, copiedEntry)
        return copiedEntry
    }

    internal fun reconcileExistingTreePromotionTargetLocked(
        context: Context,
        root: RootHandle.TreeRoot,
        refresh: ManagedDownloadTreeChildRegistry.TreeChildrenRefresh,
        targetUri: Uri,
        pendingUri: Uri?,
        pendingName: String,
        pendingParent: DocumentFile?,
        finalName: String,
        expectedSizeBytes: Long,
        fallbackLastModifiedMs: Long
    ): StoredEntry? {
        if (!refresh.isComplete) {
            NPLogger.w(
                TAG,
                "SAF 提升恢复跳过不完整目录枚举，保留 pending 音频: $finalName"
            )
            return null
        }
        val exactTargets = refresh.children.filter { child ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(child.name, finalName)
        }
        if (exactTargets.size != 1) {
            return null
        }
        val exactTarget = exactTargets.single()
        if (
            exactTarget.isDirectory ||
                !sameTreeDocument(exactTarget.documentUri, targetUri) ||
                refresh.children.any { child ->
                    isTreePromotionBackupName(child.name, finalName)
                }
        ) {
            return null
        }
        val sameDocument = pendingUri != null && samePublicationReference(pendingUri.toString(), targetUri.toString())
        val verifiedPublication = !sameDocument && publicationReceipt.isVerifiedAudioPublicationTarget(
            context, root, pendingName, finalName, targetUri.toString(), pendingUri?.toString()
        )
        if (!sameDocument && !verifiedPublication &&
            (pendingUri == null || !publicationReceipt.resumeAudioPublicationCopy(context, root, pendingName, finalName, targetUri.toString(), pendingUri.toString()))
        ) {
            NPLogger.w(TAG, "SAF 目标缺少可验证发布凭据，保留目标和 pending: $finalName")
            return null
        }
        val target = resolveNewTreePromotionDocument(
            context = context,
            parent = root.tree,
            uri = exactTarget.documentUri
        ) ?: return null
        val entry = try {
            // 旧引用可能仍带标签写入前的长度，只有强凭据已确认目标时才能以实际内容为准
            val verifiedSizeBytes = if (pendingUri == null && verifiedPublication) {
                val input = context.contentResolver.openInputStream(targetUri)
                    ?: throw IOException("已确认发布目标暂时不可读: $finalName")
                input.use { ManagedDownloadCommitIo.countInputStreamBytes(it, STREAM_COPY_BUFFER_SIZE_BYTES) }
                    .takeIf { it > 0L } ?: throw IOException("已确认发布目标为空: $finalName")
            } else expectedSizeBytes
            treeFileCommitter.verifiedTreeStoredEntry(
                context = context,
                target = target,
                expectedName = finalName,
                expectedSizeBytes = verifiedSizeBytes,
                fallbackLastModifiedMs = fallbackLastModifiedMs,
                description = finalName
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "SAF 提升恢复目标校验失败，保留目标和 pending: " +
                    "name=$finalName, error=${error.message}",
                error
            )
            return null
        }
        if (pendingUri != null && !sameTreeDocument(pendingUri, target.uri)) {
            val pendingDeleted = deletion.deleteTrustedReference(
                context,
                TrustedManagedRef(
                    reference = StorageReference.SafRef(pendingUri),
                    externalReference = pendingUri.toString()
                )
            ).isConfirmedStorageMutation()
            if (pendingDeleted) {
                treeChildRegistry.forgetTreeChildName(
                    pendingParent ?: root.tree,
                    pendingName
                )
            } else {
                NPLogger.w(
                    TAG,
                    "SAF 提升恢复目标已确认但 pending 清理未确认，保留下次重试: " +
                        "name=$pendingName"
                )
            }
        }
        treeChildRegistry.rememberTreeChild(root.tree, entry)
        NPLogger.d(
            TAG,
            "SAF 提升复用了已提交目标，跳过重复复制: name=$finalName"
        )
        return entry
    }

    internal suspend fun copyPendingTreeAudioWithoutReplacing(
        context: Context,
        root: RootHandle.TreeRoot,
        pending: DocumentFile,
        pendingName: String,
        finalName: String,
        expectedSizeBytes: Long,
        fallbackLastModifiedMs: Long,
        pendingParent: DocumentFile? = null
    ): StoredEntry? {
        val backend = safBackend(context)
        val copied = backend.read(StorageReference.SafRef(pending.uri)) { source ->
            val prepared = ManagedDownloadTreeMutationLocks.withLock(root.tree.uri) {
                prepareTreeAudioPublication(
                    context, root, pending.uri, pendingName, finalName, expectedSizeBytes,
                    fallbackLastModifiedMs, pendingParent
                )
            } ?: return@read null
            prepared.recovered?.let { return@read it }
            val created = requireNotNull(prepared.created)
            // 目标身份已在目录锁内确认，同目标由 publication lock 串行
            // 大文件复制和完整哈希不应阻塞同目录中其它歌曲的写入
            try {
                publicationReceipt.recordAudioPublicationTarget(
                    context, root,
                    StoredEntry(pendingName, pending.uri.toString(), pending.uri.toString(), null, expectedSizeBytes, fallbackLastModifiedMs),
                    created.uri.toString(), targetName = finalName
                )
                val output = context.contentResolver.openOutputStream(created.uri, "w")
                    ?: throw IOException("SAF final 音频不可写: $finalName")
                output.use { target ->
                    val copiedBytes = source.copyTo(target, STREAM_COPY_BUFFER_SIZE_BYTES)
                    if (copiedBytes != expectedSizeBytes) {
                        throw IOException(
                            "SAF pending 音频复制长度不匹配: $pendingName, " +
                                "expected=$expectedSizeBytes, actual=$copiedBytes"
                        )
                    }
                }
                val entry = treeFileCommitter.verifiedTreeStoredEntry(
                    context = context,
                    target = created,
                    expectedName = finalName,
                    expectedSizeBytes = expectedSizeBytes,
                    fallbackLastModifiedMs = fallbackLastModifiedMs,
                    description = finalName
                )
                if (!publicationReceipt.isVerifiedAudioPublicationTarget(context, root, pendingName, finalName, created.uri.toString(), pending.uri.toString())) {
                    throw IOException("SAF 发布目标内容凭据校验失败: $finalName")
                }
                val pendingDeleted = deletion.deleteTrustedReference(
                    context,
                    TrustedManagedRef(
                        reference = StorageReference.SafRef(pending.uri),
                        externalReference = pending.uri.toString()
                    )
                ).isConfirmedStorageMutation()
                if (pendingDeleted) {
                    treeChildRegistry.forgetTreeChildName(
                        pendingParent ?: root.tree,
                        pendingName
                    )
                } else {
                    NPLogger.w(TAG, "音频已提升但 pending 文件清理失败: $pendingName")
                }
                treeChildRegistry.rememberTreeChild(root.tree, entry)
                entry
            } catch (error: Throwable) {
                discardNewTreePromotionTarget(context, root.tree, finalName, created.uri)
                throw error
            }
        }
        return when (copied) {
            is StorageLookupResult.Found -> copied.value
            StorageLookupResult.Missing -> throw IOException(
                "SAF pending 音频在提升时不存在: $pendingName"
            )
            StorageLookupResult.PermissionLost -> throw SecurityException(
                "SAF pending 音频提升时权限丢失: $pendingName"
            )
            is StorageLookupResult.ProviderFailure -> {
                if (copied.error is SecurityException) {
                    throw copied.error
                }
                throw IOException("SAF pending 音频提升时读取失败: $pendingName", copied.error)
            }
            StorageLookupResult.OutOfScope,
            is StorageLookupResult.Unsupported -> throw IOException(
                "SAF pending 音频提升时不可读: $pendingName"
            )
        }
    }

    private fun refreshAndReconcileExistingTarget(
        context: Context,
        root: RootHandle.TreeRoot,
        pendingUri: Uri,
        pendingName: String,
        finalName: String,
        expectedSizeBytes: Long,
        fallbackLastModifiedMs: Long,
        pendingParent: DocumentFile?
    ): StoredEntry? {
        val refreshed = treeChildRegistry.treeChildrenForWrite(context, root.tree)
        val exactTarget = refreshed.children.singleOrNull { child ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(child.name, finalName)
        }
            ?: return null
        return reconcileExistingTreePromotionTargetLocked(
            context = context,
            root = root,
            refresh = refreshed,
            targetUri = exactTarget.documentUri,
            pendingUri = pendingUri,
            pendingName = pendingName,
            pendingParent = pendingParent,
            finalName = finalName,
            expectedSizeBytes = expectedSizeBytes,
            fallbackLastModifiedMs = fallbackLastModifiedMs
        )
    }

    private fun prepareTreeAudioPublication(
        context: Context,
        root: RootHandle.TreeRoot,
        pendingUri: Uri,
        pendingName: String,
        finalName: String,
        expectedSizeBytes: Long,
        fallbackLastModifiedMs: Long,
        pendingParent: DocumentFile?
    ): PreparedTreeAudioPublication? {
        val beforeCreate = treeChildRegistry.peekTreeChildren(root.tree)?.let { children ->
            ManagedDownloadTreeChildRegistry.TreeChildrenRefresh(
                children = children.toList(),
                isComplete = true
            )
        } ?: treeChildRegistry.treeChildrenForWrite(context, root.tree)
        val recovered = beforeCreate.children.singleOrNull { child ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(child.name, finalName)
        }
            ?.let { existingTarget ->
                reconcileExistingTreePromotionTargetLocked(
                    context = context,
                    root = root,
                    refresh = beforeCreate,
                    targetUri = existingTarget.documentUri,
                    pendingUri = pendingUri,
                    pendingName = pendingName,
                    pendingParent = pendingParent,
                    finalName = finalName,
                    expectedSizeBytes = expectedSizeBytes,
                    fallbackLastModifiedMs = fallbackLastModifiedMs
                )
            }
        if (recovered != null) {
            return PreparedTreeAudioPublication(recovered = recovered)
        }
        if (!canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = beforeCreate.isComplete,
                existingNames = beforeCreate.children.map(QueriedTreeChild::name),
                targetName = finalName
            )
        ) {
            NPLogger.w(
                TAG,
                "SAF 提升目标不可安全创建，保留 pending 音频: $finalName"
            )
            return null
        }
        val existingDocumentUris = beforeCreate.children.map(QueriedTreeChild::documentUri)
        val createdUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                root.tree.uri,
                ManagedDownloadTreeNaming.documentCreateMimeType(
                    finalName,
                    mimeTypeFromName(finalName, null)
                ),
                finalName
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: UnsupportedOperationException) {
            NPLogger.w(TAG, "SAF 不支持无覆写提升创建: $finalName", error)
            return null
        } catch (error: Throwable) {
            throw IOException("SAF 无覆写提升创建失败: $finalName", error)
        }
        if (createdUri == null) {
            val recoveredAfterCollision = refreshAndReconcileExistingTarget(
                context, root, pendingUri, pendingName, finalName, expectedSizeBytes, fallbackLastModifiedMs, pendingParent
            )
            return recoveredAfterCollision?.let { recoveredEntry ->
                PreparedTreeAudioPublication(recovered = recoveredEntry)
            }
        }
        val created = resolveNewTreePromotionDocument(
            context = context,
            parent = root.tree,
            uri = createdUri
        )
        if (created == null) {
            if (existingDocumentUris.none { uri -> sameTreeDocument(uri, createdUri) }) {
                discardNewTreePromotionTarget(context, root.tree, finalName, createdUri)
            }
            return null
        }
        if (existingDocumentUris.any { uri -> sameTreeDocument(uri, created.uri) }) {
            NPLogger.w(TAG, "SAF 提升创建返回已有文件，保留 pending 音频: $finalName")
            return null
        }
        if (created.isDirectory) {
            discardNewTreePromotionTarget(context, root.tree, finalName, created.uri)
            NPLogger.w(TAG, "SAF 提升创建了目录而非音频文件: $finalName")
            return null
        }
        if (!ManagedDownloadTreeNaming.isExactTreeStoredName(created.name, finalName)) {
            discardNewTreePromotionTarget(context, root.tree, created.name ?: finalName, created.uri)
            val recoveredAfterCollision = refreshAndReconcileExistingTarget(
                context, root, pendingUri, pendingName, finalName, expectedSizeBytes, fallbackLastModifiedMs, pendingParent
            )
            if (recoveredAfterCollision != null) {
                return PreparedTreeAudioPublication(
                    recovered = recoveredAfterCollision
                )
            }
            NPLogger.w(
                TAG,
                "SAF 提升创建返回非目标名称，保留 pending 音频: " +
                    "expected=$finalName, actual=${created.name}"
            )
            return null
        }
        // createDocument 返回新文档身份，且上面已经核对 Provider 实际保存的名称
        // 同一目标由 publication lock 串行，避免在每首歌发布时再次枚举整个根目录
        return PreparedTreeAudioPublication(created = created)
    }

    internal fun discardNewTreePromotionTarget(
        context: Context,
        parent: DocumentFile,
        childName: String,
        uri: Uri
    ) {
        val deleted = deletion.deleteTrustedReference(
            context,
            TrustedManagedRef(
                reference = StorageReference.SafRef(uri),
                externalReference = uri.toString()
            )
        ).isConfirmedStorageMutation()
        if (!deleted) {
            NPLogger.w(TAG, "SAF 提升临时目标清理失败: $childName")
        } else {
            treeChildRegistry.forgetTreeChildName(parent, childName)
        }
        snapshotPublication.invalidateSnapshotCache(context)
    }

    internal fun renameTreeDocumentWithoutReplacing(
        context: Context,
        parent: DocumentFile,
        document: DocumentFile?,
        finalName: String
    ): DocumentFile? {
        if (document == null) return null
        val backend = safBackend(context)
        return ManagedDownloadTreeMutationLocks.withLock(parent.uri) {
            val refresh = treeChildRegistry.treeChildrenForWrite(context, parent)
            if (!canCreateTreePromotionTargetWithoutReplacing(
                    enumerationComplete = refresh.isComplete,
                    existingNames = refresh.children.map(QueriedTreeChild::name),
                    targetName = finalName
                )
            ) {
                NPLogger.w(
                    TAG,
                    "SAF 重命名目标不可安全创建，保留源文件: $finalName"
                )
                return@withLock null
            }
            when (val result = runBlocking(Dispatchers.IO) {
                backend.rename(
                    reference = TrustedManagedRef(
                        reference = StorageReference.SafRef(document.uri),
                        externalReference = document.uri.toString()
                    ),
                    displayName = finalName
                )
            }) {
                is moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.Renamed -> {
                    val renamedUri = (result.stat.reference as? StorageReference.SafRef)?.uri
                        ?: return@withLock null
                    DocumentFile.fromSingleUri(context, renamedUri)
                }
                moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.Missing -> null
                moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.PermissionLost -> {
                    throw SecurityException("SAF 重命名权限丢失: ${document.uri}")
                }
                is moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.ProviderFailure -> {
                    throw result.error
                }
                moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.OutOfScope,
                is moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult.Unsupported -> null
            }
        }
    }

    internal fun resolvePendingTreeDocument(
        context: Context,
        parent: DocumentFile,
        uri: Uri
    ): DocumentFile? {
        val direct = DocumentFile.fromSingleUri(context, uri) ?: return null
        return treeChildRegistry.toTreeDocumentFile(
            context = context,
            parent = parent,
            child = direct
        ) ?: direct
    }

    internal fun resolveNewTreePromotionDocument(
        context: Context,
        parent: DocumentFile,
        uri: Uri
    ): DocumentFile? {
        return DocumentFile.fromSingleUri(context, uri)
            ?.let { document ->
                treeChildRegistry.toTreeDocumentFile(
                    context = context,
                    parent = parent,
                    child = document
                ) ?: document
            }
    }


}

internal fun resolvePendingTreeAudioPromotionExpectedSize(
    reportedSizeBytes: Long?,
    countedSizeBytes: Long?
): Long? {
    return countedSizeBytes?.takeIf { size -> size > 0L }
        ?: reportedSizeBytes?.takeIf { size -> size > 0L }
}

internal fun canCreateTreePromotionTargetWithoutReplacing(
    enumerationComplete: Boolean,
    existingNames: Collection<String>,
    targetName: String
): Boolean {
    return canCreateTreePromotionTargetWithoutReplacingImpl(enumerationComplete, existingNames, targetName)
}

internal fun canCreateTreePromotionTargetWithoutReplacingImpl(
    enumerationComplete: Boolean,
    existingNames: Collection<String>,
    targetName: String
): Boolean {
    if (!enumerationComplete) return false
    return existingNames.none { actualName ->
        ManagedDownloadTreeNaming.isExactTreeStoredName(actualName, targetName) ||
            isTreePromotionBackupName(actualName, targetName)
    }
}

internal suspend fun resolveCurrentTreePendingAudioSize(
    backend: StorageBackend,
    reference: StorageReference.SafRef,
    reportedSizeBytes: Long?,
    description: String
): Long {
    val countedSizeBytes = when (val read = backend.read(reference) { input ->
        ManagedDownloadCommitIo.countInputStreamBytes(
            input,
            STREAM_COPY_BUFFER_SIZE_BYTES
        )
    }) {
        is StorageLookupResult.Found -> read.value
        StorageLookupResult.Missing -> throw IOException(
            "SAF pending 音频在提升前不存在: $description"
        )
        StorageLookupResult.PermissionLost -> throw SecurityException(
            "SAF pending 音频提升前权限丢失: $description"
        )
        is StorageLookupResult.ProviderFailure -> throw IOException(
            "SAF pending 音频提升前读回失败: $description",
            read.error
        )
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.Unsupported -> throw IOException(
            "SAF pending 音频提升前不可读: $description"
        )
    }
    val expectedSizeBytes = resolvePendingTreeAudioPromotionExpectedSize(
        reportedSizeBytes = reportedSizeBytes,
        countedSizeBytes = countedSizeBytes
    ) ?: throw IOException("SAF pending 音频提升前为空: $description")
    if (reportedSizeBytes != null && reportedSizeBytes != countedSizeBytes) {
        NPLogger.w(
            TAG,
            "SAF pending 音频报告大小与读回大小不一致，使用读回值: " +
                "$description, reported=$reportedSizeBytes, counted=$countedSizeBytes"
        )
    }
    return expectedSizeBytes
}

internal fun isTreePromotionBackupName(actualName: String, targetName: String): Boolean {
    val directBackupName = ".${targetName}.backup"
    if (ManagedDownloadTreeNaming.isExactTreeStoredName(actualName, directBackupName)) {
        return true
    }
    if (!actualName.startsWith('.') || !actualName.endsWith(".backup", ignoreCase = true)) {
        return false
    }
    val baseWithIdentifier = actualName
        .drop(1)
        .dropLast(".backup".length)
    val separatorIndex = baseWithIdentifier.lastIndexOf('.')
    if (separatorIndex <= 0) {
        return false
    }
    val backedUpName = baseWithIdentifier.substring(0, separatorIndex)
    if (!ManagedDownloadTreeNaming.isExactTreeStoredName(backedUpName, targetName)) {
        return false
    }
    val identifier = baseWithIdentifier.substring(separatorIndex + 1)
    return runCatching { UUID.fromString(identifier) }.isSuccess
}

internal fun sameTreeDocument(first: Uri, second: Uri): Boolean {
    if (first == second) return true
    val firstId = treeDocumentIdOrNull(first)
    val secondId = treeDocumentIdOrNull(second)
    return firstId != null && firstId == secondId
}

internal fun treeDocumentIdOrNull(uri: Uri): String? {
    return try {
        DocumentsContract.getDocumentId(uri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
}
