package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadTreeFileCommitter
import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import android.system.Os
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageStat
import android.system.OsConstants
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.StandardOpenOption
import moe.ouom.neriplayer.core.download.storage.STREAM_COPY_BUFFER_SIZE_BYTES

internal class ManagedDownloadStorageAudioPromotion(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val treeAudioPromotion: ManagedDownloadStorageTreeAudioPromotion,
    private val safBackend: (Context) -> StorageBackend,
    private val treeFileCommitter: ManagedDownloadTreeFileCommitter
) {
    internal suspend fun promotePendingAudio(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        finalAudioName: String = audio.logicalName
    ): StoredEntry? {
        if (!audio.isPendingAudioWrite) return audio
        val finalName = finalAudioName.takeIf(String::isNotBlank)
            ?.takeIf { candidate ->
                isPendingAudioPromotionFinalNameCandidate(
                    requestedName = audio.logicalName,
                    candidateName = candidate
                )
            }
            ?: return null
        return when (root) {
            is RootHandle.FileRoot -> promotePendingFile(context, root, audio, finalName)

            is RootHandle.TreeRoot -> audioPublicationLocks[
                ("${root.tree.uri}|${ManagedDownloadTreeNaming.canonicalLookupName(finalName)}"
                    .hashCode() and Int.MAX_VALUE) % audioPublicationLocks.size
            ].withLock {
                val pendingUri = audio.reference.toUri()
                val pendingBackend = safBackend(context)
                val initialPendingReference = StorageReference.SafRef(pendingUri)
                val pendingStat = pendingBackend.stat(initialPendingReference)
                val rootChildren = treeChildRegistry.peekTreeChildren(root.tree)
                    ?: treeChildRegistry.cachedTreeChildren(
                        context = context,
                        parent = root.tree,
                        maxCacheAgeMs = TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
                    )
                val pendingIsDirectRootChild = treeChildRegistry.peekTreeChildByReference(
                    parent = root.tree,
                    reference = pendingUri.toString()
                )?.isDirectory == false
                val exactNamedTarget = treeChildRegistry.peekTreeChild(root.tree, finalName)
                    ?.takeIf { child -> !child.isDirectory }
                val exactTargetCandidates = exactNamedTarget?.let(::listOf) ?: rootChildren.filter { child ->
                    !child.isDirectory &&
                        ManagedDownloadTreeNaming.isExactTreeStoredName(child.name, finalName)
                }
                val hasPromotionBackup = exactTargetCandidates.isNotEmpty() && rootChildren.any { child ->
                    isTreePromotionBackupName(child.name, finalName)
                }
                if (exactTargetCandidates.size == 1 && !hasPromotionBackup) {
                    val expectedRecoverySizeBytes = when (pendingStat) {
                        is StorageLookupResult.Found -> {
                            pendingStat.value
                                .takeUnless(StorageStat::isDirectory)
                                ?.let {
                                    resolveCurrentTreePendingAudioSize(
                                        backend = pendingBackend,
                                        reference = initialPendingReference,
                                        reportedSizeBytes = pendingStat.value.sizeBytes,
                                        description = audio.name
                                    )
                                }
                        }

                        StorageLookupResult.Missing -> audio.sizeBytes.takeIf { it > 0L }
                        StorageLookupResult.PermissionLost,
                        is StorageLookupResult.ProviderFailure,
                        StorageLookupResult.OutOfScope,
                        is StorageLookupResult.Unsupported -> null
                    }
                    if (expectedRecoverySizeBytes != null) {
                        val recoveryPendingUri = (pendingStat as? StorageLookupResult.Found)
                            ?.value
                            ?.takeUnless(StorageStat::isDirectory)
                            ?.let { pendingUri }
                        val recoveryPendingParent = if (pendingIsDirectRootChild) {
                            root.tree
                        } else {
                            (temporaryRoot.resolveTemporaryRoot(context, root, create = false)
                                as? RootHandle.TreeRoot)?.tree
                        }
                        val recovered = ManagedDownloadTreeMutationLocks.withLock(root.tree.uri) {
                            val refreshed = treeChildRegistry.treeChildrenForWrite(
                                context,
                                root.tree
                            )
                            treeAudioPromotion.reconcileExistingTreePromotionTargetLocked(
                                context = context,
                                root = root,
                                refresh = refreshed,
                                targetUri = exactTargetCandidates.single().documentUri,
                                pendingUri = recoveryPendingUri,
                                pendingName = audio.name,
                                pendingParent = recoveryPendingParent,
                                finalName = finalName,
                                expectedSizeBytes = expectedRecoverySizeBytes,
                                fallbackLastModifiedMs = System.currentTimeMillis()
                            )
                        }
                        if (recovered != null) {
                            return recovered
                        }
                    }
                }
                finishTreeAudioPromotion(
                    context, root, audio, finalName, pendingUri, pendingBackend, pendingStat, pendingIsDirectRootChild
                )
            }
        }
    }

    private suspend fun promotePendingFile(
        context: Context,
        root: RootHandle.FileRoot,
        audio: StoredEntry,
        finalName: String
    ): StoredEntry? {
        val pendingFile = File(audio.reference)
        if (pendingFile.isFile && pendingFile.length() <= 0L) {
            throw IOException("pending 音频为空，停止发布: ${audio.name}")
        }
        val pendingRoot = pendingFile.parentFile
            ?.takeIf { it.isDirectory }
            ?: root.dir
        val target = File(root.dir, finalName)
        val lock = audioPublicationLocks[(target.absolutePath.hashCode() and Int.MAX_VALUE) % audioPublicationLocks.size]
        return lock.withLock {
            if (target.exists()) {
                if (!publicationReceipt.isVerifiedAudioPublicationTarget(context, root, audio.name, finalName, target.absolutePath, audio.reference) &&
                    !publicationReceipt.resumeAudioPublicationCopy(context, root, audio.name, finalName, target.absolutePath, audio.reference)
                ) {
                    throw IOException("下载目标缺少可验证的发布凭据，保留目标和 pending: $finalName")
                }
                deletePendingFileAndConfirm(pendingFile)?.let { throw IOException("已确认发布目标但 pending 清理失败", it) }
                target.toStoredEntry()
            } else if (!pendingFile.isFile) {
                null
            } else {
                publicationReceipt.markAudioPublicationPending(context, root, audio, finalName)
                promoteFileTargetWithoutReplacement(
                    pending = File(pendingRoot, audio.name), target = target, displayName = finalName,
                    onTargetCreated = { descriptor ->
                        val identity = Os.fstat(descriptor).let { "${it.st_dev}:${it.st_ino}" }
                        publicationReceipt.recordAudioPublicationTarget(context, root, audio, target.absolutePath, identity, finalName)
                    },
                    verifyCommittedTarget = { publicationReceipt.isVerifiedAudioPublicationTarget(context, root, audio.name, finalName, it.absolutePath, audio.reference) }
                )
                target.toStoredEntry()
            }
        }

    }

    private suspend fun finishTreeAudioPromotion(
        context: Context,
        root: RootHandle.TreeRoot,
        audio: StoredEntry,
        finalName: String,
        pendingUri: Uri,
        pendingBackend: StorageBackend,
        pendingStat: StorageLookupResult<StorageStat>,
        pendingIsDirectRootChild: Boolean
    ): StoredEntry? {
        val pending = when (pendingStat) {
            is StorageLookupResult.Found -> pendingStat.value
                .takeUnless(StorageStat::isDirectory)
                ?.let {
                    if (pendingIsDirectRootChild) {
                        treeAudioPromotion.resolvePendingTreeDocument(
                            context = context,
                            parent = root.tree,
                            uri = pendingUri
                        )
                    } else {
                        treeAudioPromotion.resolvePendingTemporaryTreeDocument(
                            context = context,
                            root = root,
                            pendingUri = pendingUri,
                            pendingName = audio.name
                        )
                    }
                }
            StorageLookupResult.Missing -> null
            StorageLookupResult.PermissionLost -> throw SecurityException(
                "SAF pending 音频权限丢失: ${audio.name}"
            )
            is StorageLookupResult.ProviderFailure -> throw pendingStat.error
            StorageLookupResult.OutOfScope,
            is StorageLookupResult.Unsupported -> null
        }
            ?: treeChildRegistry.cachedTreeChildren(
                context = context,
                parent = root.tree,
                maxCacheAgeMs = 0L
            ).firstOrNull { child ->
                !child.isDirectory && child.name == audio.name
            }?.let { child ->
                treeChildRegistry.toDocumentFile(context, root.tree, child)
            }
            ?: return null
        val pendingReference = StorageReference.SafRef(pending.uri)
        val pendingSizeStat = if (pending.uri == pendingUri) {
            pendingStat
        } else {
            pendingBackend.stat(pendingReference)
        }
        val pendingReportedSizeBytes = (pendingSizeStat as? StorageLookupResult.Found)
            ?.value
            ?.sizeBytes
        val committedAtMs = System.currentTimeMillis()
        // 标签回写会改变长度，提升必须重新核查当前 pending 内容
        val expectedSizeBytes = resolveCurrentTreePendingAudioSize(
                backend = pendingBackend,
                reference = pendingReference,
                reportedSizeBytes = pendingReportedSizeBytes,
                description = audio.name
            )
        val treePending = if (pendingIsDirectRootChild) {
            treeChildRegistry.toTreeDocumentFile(
                context = context,
                parent = root.tree,
                child = pending
            )
        } else {
            pending
        }
        val renamedDocument = if (pendingIsDirectRootChild) {
            treeAudioPromotion.renameTreeDocumentWithoutReplacing(
                context = context,
                parent = root.tree,
                document = treePending,
                finalName = finalName
            )
        } else {
            null
        }
        if (renamedDocument != null) {
            return verifyRenamedTreeAudio(context, root, audio, renamedDocument, finalName, expectedSizeBytes, committedAtMs)
        }
        val resolvedPendingAudio = audio.copy(
            reference = pending.uri.toString(),
            mediaUri = pending.uri.toString(),
            localFilePath = null,
            sizeBytes = expectedSizeBytes,
            sizeKnown = true
        )
        publicationReceipt.markAudioPublicationPending(context, root, resolvedPendingAudio, finalName)
        return treeAudioPromotion.copyPendingTreeAudioWithoutReplacing(
            context = context,
            root = root,
            pending = treePending ?: pending,
            pendingName = audio.name,
            finalName = finalName,
            expectedSizeBytes = expectedSizeBytes,
            fallbackLastModifiedMs = committedAtMs,
            pendingParent = if (pendingIsDirectRootChild) {
                root.tree
            } else {
                (temporaryRoot.resolveTemporaryRoot(context, root, create = false)
                    as? RootHandle.TreeRoot)?.tree
            }
        )
    }

    private fun verifyRenamedTreeAudio(
        context: Context,
        root: RootHandle.TreeRoot,
        audio: StoredEntry,
        renamedDocument: DocumentFile,
        finalName: String,
        expectedSizeBytes: Long,
        committedAtMs: Long
    ): StoredEntry {
        val renamedTarget = treeChildRegistry.toTreeDocumentFileOrEnumerated(
            context = context,
            parent = root.tree,
            child = renamedDocument
        ) ?: renamedDocument
        return treeFileCommitter.verifiedTreeStoredEntry(
            context = context,
            target = renamedTarget,
            expectedName = finalName,
            expectedSizeBytes = expectedSizeBytes,
            fallbackLastModifiedMs = committedAtMs,
            description = finalName
        ).also {
            treeChildRegistry.forgetTreeChildName(root.tree, audio.name)
            treeChildRegistry.rememberTreeChild(root.tree, it)
        }
    }
}

internal fun promoteFileTargetWithoutReplacement(
    pending: File,
    target: File,
    displayName: String,
    onTargetCreated: ((FileDescriptor) -> Unit)? = null,
    verifyCommittedTarget: ((File) -> Boolean)? = null
) {
    if (!pending.isFile || pending.length() <= 0L) {
        throw IOException("pending 音频为空或不存在，保留待发布文件: $displayName")
    }
    if (target.exists()) throw IOException("下载目标已存在，保留 pending 文件: $displayName")
    try {
        // CREATE_NEW/O_EXCL 把占位和打开文件合成一个动作，不能用 ATOMIC_MOVE 覆盖后到的文件
        if (onTargetCreated != null) {
            val descriptor = Os.open(target.absolutePath, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
            FileOutputStream(descriptor).use { output ->
                val identity = Os.fstat(descriptor).let { "${it.st_dev}:${it.st_ino}" }
                try {
                    onTargetCreated(descriptor)
                } catch (error: Throwable) {
                    // 凭据未保存时只清理本次独占创建的 inode，避免留下无法恢复的空目标
                    if (runCatching { publicationFileIdentity(target.absolutePath) }.getOrNull() == identity) {
                        if (!target.delete() && target.exists()) {
                            error.addSuppressed(IOException("发布凭据失败后无法清理新目标: $displayName"))
                        }
                    }
                    throw error
                }
                pending.inputStream().use { it.copyTo(output, STREAM_COPY_BUFFER_SIZE_BYTES) }
                output.fd.sync()
                if (publicationFileIdentity(target.absolutePath) != identity) throw IOException("发布目标身份发生变化: $displayName")
            }
        } else {
            FileChannel.open(target.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                pending.inputStream().use { it.copyTo(Channels.newOutputStream(output), STREAM_COPY_BUFFER_SIZE_BYTES) }
                output.force(true)
            }
        }
        val identical = verifyCommittedTarget?.invoke(target)
            ?: pending.inputStream().use { source -> target.inputStream().use { equalAudioStreams(source, it) } }
        if (!identical) throw IOException("发布目标内容未确认，保留 pending 文件: $displayName")
        deletePendingFileAndConfirm(pending)?.let { throw IOException("发布完成但 pending 清理未确认: $displayName", it) }
    } catch (error: FileAlreadyExistsException) {
        throw IOException("下载目标已存在，保留 pending 文件: $displayName", error)
    } catch (error: Exception) {
        throw IOException("无法提交下载文件，保留恢复凭据: $displayName", error)
    }
}

internal fun deletePendingFileAndConfirm(pending: File): Throwable? {
    return try {
        when {
            !pending.exists() -> null
            !pending.isFile -> IllegalStateException(
                "pending 音频不是普通文件: ${pending.name}"
            )
            !pending.delete() && pending.exists() -> IllegalStateException(
                "pending 音频删除未确认: ${pending.name}"
            )
            pending.exists() -> IllegalStateException(
                "pending 音频删除后仍存在: ${pending.name}"
            )
            else -> null
        }
    } catch (error: Throwable) {
        error
    }
}
