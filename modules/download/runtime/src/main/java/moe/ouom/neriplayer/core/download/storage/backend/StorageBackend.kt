package moe.ouom.neriplayer.core.download.storage.backend

import moe.ouom.neriplayer.data.model.download.storage.StorageCapabilities
import moe.ouom.neriplayer.data.model.download.storage.StorageConfidence
import moe.ouom.neriplayer.data.model.download.storage.StorageDirectorySnapshot
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult
import moe.ouom.neriplayer.data.model.download.storage.StorageStat
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.database.Cursor
import java.io.File
import java.io.FileOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.WeakHashMap
import java.util.LinkedHashMap
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceGuard
import moe.ouom.neriplayer.core.download.storage.SAF_PARENT_DOCUMENT_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.STREAM_COPY_BUFFER_SIZE_BYTES
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.common.logging.NPLogger

internal class FileStorageBackend(
    private val root: File
) : StorageBackend {
    override suspend fun list(directory: StorageReference): StorageDirectorySnapshot = withContext(Dispatchers.IO) {
        val resolved = resolve(directory) ?: return@withContext StorageDirectorySnapshot(
            entries = emptyList(),
            confidence = if (directory is StorageReference.FileRef) {
                StorageConfidence.OutOfScope
            } else {
                StorageConfidence.ProviderFailure(
                    IllegalArgumentException("file reference required")
                )
            }
        )
        if (!resolved.exists()) {
            return@withContext StorageDirectorySnapshot(emptyList(), StorageConfidence.Missing)
        }
        if (!resolved.isDirectory) {
            return@withContext StorageDirectorySnapshot(emptyList(), StorageConfidence.Complete)
        }
        val children = try {
            resolved.listFiles()
        } catch (error: Throwable) {
            return@withContext StorageDirectorySnapshot(
                entries = emptyList(),
                confidence = StorageConfidence.ProviderFailure(error)
            )
        } ?: return@withContext StorageDirectorySnapshot(
            entries = emptyList(),
            confidence = StorageConfidence.ProviderFailure(
                IllegalStateException("file list failed")
            )
        )
        StorageDirectorySnapshot(
            entries = children.map(::toStat),
            confidence = StorageConfidence.Complete
        )
    }

    override suspend fun stat(reference: StorageReference): StorageLookupResult<StorageStat> = withContext(Dispatchers.IO) {
        val fileReference = reference as? StorageReference.FileRef
            ?: return@withContext StorageLookupResult.Unsupported("file reference required")
        val file = resolve(fileReference)
            ?: return@withContext StorageLookupResult.OutOfScope
        if (!file.exists()) StorageLookupResult.Missing
        else StorageLookupResult.Found(toStat(file))
    }

    override suspend fun <T> read(
        reference: StorageReference,
        block: suspend (InputStream) -> T
    ): StorageLookupResult<T> = withContext(Dispatchers.IO) {
        val fileReference = reference as? StorageReference.FileRef
            ?: return@withContext StorageLookupResult.Unsupported("file reference required")
        val file = resolve(fileReference)
            ?: return@withContext StorageLookupResult.OutOfScope
        if (!file.isFile) return@withContext StorageLookupResult.Missing
        return@withContext try {
            val value = file.inputStream().use { input ->
                block(input)
            }
            StorageLookupResult.Found(value)
        } catch (error: CancellationException) {
            throw error
        } catch (error: StorageReadBlockFailure) {
            throw error
        } catch (error: Throwable) {
            StorageLookupResult.ProviderFailure(error)
        }
    }

    override suspend fun writeRecoverable(
        target: StorageTarget,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult = withContext(Dispatchers.IO) {
        val fileTarget = target as? StorageTarget.FileTarget
            ?: return@withContext StorageWriteResult.Unsupported("file backend target")
        val targetFile = resolve(StorageReference.FileRef(fileTarget.logicalPath))
            ?: return@withContext StorageWriteResult.OutOfScope
        if (targetFile.isDirectory) {
            return@withContext StorageWriteResult.Unsupported("file target required")
        }
        val parent = targetFile.parentFile
            ?: return@withContext StorageWriteResult.ProviderFailure(
                IllegalStateException("file target parent required")
            )
        return@withContext FileStorageMutationLocks.withTargetLock(targetFile) {
            var temporary: File? = null
            var temporaryLease: ManagedTemporaryWriteLease? = null
            try {
                parent.mkdirs()
                val managedTemporary = ManagedTemporaryWriteArtifacts.createFile(
                    target = fileTarget,
                    parent = parent
                )
                val temporaryFile = managedTemporary.file
                temporary = temporaryFile
                temporaryLease = managedTemporary.lease
                FileOutputStream(temporaryFile).use { output ->
                    val guardedOutput = DownloadStorageSpaceGuard.global.guardOutput(
                        output = output,
                        root = parent,
                        ownerKey = "storage-write:${temporaryFile.absolutePath}",
                        expectedAdditionalBytes = null
                    )
                    guardedOutput.use { guarded ->
                        writer(guarded)
                        guarded.flush()
                        // 受保护流仍然打开时同步文件描述符，确保提交前内容已落盘
                        output.fd.sync()
                    }
                }
                replaceFileAtomically(temporaryFile, targetFile)
                StorageWriteResult.Written(toStat(targetFile))
            } catch (error: CancellationException) {
                temporary?.let { file -> cleanupTemporaryFileWriteCancellation(file, error) }
                throw error
            } catch (error: Throwable) {
                temporary?.let { file -> cleanupTemporaryFileWriteFailure(file, error) }
                    ?: StorageWriteResult.ProviderFailure(error)
            } finally {
                temporaryLease?.close()
            }
        }
    }.logWriteFailure(target)

    override suspend fun delete(reference: TrustedManagedRef): StorageMutationResult = withContext(Dispatchers.IO) {
        val fileReference = reference.reference as? StorageReference.FileRef
            ?: return@withContext StorageMutationResult.Unsupported("file reference required")
        val file = resolve(fileReference)
            ?: return@withContext StorageMutationResult.OutOfScope
        FileStorageMutationLocks.withTargetLock(file) {
            if (!file.exists()) StorageMutationResult.Missing
            else if (file.deleteRecursively()) StorageMutationResult.Deleted
            else StorageMutationResult.ProviderFailure(IllegalStateException("delete failed"))
        }
    }

    override suspend fun rename(
        reference: TrustedManagedRef,
        displayName: String
    ): StorageRenameResult = withContext(Dispatchers.IO) {
        val fileReference = reference.reference as? StorageReference.FileRef
            ?: return@withContext StorageRenameResult.Unsupported("file reference required")
        if (displayName.isBlank() || displayName == "." || displayName == "..") {
            return@withContext StorageRenameResult.Unsupported("valid file name required")
        }
        val source = resolve(fileReference)
            ?: return@withContext StorageRenameResult.OutOfScope
        val target = File(source.parentFile, displayName)
        return@withContext FileStorageMutationLocks.withTargetLocks(source, target) {
            try {
                if (!source.exists()) {
                    return@withTargetLocks StorageRenameResult.Missing
                }
                if (target.exists() && target.canonicalFile != source.canonicalFile) {
                    return@withTargetLocks StorageRenameResult.ProviderFailure(
                        IllegalStateException("rename target already exists")
                    )
                }
                if (!source.renameTo(target)) {
                    StorageRenameResult.ProviderFailure(
                        IllegalStateException("file rename was not confirmed")
                    )
                } else {
                    StorageRenameResult.Renamed(toStat(target))
                }
            } catch (_: SecurityException) {
                StorageRenameResult.PermissionLost
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                StorageRenameResult.ProviderFailure(error)
            }
        }
    }.logRenameFailure(reference, displayName)

    override suspend fun capabilities(reference: StorageReference): StorageCapabilities =
        if (reference is StorageReference.FileRef && resolve(reference) != null) {
            StorageCapabilities(
                canRead = true,
                canWrite = true,
                canCreate = true,
                canDelete = true,
                canRename = true,
                canMove = true,
                canCopy = true,
                hasReliableSize = true,
                hasReliableLastModified = true
            )
        } else {
            emptyStorageCapabilities()
        }

    private fun resolve(reference: StorageReference): File? {
        val fileReference = reference as? StorageReference.FileRef ?: return null
        val candidate = File(root, fileReference.logicalPath)
        val basePath = runCatching { root.canonicalPath }.getOrNull() ?: return null
        val candidatePath = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        return candidate.takeIf {
            candidatePath == basePath || candidatePath.startsWith("$basePath${File.separator}")
        }
    }

    private fun toStat(file: File): StorageStat = StorageStat(
        reference = StorageReference.FileRef(file.relativeTo(root).path),
        displayName = file.name,
        sizeBytes = file.length().takeIf { file.isFile },
        lastModifiedMs = file.lastModified().takeIf { it > 0L },
        isDirectory = file.isDirectory
    )

    private fun cleanupTemporaryFileWriteFailure(
        temporary: File,
        initialError: Throwable
    ): StorageWriteResult {
        val cleanupError = deleteTemporaryFileAndConfirm(temporary)
            ?: return StorageWriteResult.ProviderFailure(initialError)
        val combinedError = IllegalStateException(
            "文件临时写入文件未能确认删除: ${temporary.name}",
            cleanupError
        )
        combinedError.addSuppressed(initialError)
        return StorageWriteResult.ProviderFailure(combinedError)
    }

    private fun cleanupTemporaryFileWriteCancellation(
        temporary: File,
        cancellation: CancellationException
    ) {
        deleteTemporaryFileAndConfirm(temporary)?.let(cancellation::addSuppressed)
    }

    private fun deleteTemporaryFileAndConfirm(temporary: File): Throwable? {
        return try {
            when {
                !temporary.exists() -> null
                !temporary.isFile -> IllegalStateException(
                    "临时写入目标不是普通文件: ${temporary.name}"
                )
                !temporary.delete() && temporary.exists() -> IllegalStateException(
                    "临时写入文件删除未确认: ${temporary.name}"
                )
                temporary.exists() -> IllegalStateException(
                    "临时写入文件删除后仍存在: ${temporary.name}"
                )
                else -> null
            }
        } catch (error: Throwable) {
            error
        }
    }
}


private fun replaceFileAtomically(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}

internal class SafStorageBackend(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val parentDocumentCache: SafParentDocumentCache<SafQueryResult> =
        sharedParentDocumentCache(context)
) : StorageBackend {
    private val protectedBackups by lazy { SafProtectedBackupStore.forContext(context) }

    companion object {
        private val sharedParentDocumentCaches = WeakHashMap<Context, SafParentDocumentCache<SafQueryResult>>()

        private fun sharedParentDocumentCache(context: Context): SafParentDocumentCache<SafQueryResult> {
            val cacheOwner = context.applicationContext ?: context
            return synchronized(sharedParentDocumentCaches) {
                sharedParentDocumentCaches.getOrPut(cacheOwner) {
                    SafParentDocumentCache()
                }
            }
        }
    }

    override suspend fun list(directory: StorageReference): StorageDirectorySnapshot = withContext(ioDispatcher) {
        val safReference = directory as? StorageReference.SafRef
            ?: return@withContext StorageDirectorySnapshot(
                emptyList(),
                StorageConfidence.ProviderFailure(IllegalArgumentException("SAF reference required"))
            )
        when (val parent = queryDocument(safReference.uri)) {
            SafQueryResult.Missing -> StorageDirectorySnapshot(emptyList(), StorageConfidence.Missing)
            SafQueryResult.OutOfScope -> StorageDirectorySnapshot(
                emptyList(),
                StorageConfidence.OutOfScope
            )
            SafQueryResult.PermissionLost -> StorageDirectorySnapshot(
                emptyList(),
                StorageConfidence.PermissionLost
            )
            is SafQueryResult.ProviderFailure -> StorageDirectorySnapshot(
                emptyList(),
                StorageConfidence.ProviderFailure(parent.error)
            )
            is SafQueryResult.Found -> {
                if (!parent.document.isDirectory) {
                    return@withContext StorageDirectorySnapshot(emptyList(), StorageConfidence.Complete)
                }
                when (val children = queryChildren(safReference.uri)) {
                    is SafChildrenResult.Found -> StorageDirectorySnapshot(
                        entries = children.entries,
                        confidence = StorageConfidence.Complete
                    )
                    SafChildrenResult.Missing -> StorageDirectorySnapshot(
                        emptyList(),
                        StorageConfidence.Missing
                    )
                    SafChildrenResult.OutOfScope -> StorageDirectorySnapshot(
                        emptyList(),
                        StorageConfidence.OutOfScope
                    )
                    SafChildrenResult.PermissionLost -> StorageDirectorySnapshot(
                        emptyList(),
                        StorageConfidence.PermissionLost
                    )
                    is SafChildrenResult.ProviderFailure -> StorageDirectorySnapshot(
                        emptyList(),
                        StorageConfidence.ProviderFailure(children.error)
                    )
                }
            }
        }
    }

    override suspend fun stat(reference: StorageReference): StorageLookupResult<StorageStat> = withContext(ioDispatcher) {
        val safReference = reference as? StorageReference.SafRef
            ?: return@withContext StorageLookupResult.Unsupported("SAF reference required")
        when (val result = queryDocument(safReference.uri)) {
            SafQueryResult.Missing -> StorageLookupResult.Missing
            SafQueryResult.OutOfScope -> StorageLookupResult.OutOfScope
            SafQueryResult.PermissionLost -> StorageLookupResult.PermissionLost
            is SafQueryResult.ProviderFailure -> StorageLookupResult.ProviderFailure(result.error)
            is SafQueryResult.Found -> StorageLookupResult.Found(result.document.toStat(safReference.uri))
        }
    }

    override suspend fun <T> read(
        reference: StorageReference,
        block: suspend (InputStream) -> T
    ): StorageLookupResult<T> = withContext(ioDispatcher) {
        val safReference = reference as? StorageReference.SafRef
            ?: return@withContext StorageLookupResult.Unsupported("SAF reference required")
        val input = try {
            context.contentResolver.openInputStream(safReference.uri)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext StorageLookupResult.PermissionLost
        } catch (error: FileNotFoundException) {
            return@withContext when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> StorageLookupResult.Missing
                SafFileFailure.OutOfScope -> StorageLookupResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageLookupResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageLookupResult.ProviderFailure(error)
            }
        } catch (error: Throwable) {
            return@withContext when (classifySafFailure(error)) {
                SafFileFailure.Missing -> StorageLookupResult.Missing
                SafFileFailure.OutOfScope -> StorageLookupResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageLookupResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageLookupResult.ProviderFailure(error)
            }
        } ?: run {
            // 有些 Provider 会返回空流而不是抛出 Missing，保留一次探测来分类这种异常
            return@withContext when (val result = queryDocument(safReference.uri)) {
                SafQueryResult.Missing -> StorageLookupResult.Missing
                SafQueryResult.OutOfScope -> StorageLookupResult.OutOfScope
                SafQueryResult.PermissionLost -> StorageLookupResult.PermissionLost
                is SafQueryResult.ProviderFailure -> StorageLookupResult.ProviderFailure(result.error)
                is SafQueryResult.Found -> StorageLookupResult.ProviderFailure(
                    IllegalStateException("provider returned null input stream")
                )
            }
        }
        return@withContext try {
            val value = input.use { stream -> block(stream) }
            StorageLookupResult.Found(value)
        } catch (error: CancellationException) {
            throw error
        } catch (error: StorageReadBlockFailure) {
            throw error
        } catch (error: Throwable) {
            when (classifySafFailure(error)) {
                SafFileFailure.Missing -> StorageLookupResult.Missing
                SafFileFailure.OutOfScope -> StorageLookupResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageLookupResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageLookupResult.ProviderFailure(error)
            }
        }
    }

    override suspend fun writeRecoverable(
        target: StorageTarget,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult {
        val safTarget = target as? StorageTarget.SafTarget
            ?: return StorageWriteResult.Unsupported("SAF target required")
        return writeSafRecoverable(
            safTarget = safTarget,
            expectedAbsent = false,
            writer = writer
        ).logWriteFailure(safTarget)
    }

    internal suspend fun writeCreateOnlyRecoverable(
        target: StorageTarget.SafTarget,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult {
        return writeSafRecoverable(
            safTarget = target,
            expectedAbsent = true,
            writer = writer
        ).logWriteFailure(target)
    }

    /**
     * existingContentGuard 不为 null 时，在提交锁内、临时文件已写好、改名替换之前读一次已有目标交给它判断；
     * 返回 false（目标在调用方核对之后被改过）就不替换，已有文件原样保留
     */
    internal suspend fun replaceKnownRecoverable(
        target: StorageTarget.SafTarget,
        existingReference: StorageReference.SafRef,
        existingContentGuard: ((InputStream) -> Boolean)? = null,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult {
        return writeSafRecoverable(
            safTarget = target,
            expectedAbsent = false,
            knownExistingReference = existingReference,
            existingContentGuard = existingContentGuard,
            writer = writer
        ).logWriteFailure(target)
    }

    private suspend fun writeSafRecoverable(
        safTarget: StorageTarget.SafTarget,
        expectedAbsent: Boolean,
        knownExistingReference: StorageReference.SafRef? = null,
        existingContentGuard: ((InputStream) -> Boolean)? = null,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult = withContext(ioDispatcher) {
        if (safTarget.displayName.isBlank() || safTarget.displayName == "." || safTarget.displayName == "..") {
            return@withContext StorageWriteResult.Unsupported("valid SAF display name required")
        }
        val parentUri = safTarget.parent.uri
        val parent = when (val result = queryParentDocument(parentUri)) {
            SafQueryResult.Missing -> return@withContext StorageWriteResult.Missing
            SafQueryResult.OutOfScope -> return@withContext StorageWriteResult.OutOfScope
            SafQueryResult.PermissionLost -> return@withContext StorageWriteResult.PermissionLost
            is SafQueryResult.ProviderFailure -> {
                return@withContext StorageWriteResult.ProviderFailure(result.error)
            }
            is SafQueryResult.Found -> result.document
        }
        if (!parent.isDirectory) {
            return@withContext StorageWriteResult.Unsupported("SAF parent directory required")
        }
        if (parent.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE.toLong() == 0L) {
            return@withContext StorageWriteResult.Unsupported("provider create unsupported")
        }
        val temporaryLease = ManagedTemporaryWriteArtifacts.acquire(safTarget)
        val temporaryName = temporaryLease.displayName
        var createdTemporaryUri: Uri? = null
        var temporaryWriteCompleted = false
        try {
            val temporaryUri = when (val created = createSafTemporary(parentUri, safTarget, temporaryName)) {
                is SafCommitStep.Stop -> return@withContext created.result
                is SafCommitStep.Done -> created.value
            }
            createdTemporaryUri = temporaryUri
            if (!PersistentManagedTemporaryWriteJournal.recordCreated(
                    context = context,
                    temporaryUri = temporaryUri,
                    target = safTarget,
                    requestedDisplayName = temporaryName
                )
            ) {
                return@withContext cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(
                        IllegalStateException("temporary write recovery journal unavailable")
                    )
                )
            }
            writeSafTemporary(temporaryUri, writer)?.let { failure -> return@withContext failure }

            // 目标状态已知且名字不会被 Provider 改写时，同目录不同文件名的提交可以并行；
            // 其余情况（要列目录对账备份、名字可能被改写）仍独占整个目录
            val writeResult = ManagedDownloadTreeMutationLocks.withCommitLock(
                baseUri = parentUri,
                displayName = safTarget.displayName,
                targetStateKnown = expectedAbsent || knownExistingReference != null
            ) {
                commitSafTemporary(
                    temporaryUri = temporaryUri,
                    temporaryName = temporaryName,
                    safTarget = safTarget,
                    expectedAbsent = expectedAbsent,
                    knownExistingReference = knownExistingReference,
                    existingContentGuard = existingContentGuard
                )
            }
            temporaryWriteCompleted = writeResult is StorageWriteResult.Written
            return@withContext writeResult
        } finally {
            createdTemporaryUri?.let { temporaryUri ->
                if (temporaryWriteCompleted) {
                    PersistentManagedTemporaryWriteJournal.completeCreatedUri(
                        context = context,
                        temporaryUri = temporaryUri,
                        requestedDisplayName = temporaryName
                    )
                } else {
                    PersistentManagedTemporaryWriteJournal.reconcileCreatedUri(
                        context = context,
                        temporaryUri = temporaryUri,
                        requestedDisplayName = temporaryName
                    )
                }
            }
            temporaryLease.close()
        }
    }

    /** 写入的一步：继续（带着这一步的结果），或停下并把 [Stop.result] 交给上层 */
    private sealed interface SafCommitStep<out T> {
        data class Done<T>(val value: T) : SafCommitStep<T>
        data class Stop(val result: StorageWriteResult) : SafCommitStep<Nothing>
    }

    private fun createSafTemporary(
        parentUri: Uri,
        safTarget: StorageTarget.SafTarget,
        temporaryName: String
    ): SafCommitStep<Uri> {
        val temporaryUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                ManagedDownloadTreeNaming.documentCreateMimeType(
                    desiredName = temporaryName,
                    mimeType = safTarget.mimeType
                ),
                temporaryName
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            invalidateParentDocument(parentUri)
            return SafCommitStep.Stop(StorageWriteResult.PermissionLost.causedBy("create", error))
        } catch (error: UnsupportedOperationException) {
            invalidateParentDocument(parentUri)
            return SafCommitStep.Stop(StorageWriteResult.Unsupported("provider create"))
        } catch (error: Throwable) {
            invalidateParentDocument(parentUri)
            return SafCommitStep.Stop(StorageWriteResult.ProviderFailure(error))
        } ?: run {
            invalidateParentDocument(parentUri)
            return SafCommitStep.Stop(StorageWriteResult.ProviderFailure(
                IllegalStateException("provider refused temporary file creation")
            ))
        }
        return SafCommitStep.Done(temporaryUri)
    }

    /** 把内容写进临时文件；成功返回 null，失败时已清理临时文件 */
    private suspend fun writeSafTemporary(
        temporaryUri: Uri,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult? {
        val output = try {
            context.contentResolver.openOutputStream(temporaryUri, "w")
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.PermissionLost.causedBy("open", error)
            )
        } catch (error: FileNotFoundException) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                when (classifySafFileNotFound(error)) {
                    SafFileFailure.Missing -> StorageWriteResult.Missing
                    SafFileFailure.OutOfScope -> StorageWriteResult.OutOfScope
                    SafFileFailure.PermissionLost -> StorageWriteResult.PermissionLost
                    SafFileFailure.ProviderFailure -> StorageWriteResult.ProviderFailure(error)
                }
            )
        } catch (error: Throwable) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(error)
            )
        } ?: run {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(
                    IllegalStateException("provider returned null output stream")
                )
            )
        }
        try {
            output.use { stream ->
                writer(stream)
                stream.flush()
            }
        } catch (error: CancellationException) {
            cleanupTemporarySafWriteCancellation(temporaryUri, error)
            throw error
        } catch (error: Throwable) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(error)
            )
        }
        return null
    }

    /** 在提交锁内调用：核对临时文件和已有目标，再按 Provider 的能力提交 */
    private fun commitSafTemporary(
        temporaryUri: Uri,
        temporaryName: String,
        safTarget: StorageTarget.SafTarget,
        expectedAbsent: Boolean,
        knownExistingReference: StorageReference.SafRef?,
        existingContentGuard: ((InputStream) -> Boolean)?
    ): StorageWriteResult {
        val parentUri = safTarget.parent.uri
        val temporaryStat = when (val step = confirmSafTemporary(temporaryUri, temporaryName)) {
            is SafCommitStep.Stop -> return step.result
            is SafCommitStep.Done -> step.value
        }

        if (!expectedAbsent && knownExistingReference == null) {
            reconcileSafBackupBeforeWrite(parentUri, safTarget.displayName)?.let { result ->
                return cleanupTemporarySafWriteFailure(temporaryUri, result)
            }
        }

        val existingStep = resolveExistingSafTarget(
            temporaryUri, safTarget, expectedAbsent, knownExistingReference, existingContentGuard
        )
        val existingTarget = when (existingStep) {
            is SafCommitStep.Stop -> return existingStep.result
            is SafCommitStep.Done -> existingStep.value
        }
        if (existingTarget?.isDirectory == true) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.Unsupported("target directory exists")
            )
        }
        val canRename = temporaryStat.flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME.toLong() != 0L
        if (expectedAbsent && canRename) {
            return commitSafCreateOnlyByRename(
                temporaryUri = temporaryUri,
                displayName = safTarget.displayName
            )
        }
        return when (chooseSafWriteCommitMode(canRename, existingTarget != null)) {
            SafWriteCommitMode.Unsupported -> {
                cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.Unsupported("provider rename")
                )
            }
            SafWriteCommitMode.DirectCreate -> commitSafByDirectCreate(temporaryUri, safTarget)
            SafWriteCommitMode.AtomicRename ->
                commitSafByRename(temporaryUri, safTarget, existingTarget, knownExistingReference)
        }
    }

    private fun confirmSafTemporary(
        temporaryUri: Uri,
        temporaryName: String
    ): SafCommitStep<SafDocumentMetadata> {
        val temporaryStat = when (val result = queryDocument(temporaryUri)) {
            SafQueryResult.Missing -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(
                        IllegalStateException("temporary file disappeared after write")
                    )
                ))
            }
            SafQueryResult.OutOfScope -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.OutOfScope
                ))
            }
            SafQueryResult.PermissionLost -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.PermissionLost
                ))
            }
            is SafQueryResult.ProviderFailure -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(result.error)
                ))
            }
            is SafQueryResult.Found -> result.document
        }
        if (temporaryStat.isDirectory) {
            return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(
                    IllegalStateException("provider created a directory for a file write")
                )
            ))
        }
        if (!PersistentManagedTemporaryWriteJournal.recordActualDisplayName(
                context = context,
                temporaryUri = temporaryUri,
                requestedDisplayName = temporaryName,
                actualDisplayName = temporaryStat.displayName
            )
        ) {
            NPLogger.w(
                "SafStorageBackend",
                "更新 SAF 临时文件实际名称失败，保留 URI 恢复凭据: $temporaryUri"
            )
        }
        return SafCommitStep.Done(temporaryStat)
    }

    /** 名字下已有的目标；没有时 Done(null)。已知目标不见了、改名了或内容不再符合预期时停下 */
    private fun resolveExistingSafTarget(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget,
        expectedAbsent: Boolean,
        knownExistingReference: StorageReference.SafRef?,
        existingContentGuard: ((InputStream) -> Boolean)?
    ): SafCommitStep<StorageStat?> {
        val parentUri = safTarget.parent.uri
        val existingTarget = if (expectedAbsent) {
            null
        } else if (knownExistingReference != null) {
            when (val existing = queryDocument(knownExistingReference.uri)) {
                SafQueryResult.Missing -> {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(
                            StorageTargetChangedException(
                                "known SAF target disappeared: ${safTarget.displayName}"
                            )
                        )
                    ))
                }
                SafQueryResult.OutOfScope -> {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.OutOfScope
                    ))
                }
                SafQueryResult.PermissionLost -> {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.PermissionLost
                    ))
                }
                is SafQueryResult.ProviderFailure -> {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(existing.error)
                    ))
                }
                is SafQueryResult.Found -> {
                    if (existing.document.displayName != safTarget.displayName) {
                        return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                            temporaryUri,
                            StorageWriteResult.ProviderFailure(
                                StorageTargetChangedException(
                                    "known SAF target changed name: " +
                                        "expected=${safTarget.displayName} " +
                                        "actual=${existing.document.displayName}"
                                )
                            )
                        ))
                    }
                    if (existingContentGuard != null) {
                        val unchanged = try {
                            context.contentResolver.openInputStream(knownExistingReference.uri)
                                ?.use(existingContentGuard)
                                ?: throw java.io.IOException("cannot open known SAF target")
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                                temporaryUri,
                                StorageWriteResult.ProviderFailure(error)
                            ))
                        }
                        if (!unchanged) {
                            return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                                temporaryUri,
                                StorageWriteResult.ProviderFailure(
                                    StorageTargetChangedException(
                                        "known SAF target content changed: ${safTarget.displayName}"
                                    )
                                )
                            ))
                        }
                    }
                    existing.document.toStat(knownExistingReference.uri)
                }
            }
        } else when (val children = queryChildren(parentUri)) {
            is SafChildrenResult.Found -> children.entries.firstOrNull {
                it.displayName == safTarget.displayName
            }
            SafChildrenResult.Missing -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(
                        IllegalStateException("provider lost parent children during write")
                    )
                ))
            }
            SafChildrenResult.OutOfScope -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.OutOfScope
                ))
            }
            SafChildrenResult.PermissionLost -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.PermissionLost
                ))
            }
            is SafChildrenResult.ProviderFailure -> {
                return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(children.error)
                ))
            }
        }
        return SafCommitStep.Done(existingTarget)
    }

    /** Provider 不支持改名：直接创建正式文件，再把临时文件的内容复制过去 */
    private fun commitSafByDirectCreate(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget
    ): StorageWriteResult {
        val parentUri = safTarget.parent.uri
        var directTargetUri: Uri? = null
        try {
            val finalUri = when (val createResult = createDirectSafTarget(
                parentUri = parentUri,
                mimeType = safTarget.mimeType,
                displayName = safTarget.displayName
            )) {
                is DirectSafCreateResult.Created -> createResult.uri
                DirectSafCreateResult.Unsupported -> {
                    return cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.Unsupported("provider direct create")
                    )
                }
                DirectSafCreateResult.PermissionLost -> {
                    return cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.PermissionLost
                    )
                }
                is DirectSafCreateResult.ProviderFailure -> {
                    return cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(createResult.error)
                    )
                }
            }
            directTargetUri = finalUri
            when (val copyResult = copySafDocument(
                sourceUri = temporaryUri,
                targetUri = finalUri,
                expectedDisplayName = safTarget.displayName
            )) {
                is DirectSafCopyResult.Copied -> {
                    val temporaryCleanupError =
                        deleteSafDocumentAndConfirm(temporaryUri)
                    return if (temporaryCleanupError == null) {
                        StorageWriteResult.Written(copyResult.stat)
                    } else {
                        storageWriteFailure(temporaryCleanupError)
                    }
                }
                DirectSafCopyResult.PermissionLost -> {
                    val cleanupError = cleanupDirectSafCreateFailure(
                        directTargetUri = finalUri,
                        temporaryUri = temporaryUri
                    )
                    return cleanupError?.let(::storageWriteFailure)
                        ?: StorageWriteResult.PermissionLost
                }
                is DirectSafCopyResult.ProviderFailure -> {
                    val cleanupError = cleanupDirectSafCreateFailure(
                        directTargetUri = finalUri,
                        temporaryUri = temporaryUri
                    )
                    return cleanupError?.let(::storageWriteFailure)
                        ?: StorageWriteResult.ProviderFailure(copyResult.error)
                }
            }
        } catch (error: CancellationException) {
            cleanupDirectSafCreateFailure(
                directTargetUri = directTargetUri,
                temporaryUri = temporaryUri
            )?.let(error::addSuppressed)
            throw error
        }
    }

    /** 旧目标先改名成备份，再把临时文件改成正式名字；任何一步失败都回滚 */
    private fun commitSafByRename(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget,
        existingTarget: StorageStat?,
        knownExistingReference: StorageReference.SafRef?
    ): StorageWriteResult {
        val backupStep = moveExistingSafTargetToBackup(
            temporaryUri, safTarget, existingTarget, knownExistingReference
        )
        val backupUri = when (backupStep) {
            is SafCommitStep.Stop -> return backupStep.result
            is SafCommitStep.Done -> backupStep.value
        }
        val finalUri = when (val renamed = renameSafTemporaryToTarget(temporaryUri, safTarget, backupUri)) {
            is SafCommitStep.Stop -> return renamed.result
            is SafCommitStep.Done -> renamed.value
        }
        return confirmSafReplacement(temporaryUri, safTarget, finalUri, backupUri)
    }

    private fun moveExistingSafTargetToBackup(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget,
        existingTarget: StorageStat?,
        knownExistingReference: StorageReference.SafRef?
    ): SafCommitStep<Uri?> {
        val backupUri = existingTarget?.reference
            ?.let { it as? StorageReference.SafRef }
            ?.uri
            ?.let { existingUri ->
                // 有受保护的旧备份时固定备份名可能还被它占着，改用一次性的名字
                val backupName = if (knownExistingReference == null && !protectedBackups.hasAny()) {
                    safBackupName(safTarget.displayName)
                } else {
                    ".${safTarget.displayName}.${UUID.randomUUID()}.backup"
                }
                val renamedUri = try {
                    DocumentsContract.renameDocument(context.contentResolver, existingUri, backupName)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SecurityException) {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.PermissionLost.causedBy("rename_to_backup", error)
                    ))
                } catch (error: UnsupportedOperationException) {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.Unsupported("provider rename")
                    ))
                } catch (error: Throwable) {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(error)
                    ))
                } ?: run {
                    return SafCommitStep.Stop(cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.Unsupported("provider rename")
                    ))
                }
                confirmSafDocumentName(renamedUri, backupName)?.let { error ->
                    val restoreError = restoreBackupAndConfirm(
                        uri = renamedUri,
                        displayName = safTarget.displayName
                    )
                    val temporaryCleanupError = deleteSafDocumentAndConfirm(temporaryUri)
                    return SafCommitStep.Stop(
                        restoreError?.let(::storageWriteFailure)
                            ?: temporaryCleanupError?.let(::storageWriteFailure)
                            ?: storageWriteFailure(error)
                    )
                }
                renamedUri
            }
        return SafCommitStep.Done(backupUri)
    }

    private fun renameSafTemporaryToTarget(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget,
        backupUri: Uri?
    ): SafCommitStep<Uri> {
        val parentUri = safTarget.parent.uri
        val finalUri = try {
            DocumentsContract.renameDocument(context.contentResolver, temporaryUri, safTarget.displayName)
        } catch (error: CancellationException) {
            rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.ProviderFailure(error)
            )
            throw error
        } catch (error: SecurityException) {
            return SafCommitStep.Stop(rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.PermissionLost.causedBy("rename_to_target", error)
            ))
        } catch (error: UnsupportedOperationException) {
            return SafCommitStep.Stop(rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.Unsupported("provider rename")
            ))
        } catch (error: Throwable) {
            return SafCommitStep.Stop(rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.ProviderFailure(error)
            ))
        } ?: run {
            return SafCommitStep.Stop(rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.Unsupported("provider rename")
            ))
        }
        return SafCommitStep.Done(finalUri)
    }

    private fun confirmSafReplacement(
        temporaryUri: Uri,
        safTarget: StorageTarget.SafTarget,
        finalUri: Uri,
        backupUri: Uri?
    ): StorageWriteResult {
        val parentUri = safTarget.parent.uri
        return when (val result = queryDocument(finalUri)) {
            SafQueryResult.Missing -> {
                rollbackSafReplacement(
                    parentUri = parentUri,
                    temporaryUri = temporaryUri,
                    finalUri = finalUri,
                    backupUri = backupUri,
                    displayName = safTarget.displayName,
                    initialResult = StorageWriteResult.ProviderFailure(
                        IllegalStateException("renamed file cannot be queried")
                    )
                )
            }
            SafQueryResult.OutOfScope -> {
                rollbackSafReplacement(
                    parentUri = parentUri,
                    temporaryUri = temporaryUri,
                    finalUri = finalUri,
                    backupUri = backupUri,
                    displayName = safTarget.displayName,
                    initialResult = StorageWriteResult.OutOfScope
                )
            }
            SafQueryResult.PermissionLost -> {
                rollbackSafReplacement(
                    parentUri = parentUri,
                    temporaryUri = temporaryUri,
                    finalUri = finalUri,
                    backupUri = backupUri,
                    displayName = safTarget.displayName,
                    initialResult = StorageWriteResult.PermissionLost
                )
            }
            is SafQueryResult.ProviderFailure -> {
                rollbackSafReplacement(
                    parentUri = parentUri,
                    temporaryUri = temporaryUri,
                    finalUri = finalUri,
                    backupUri = backupUri,
                    displayName = safTarget.displayName,
                    initialResult = StorageWriteResult.ProviderFailure(result.error)
                )
            }
            is SafQueryResult.Found -> {
                if (result.document.displayName != safTarget.displayName) {
                    rollbackSafReplacement(
                        parentUri = parentUri,
                        temporaryUri = temporaryUri,
                        finalUri = finalUri,
                        backupUri = backupUri,
                        displayName = safTarget.displayName,
                        initialResult = StorageWriteResult.ProviderFailure(
                            IllegalStateException("provider changed target display name")
                        )
                    )
                } else {
                    val backupCleanupError = backupUri?.let(::deleteSafDocumentAndConfirm)
                    if (backupCleanupError != null) {
                        storageWriteFailure(backupCleanupError)
                    } else {
                        StorageWriteResult.Written(result.document.toStat(finalUri))
                    }
                }
            }
        }
    }

    override suspend fun delete(reference: TrustedManagedRef): StorageMutationResult = withContext(ioDispatcher) {
        val safReference = reference.reference as? StorageReference.SafRef
            ?: return@withContext StorageMutationResult.Unsupported("SAF reference required")
        invalidateParentDocument(safReference.uri)
        when (val result = queryDocument(safReference.uri)) {
            SafQueryResult.Missing -> return@withContext StorageMutationResult.Missing
            SafQueryResult.OutOfScope -> return@withContext StorageMutationResult.OutOfScope
            SafQueryResult.PermissionLost -> return@withContext StorageMutationResult.PermissionLost
            is SafQueryResult.ProviderFailure -> {
                return@withContext StorageMutationResult.ProviderFailure(result.error)
            }
            is SafQueryResult.Found -> Unit
        }
        confirmSafDelete(safReference.uri)?.let { return@withContext it }
        try {
            DocumentsContract.deleteDocument(context.contentResolver, safReference.uri)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext StorageMutationResult.PermissionLost
        } catch (error: FileNotFoundException) {
            return@withContext when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> StorageMutationResult.Missing
                SafFileFailure.OutOfScope -> StorageMutationResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageMutationResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageMutationResult.ProviderFailure(error)
            }
        } catch (error: UnsupportedOperationException) {
            return@withContext StorageMutationResult.Unsupported("provider delete")
        } catch (error: Throwable) {
            if (ManagedDownloadReferenceIo.isMissingDocumentFailure(error)) {
                return@withContext StorageMutationResult.Missing
            }
            return@withContext StorageMutationResult.ProviderFailure(error)
        }
        confirmSafDelete(safReference.uri)?.let { return@withContext it }

        try {
            context.contentResolver.delete(safReference.uri, null, null)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext StorageMutationResult.PermissionLost
        } catch (error: FileNotFoundException) {
            return@withContext when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> StorageMutationResult.Missing
                SafFileFailure.OutOfScope -> StorageMutationResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageMutationResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageMutationResult.ProviderFailure(error)
            }
        } catch (error: Throwable) {
            if (ManagedDownloadReferenceIo.isMissingDocumentFailure(error)) {
                return@withContext StorageMutationResult.Missing
            }
            return@withContext StorageMutationResult.ProviderFailure(error)
        }
        confirmSafDelete(safReference.uri)?.let { return@withContext it }

        try {
            androidx.documentfile.provider.DocumentFile.fromSingleUri(context, safReference.uri)
                ?.delete()
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext StorageMutationResult.PermissionLost
        } catch (error: Throwable) {
            if (ManagedDownloadReferenceIo.isMissingDocumentFailure(error)) {
                return@withContext StorageMutationResult.Missing
            }
            return@withContext StorageMutationResult.ProviderFailure(error)
        }
        confirmSafDelete(safReference.uri)?.let { return@withContext it }
        StorageMutationResult.ProviderFailure(IllegalStateException("provider delete was not confirmed"))
    }

    override suspend fun rename(
        reference: TrustedManagedRef,
        displayName: String
    ): StorageRenameResult = withContext(ioDispatcher) {
        val safReference = reference.reference as? StorageReference.SafRef
            ?: return@withContext StorageRenameResult.Unsupported("SAF reference required")
        invalidateParentDocument(safReference.uri)
        if (displayName.isBlank() || displayName == "." || displayName == "..") {
            return@withContext StorageRenameResult.Unsupported("valid SAF display name required")
        }
        when (val current = queryDocument(safReference.uri)) {
            SafQueryResult.Missing -> return@withContext StorageRenameResult.Missing
            SafQueryResult.OutOfScope -> return@withContext StorageRenameResult.OutOfScope
            SafQueryResult.PermissionLost -> return@withContext StorageRenameResult.PermissionLost
            is SafQueryResult.ProviderFailure -> {
                return@withContext StorageRenameResult.ProviderFailure(current.error)
            }
            is SafQueryResult.Found -> {
                if (current.document.flags and
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME.toLong() == 0L
                ) {
                    return@withContext StorageRenameResult.Unsupported("provider rename")
                }
            }
        }
        val renamedUri = try {
            DocumentsContract.renameDocument(
                context.contentResolver,
                safReference.uri,
                displayName
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext StorageRenameResult.PermissionLost
        } catch (error: UnsupportedOperationException) {
            return@withContext StorageRenameResult.Unsupported("provider rename")
        } catch (error: FileNotFoundException) {
            return@withContext when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> StorageRenameResult.Missing
                SafFileFailure.OutOfScope -> StorageRenameResult.OutOfScope
                SafFileFailure.PermissionLost -> StorageRenameResult.PermissionLost
                SafFileFailure.ProviderFailure -> StorageRenameResult.ProviderFailure(error)
            }
        } catch (error: Throwable) {
            return@withContext StorageRenameResult.ProviderFailure(error)
        } ?: return@withContext StorageRenameResult.Unsupported("provider rename")

        when (val result = queryDocument(renamedUri)) {
            SafQueryResult.Missing -> StorageRenameResult.ProviderFailure(
                IllegalStateException("renamed document cannot be queried")
            )
            SafQueryResult.OutOfScope -> StorageRenameResult.OutOfScope
            SafQueryResult.PermissionLost -> StorageRenameResult.PermissionLost
            is SafQueryResult.ProviderFailure -> StorageRenameResult.ProviderFailure(result.error)
            is SafQueryResult.Found -> {
                if (result.document.displayName != displayName) {
                    // Provider 已经移动了原文档，名称不符时仍要保留这份唯一数据
                    invalidateParentDocument(renamedUri)
                    StorageRenameResult.ProviderFailure(
                        IllegalStateException("provider changed renamed display name")
                    )
                } else {
                    invalidateParentDocument(renamedUri)
                    StorageRenameResult.Renamed(result.document.toStat(renamedUri))
                }
            }
        }
    }.logRenameFailure(reference, displayName)

    private fun confirmSafDelete(uri: Uri): StorageMutationResult? {
        return when (val result = ManagedDownloadReferenceIo.inspect(context, uri.toString())) {
            ManagedDownloadReferenceIo.AccessResult.Missing -> StorageMutationResult.Deleted
            ManagedDownloadReferenceIo.AccessResult.PermissionLost -> {
                StorageMutationResult.PermissionLost
            }
            is ManagedDownloadReferenceIo.AccessResult.ProviderFailure -> {
                StorageMutationResult.ProviderFailure(result.error)
            }
            ManagedDownloadReferenceIo.AccessResult.Accessible -> null
        }
    }

    override suspend fun capabilities(reference: StorageReference): StorageCapabilities = withContext(ioDispatcher) {
        val safReference = reference as? StorageReference.SafRef
            ?: return@withContext emptyStorageCapabilities()
        val document = when (val result = queryDocument(safReference.uri)) {
            is SafQueryResult.Found -> result.document
            SafQueryResult.Missing,
            SafQueryResult.OutOfScope,
            SafQueryResult.PermissionLost,
            is SafQueryResult.ProviderFailure -> return@withContext emptyStorageCapabilities()
        }
        val flags = document.flags
        val isDirectory = document.isDirectory
        StorageCapabilities(
            canRead = true,
            canWrite = flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE.toLong() != 0L ||
                (isDirectory && flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE.toLong() != 0L),
            canCreate = isDirectory &&
                flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE.toLong() != 0L,
            canDelete = flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE.toLong() != 0L,
            canRename = flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME.toLong() != 0L,
            canMove = flags and DocumentsContract.Document.FLAG_SUPPORTS_MOVE.toLong() != 0L,
            canCopy = flags and DocumentsContract.Document.FLAG_SUPPORTS_COPY.toLong() != 0L,
            hasReliableSize = false,
            hasReliableLastModified = false
        )
    }

    private fun queryDocument(uri: Uri): SafQueryResult {
        return try {
            val cursor = context.contentResolver.query(uri, SAF_DOCUMENT_PROJECTION, null, null, null)
                ?: return SafQueryResult.ProviderFailure(
                    IllegalStateException("provider returned null document cursor")
                )
            cursor.use {
                if (!it.moveToFirst()) {
                    SafQueryResult.Missing
                } else {
                    SafQueryResult.Found(SafDocumentMetadata.from(it))
                }
            }
        } catch (error: SecurityException) {
            SafQueryResult.PermissionLost
        } catch (error: CancellationException) {
            throw error
        } catch (error: FileNotFoundException) {
            when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> SafQueryResult.Missing
                SafFileFailure.OutOfScope -> SafQueryResult.OutOfScope
                SafFileFailure.PermissionLost -> SafQueryResult.PermissionLost
                SafFileFailure.ProviderFailure -> SafQueryResult.ProviderFailure(error)
            }
        } catch (error: Throwable) {
            when (classifySafFailure(error)) {
                SafFileFailure.Missing -> SafQueryResult.Missing
                SafFileFailure.OutOfScope -> SafQueryResult.OutOfScope
                SafFileFailure.PermissionLost -> SafQueryResult.PermissionLost
                SafFileFailure.ProviderFailure -> SafQueryResult.ProviderFailure(error)
            }
        }
    }

    private fun queryParentDocument(uri: Uri): SafQueryResult {
        return parentDocumentCache.getOrLoad(
            key = uri.toString(),
            load = { queryDocument(uri) },
            shouldCache = { result ->
                result is SafQueryResult.Found && result.document.isDirectory
            }
        )
    }

    private fun invalidateParentDocument(uri: Uri) {
        parentDocumentCache.invalidate(uri.toString())
    }

    private fun queryChildren(uri: Uri): SafChildrenResult {
        val documentId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (error: SecurityException) {
            return SafChildrenResult.PermissionLost
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return SafChildrenResult.ProviderFailure(error)
        }
        val isTree = try {
            DocumentsContract.isTreeUri(uri)
        } catch (error: SecurityException) {
            return SafChildrenResult.PermissionLost
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return SafChildrenResult.ProviderFailure(error)
        }
        val childrenUri = try {
            if (isTree) {
                DocumentsContract.buildChildDocumentsUriUsingTree(uri, documentId)
            } else {
                DocumentsContract.buildChildDocumentsUri(uri.authority, documentId)
            }
        } catch (error: SecurityException) {
            return SafChildrenResult.PermissionLost
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return SafChildrenResult.ProviderFailure(error)
        }
        return try {
            val cursor = context.contentResolver.query(childrenUri, SAF_DOCUMENT_PROJECTION, null, null, null)
                ?: return SafChildrenResult.ProviderFailure(
                    IllegalStateException("provider returned null children cursor")
                )
            cursor.use { childrenCursor ->
                val documentIdIndex = childrenCursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                if (documentIdIndex < 0) {
                    return@use SafChildrenResult.ProviderFailure(
                        IllegalStateException("children cursor omitted document id")
                    )
                }
                val entries = mutableListOf<StorageStat>()
                while (childrenCursor.moveToNext()) {
                    if (childrenCursor.isNull(documentIdIndex)) {
                        return@use SafChildrenResult.ProviderFailure(
                            IllegalStateException("children cursor returned null document id")
                        )
                    }
                    val childId = childrenCursor.getString(documentIdIndex)
                    val childUri = if (isTree) {
                        DocumentsContract.buildDocumentUriUsingTree(uri, childId)
                    } else {
                        DocumentsContract.buildDocumentUri(uri.authority, childId)
                    }
                    entries += SafDocumentMetadata.from(childrenCursor).toStat(childUri)
                }
                // Provider 可以先返回还没加载完的目录；这种结果不能证明某个名字不存在
                val extras = childrenCursor.extras
                val complete = extras == null || (
                    !extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) &&
                        extras.getString(DocumentsContract.EXTRA_ERROR) == null
                    )
                SafChildrenResult.Found(entries, complete)
            }
        } catch (error: SecurityException) {
            SafChildrenResult.PermissionLost
        } catch (error: CancellationException) {
            throw error
        } catch (error: FileNotFoundException) {
            when (classifySafFileNotFound(error)) {
                SafFileFailure.Missing -> SafChildrenResult.Missing
                SafFileFailure.OutOfScope -> SafChildrenResult.OutOfScope
                SafFileFailure.PermissionLost -> SafChildrenResult.PermissionLost
                SafFileFailure.ProviderFailure -> SafChildrenResult.ProviderFailure(error)
            }
        } catch (error: Throwable) {
            when (classifySafFailure(error)) {
                SafFileFailure.Missing -> SafChildrenResult.Missing
                SafFileFailure.OutOfScope -> SafChildrenResult.OutOfScope
                SafFileFailure.PermissionLost -> SafChildrenResult.PermissionLost
                SafFileFailure.ProviderFailure -> SafChildrenResult.ProviderFailure(error)
            }
        }
    }

    private fun commitSafCreateOnlyByRename(
        temporaryUri: Uri,
        displayName: String
    ): StorageWriteResult {
        val finalUri = try {
            DocumentsContract.renameDocument(context.contentResolver, temporaryUri, displayName)
        } catch (error: CancellationException) {
            cleanupTemporarySafWriteCancellation(temporaryUri, error)
            throw error
        } catch (error: SecurityException) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.PermissionLost.causedBy("rename_create_only", error)
            )
        } catch (error: UnsupportedOperationException) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.Unsupported("provider rename")
            )
        } catch (error: Throwable) {
            return cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(error)
            )
        } ?: return cleanupTemporarySafWriteFailure(
            temporaryUri,
            StorageWriteResult.ProviderFailure(
                StorageTargetChangedException("SAF 迁移目标名称已被占用: $displayName")
            )
        )

        return when (val result = queryDocument(finalUri)) {
            SafQueryResult.Missing -> StorageWriteResult.ProviderFailure(
                IllegalStateException("renamed create-only document cannot be queried")
            )
            SafQueryResult.OutOfScope -> StorageWriteResult.OutOfScope
            SafQueryResult.PermissionLost -> StorageWriteResult.PermissionLost
            is SafQueryResult.ProviderFailure -> StorageWriteResult.ProviderFailure(result.error)
            is SafQueryResult.Found -> {
                if (result.document.displayName == displayName) {
                    StorageWriteResult.Written(result.document.toStat(finalUri))
                } else {
                    cleanupTemporarySafWriteFailure(
                        finalUri,
                        StorageWriteResult.ProviderFailure(
                            StorageTargetChangedException(
                                "SAF Provider 调整了迁移目标名称: " +
                                    "expected=$displayName actual=${result.document.displayName}"
                            )
                        )
                    )
                }
            }
        }
    }

    private fun cleanupTemporarySafWriteFailure(
        temporaryUri: Uri,
        initialResult: StorageWriteResult
    ): StorageWriteResult {
        val cleanupError = deleteSafDocumentAndConfirm(temporaryUri) ?: return initialResult
        val combinedError = IllegalStateException(
            "SAF 临时写入文件未能确认删除",
            cleanupError
        )
        (initialResult as? StorageWriteResult.ProviderFailure)
            ?.error
            ?.let(combinedError::addSuppressed)
        return if (cleanupError is SecurityException) {
            StorageWriteResult.PermissionLost
        } else {
            StorageWriteResult.ProviderFailure(combinedError)
        }
    }

    private fun cleanupTemporarySafWriteCancellation(
        temporaryUri: Uri,
        cancellation: CancellationException
    ) {
        deleteSafDocumentAndConfirm(temporaryUri)?.let(cancellation::addSuppressed)
    }

    private fun cleanupDirectSafCreateFailure(
        directTargetUri: Uri?,
        temporaryUri: Uri
    ): Throwable? {
        val targetCleanupError = directTargetUri?.let(::deleteSafDocumentAndConfirm)
        val temporaryCleanupError = deleteSafDocumentAndConfirm(temporaryUri)
        return targetCleanupError ?: temporaryCleanupError
    }

    private fun reconcileSafBackupBeforeWrite(
        parentUri: Uri,
        displayName: String
    ): StorageWriteResult? {
        val children = when (val result = queryChildren(parentUri)) {
            is SafChildrenResult.Found -> result
            SafChildrenResult.Missing -> {
                return StorageWriteResult.ProviderFailure(
                    IllegalStateException("SAF 写入前父目录不可见")
                )
            }
            SafChildrenResult.OutOfScope -> return StorageWriteResult.OutOfScope
            SafChildrenResult.PermissionLost -> return StorageWriteResult.PermissionLost
            is SafChildrenResult.ProviderFailure -> {
                return StorageWriteResult.ProviderFailure(result.error)
            }
        }
        val backups = children.entries.filter { entry ->
            isSafBackupName(entry.displayName, displayName)
        }
        if (!children.complete && protectedBackups.hasAny()) {
            // 有受保护的备份时只在列举完整时核对：列不全可能正好漏掉它，看不清就整个写入先停下
            return StorageWriteResult.ProviderFailure(
                IllegalStateException("SAF 目录列举未完成，受保护的备份暂不处理")
            )
        }
        if (backups.isEmpty()) {
            return null
        }
        val protectedUris = backups.mapNotNull { backup ->
            (backup.reference as? StorageReference.SafRef)?.uri?.takeIf(protectedBackups::isProtected)
        }.toSet()
        val finalExists = children.entries.any { entry -> entry.displayName == displayName }
        if (finalExists) {
            backups.forEach { backup ->
                // 受保护的备份是归属不明时留下的唯一旧内容：目标名已有文件时不删它，也不恢复
                if ((backup.reference as? StorageReference.SafRef)?.uri in protectedUris) return@forEach
                val backupUri = (backup.reference as? StorageReference.SafRef)?.uri
                    ?: return StorageWriteResult.ProviderFailure(
                        IllegalStateException("SAF 备份缺少文档引用")
                    )
                deleteSafDocumentAndConfirm(backupUri)?.let { error ->
                    return storageWriteFailure(error)
                }
            }
            return null
        }
        if (backups.size != 1) {
            return StorageWriteResult.ProviderFailure(
                IllegalStateException("SAF 缺少最终文件且存在多个备份")
            )
        }
        val backupUri = (backups.single().reference as? StorageReference.SafRef)?.uri
            ?: return StorageWriteResult.ProviderFailure(
                IllegalStateException("SAF 备份缺少文档引用")
            )
        return restoreBackupAndConfirm(backupUri, displayName)
            ?.let(::storageWriteFailure)
            ?: run {
                protectedBackups.release(backupUri)
                null
            }
    }

    private fun safBackupName(displayName: String): String = ".${displayName}.backup"

    private fun isSafBackupName(name: String, displayName: String): Boolean {
        if (name == safBackupName(displayName)) {
            return true
        }
        val prefix = ".${displayName}."
        if (!name.startsWith(prefix) || !name.endsWith(".backup")) {
            return false
        }
        val legacyId = name.removePrefix(prefix).removeSuffix(".backup")
        return runCatching { UUID.fromString(legacyId) }.isSuccess
    }

    private fun rollbackSafReplacement(
        parentUri: Uri,
        temporaryUri: Uri,
        finalUri: Uri?,
        backupUri: Uri?,
        displayName: String,
        initialResult: StorageWriteResult
    ): StorageWriteResult {
        // 第一步只删 URI 证明是自己的文档：改名返回的新 URI，或者临时文件自己的 URI。
        // 临时文件 URI 还在时不管它现在叫什么都是这次写入的文档；查不到就什么也不删。
        // 这一步失败也要继续往下处理备份，不能把旧内容扔在备份名下就返回
        var ownCleanupError: Throwable? = null
        finalUri?.let { uri ->
            deleteSafDocumentAndConfirm(uri)?.let { error -> ownCleanupError = error }
        }
        when (val temporary = queryDocument(temporaryUri)) {
            is SafQueryResult.Found -> deleteSafDocumentAndConfirm(temporaryUri)?.let { error ->
                ownCleanupError = ownCleanupError?.apply { addSuppressed(error) } ?: error
            }
            SafQueryResult.Missing -> Unit
            SafQueryResult.OutOfScope -> ownCleanupError = ownCleanupError
                ?: IllegalArgumentException("SAF 临时文件不在当前树范围内")
            SafQueryResult.PermissionLost -> ownCleanupError = ownCleanupError
                ?: SecurityException("SAF 临时文件权限丢失")
            is SafQueryResult.ProviderFailure -> ownCleanupError = ownCleanupError
                ?.apply { addSuppressed(temporary.error) } ?: temporary.error
        }
        // 第二步看目标名：自己的文档都删掉以后，名字空着才把备份改回去；被占或列不完整时
        // （包括自己的文档没删掉）那个文档的归属无法证明，备份换成清理永远不碰的名字保留，
        // 并告诉上层别删这个目标
        val nameState = targetNameState(parentUri, displayName)
        val plan = planSafReplacementRestore(
            hasBackup = backupUri != null,
            targetName = nameState
        )
        var restoreError: Throwable? = null
        if (plan.restoreBackup && backupUri != null) {
            restoreError = restoreBackupAndConfirm(backupUri, displayName)?.also { error ->
                NPLogger.e("SafStorageBackend", "SAF 替换失败后旧文件未能恢复，只剩备份: $displayName, backup=$backupUri", error)
            }
        }
        if (plan.quarantineBackup && backupUri != null) {
            quarantineBackup(backupUri, displayName)
        }
        if (plan.protectBackup && backupUri != null && !protectedBackups.protect(backupUri)) {
            // 保护清单写不进去：改成保留名，靠文件名本身留住它（写入前的核对从不删保留名）
            NPLogger.e("SafStorageBackend", "受保护备份未能落盘，改为保留名: $displayName, backup=$backupUri")
            quarantineBackup(backupUri, displayName)
        }
        if (nameState == SafTargetNameState.PermissionLost) {
            // 备份已记进保护清单；权限恢复前什么也不做，和以前一样作为权限丢失交给上层
            return StorageWriteResult.PermissionLost
        }
        if (plan.unresolved) {
            NPLogger.w(
                "SafStorageBackend",
                "SAF 替换失败后目标名下的文档归属不明，保留它和旧内容: $displayName"
            )
            return StorageWriteResult.ProviderFailure(
                SafReplacementUnresolvedException("SAF 替换失败后同名文件归属不明: $displayName").apply {
                    ownCleanupError?.let { addSuppressed(it) }
                }
            )
        }
        return ownCleanupError?.let(::storageWriteFailure)
            ?: restoreError?.let(::storageWriteFailure)
            ?: initialResult
    }

    /**
     * 正式文件不见了、要按源文件重新创建之前调用：同名的旧备份内容未知（可能有用户独有的内容），
     * 一律记进保护清单，以后按名字写入时不会因为"正式文件已存在"把它们当垃圾删掉。
     * 列不完整或查不到就返回 false，调用方不创建
     */
    internal fun protectBackupsBeforeCreate(parentUri: Uri, displayName: String): Boolean {
        val children = queryChildren(parentUri) as? SafChildrenResult.Found ?: return false
        if (!children.complete) return false
        children.entries
            .filter { entry -> isSafBackupName(entry.displayName, displayName) }
            .mapNotNull { entry -> (entry.reference as? StorageReference.SafRef)?.uri }
            .forEach { uri ->
                NPLogger.w("SafStorageBackend", "重建缺失的正式文件前保护同名旧备份: $displayName")
                if (!protectedBackups.protect(uri)) return false
            }
        return true
    }

    private fun targetNameState(parentUri: Uri, displayName: String): SafTargetNameState {
        return when (val children = queryChildren(parentUri)) {
            is SafChildrenResult.Found -> when {
                children.entries.any { it.displayName == displayName } -> SafTargetNameState.Taken
                !children.complete -> SafTargetNameState.Unknown
                else -> SafTargetNameState.Free
            }
            // 权限丢了照原样报权限丢失，不变成可以自动重试的"归属不明"
            SafChildrenResult.PermissionLost -> SafTargetNameState.PermissionLost
            // 父目录查不到或查询失败都不能当作“名字空着”
            else -> SafTargetNameState.Unknown
        }
    }

    /** 备份改成清理和备份核对都不认的名字，留给人工找回；改名失败也只记日志，备份原样还在 */
    private fun quarantineBackup(backupUri: Uri, displayName: String) {
        val keepName = ".$displayName.${UUID.randomUUID()}$SAF_UNRESOLVED_BACKUP_SUFFIX"
        val error = try {
            val renamed = DocumentsContract.renameDocument(context.contentResolver, backupUri, keepName)
            if (renamed == null) {
                IllegalStateException("provider rename returned no uri")
            } else {
                confirmSafDocumentName(renamed, keepName)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            error
        }
        if (error != null) {
            // 改名失败时备份还叫 .backup：记进保护清单，写入前的核对看到它不会删
            val persisted = protectedBackups.protect(backupUri)
            NPLogger.e(
                "SafStorageBackend",
                "SAF 替换失败后备份未能改为保留名，原样留下并保护: $displayName, backup=$backupUri, " +
                    "persisted=$persisted",
                error
            )
        } else {
            NPLogger.w("SafStorageBackend", "SAF 替换失败后旧内容保存在: $keepName")
        }
    }

    private fun deleteSafDocumentAndConfirm(uri: Uri): Throwable? {
        when (val initial = queryDocument(uri)) {
            SafQueryResult.Missing -> return null
            SafQueryResult.OutOfScope -> return IllegalArgumentException(
                "SAF 文档不在当前树范围内: $uri"
            )
            SafQueryResult.PermissionLost -> {
                return SecurityException("SAF 删除前权限丢失: $uri")
            }
            is SafQueryResult.ProviderFailure -> return initial.error
            is SafQueryResult.Found -> Unit
        }
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return error
        }
        return when (val result = queryDocument(uri)) {
            SafQueryResult.Missing -> null
            SafQueryResult.OutOfScope -> IllegalArgumentException(
                "SAF 删除后文档不在当前树范围内: $uri"
            )
            SafQueryResult.PermissionLost -> SecurityException(
                "SAF 删除后无法确认权限: $uri"
            )
            is SafQueryResult.ProviderFailure -> result.error
            is SafQueryResult.Found -> IllegalStateException(
                "SAF 删除未确认: $uri"
            )
        }
    }

    private fun confirmSafDocumentName(uri: Uri, displayName: String): Throwable? {
        return when (val result = queryDocument(uri)) {
            SafQueryResult.Missing -> IllegalStateException("SAF 重命名后的文档丢失")
            SafQueryResult.OutOfScope -> IllegalArgumentException(
                "SAF 重命名后的文档不在当前树范围内: $displayName"
            )
            SafQueryResult.PermissionLost -> SecurityException(
                "SAF 重命名后权限丢失: $displayName"
            )
            is SafQueryResult.ProviderFailure -> result.error
            is SafQueryResult.Found -> {
                if (result.document.displayName == displayName) null
                else IllegalStateException("SAF 重命名名称不匹配: ${result.document.displayName}")
            }
        }
    }

    private fun restoreBackupAndConfirm(uri: Uri, displayName: String): Throwable? {
        val restoredUri = try {
            DocumentsContract.renameDocument(context.contentResolver, uri, displayName)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return error
        } ?: return IllegalStateException("SAF 备份恢复未返回目标 URI")
        return confirmSafDocumentName(restoredUri, displayName)
    }

    private fun storageWriteFailure(error: Throwable): StorageWriteResult {
        return if (error is SecurityException) {
            StorageWriteResult.PermissionLost
        } else {
            StorageWriteResult.ProviderFailure(error)
        }
    }


    private sealed interface DirectSafCreateResult {
        data class Created(val uri: Uri) : DirectSafCreateResult
        data object Unsupported : DirectSafCreateResult
        data object PermissionLost : DirectSafCreateResult
        data class ProviderFailure(val error: Throwable) : DirectSafCreateResult
    }

    private fun createDirectSafTarget(
        parentUri: Uri,
        mimeType: String,
        displayName: String
    ): DirectSafCreateResult {
        return try {
            val uri = DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                ManagedDownloadTreeNaming.documentCreateMimeType(displayName, mimeType),
                displayName
            )
            if (uri == null) DirectSafCreateResult.Unsupported else DirectSafCreateResult.Created(uri)
        } catch (_: SecurityException) {
            DirectSafCreateResult.PermissionLost
        } catch (_: UnsupportedOperationException) {
            DirectSafCreateResult.Unsupported
        } catch (error: FileNotFoundException) {
            when (classifySafFileNotFound(error)) {
                SafFileFailure.PermissionLost -> DirectSafCreateResult.PermissionLost
                SafFileFailure.Missing -> DirectSafCreateResult.Unsupported
                SafFileFailure.OutOfScope -> DirectSafCreateResult.Unsupported
                SafFileFailure.ProviderFailure -> DirectSafCreateResult.ProviderFailure(error)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            DirectSafCreateResult.ProviderFailure(error)
        }
    }

    private sealed interface DirectSafCopyResult {
        data class Copied(val stat: StorageStat) : DirectSafCopyResult
        data object PermissionLost : DirectSafCopyResult
        data class ProviderFailure(val error: Throwable) : DirectSafCopyResult
    }

    private fun copySafDocument(
        sourceUri: Uri,
        targetUri: Uri,
        expectedDisplayName: String
    ): DirectSafCopyResult {
        return try {
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: return DirectSafCopyResult.ProviderFailure(
                    IllegalStateException("provider returned null input stream")
                )
            val output = context.contentResolver.openOutputStream(targetUri, "w") ?: run {
                input.close()
                return DirectSafCopyResult.ProviderFailure(
                    IllegalStateException("provider returned null output stream")
                )
            }
            input.use { source ->
                output.use { target ->
                    source.copyTo(target, STREAM_COPY_BUFFER_SIZE_BYTES)
                }
            }
            when (val result = queryDocument(targetUri)) {
                SafQueryResult.OutOfScope -> DirectSafCopyResult.ProviderFailure(
                    IllegalArgumentException("direct SAF target is outside the current tree")
                )
                SafQueryResult.PermissionLost -> DirectSafCopyResult.PermissionLost
                is SafQueryResult.ProviderFailure -> {
                    DirectSafCopyResult.ProviderFailure(result.error)
                }
                SafQueryResult.Missing -> DirectSafCopyResult.ProviderFailure(
                    IllegalStateException("directly created file cannot be queried")
                )
                is SafQueryResult.Found -> {
                    if (result.document.isDirectory) {
                        DirectSafCopyResult.ProviderFailure(
                            IllegalStateException("provider created a directory for a file write")
                        )
                    } else if (result.document.displayName != expectedDisplayName) {
                        DirectSafCopyResult.ProviderFailure(
                            IllegalStateException(
                                "provider changed direct target display name"
                            )
                        )
                    } else {
                        DirectSafCopyResult.Copied(result.document.toStat(targetUri))
                    }
                }
            }
        } catch (_: SecurityException) {
            DirectSafCopyResult.PermissionLost
        } catch (error: FileNotFoundException) {
            when (classifySafFileNotFound(error)) {
                SafFileFailure.PermissionLost -> DirectSafCopyResult.PermissionLost
                SafFileFailure.Missing -> DirectSafCopyResult.ProviderFailure(error)
                SafFileFailure.OutOfScope -> DirectSafCopyResult.ProviderFailure(error)
                SafFileFailure.ProviderFailure -> DirectSafCopyResult.ProviderFailure(error)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            DirectSafCopyResult.ProviderFailure(error)
        }
    }

    internal sealed interface SafQueryResult {
        data class Found(val document: SafDocumentMetadata) : SafQueryResult
        data object Missing : SafQueryResult
        data object OutOfScope : SafQueryResult
        data object PermissionLost : SafQueryResult
        data class ProviderFailure(val error: Throwable) : SafQueryResult
    }

    private enum class SafFileFailure {
        Missing,
        OutOfScope,
        PermissionLost,
        ProviderFailure
    }

    private fun classifySafFileNotFound(error: FileNotFoundException): SafFileFailure {
        return classifySafFailure(error)
    }

    private fun classifySafFailure(error: Throwable): SafFileFailure {
        return when {
            ManagedDownloadReferenceIo.isPermissionDocumentFailure(error) -> {
                SafFileFailure.PermissionLost
            }
            ManagedDownloadReferenceIo.isMissingDocumentFailure(error) -> {
                SafFileFailure.Missing
            }
            isOutOfScopeDocumentFailure(error) -> {
                SafFileFailure.OutOfScope
            }
            else -> SafFileFailure.ProviderFailure
        }
    }

    private fun isOutOfScopeDocumentFailure(error: Throwable): Boolean {
        return generateSequence(error) { it.cause }.any { cause ->
            val message = cause.message?.lowercase(Locale.ROOT).orEmpty()
            message.contains("not a child of") ||
                message.contains("outside the tree") ||
                message.contains("out of scope")
        }
    }

    private sealed interface SafChildrenResult {
        data class Found(val entries: List<StorageStat>, val complete: Boolean = true) : SafChildrenResult
        data object Missing : SafChildrenResult
        data object OutOfScope : SafChildrenResult
        data object PermissionLost : SafChildrenResult
        data class ProviderFailure(val error: Throwable) : SafChildrenResult
    }

    internal data class SafDocumentMetadata(
        val displayName: String,
        val sizeBytes: Long?,
        val lastModifiedMs: Long?,
        val isDirectory: Boolean,
        val flags: Long
    ) {
        fun toStat(referenceUri: Uri): StorageStat = StorageStat(
            reference = StorageReference.SafRef(referenceUri),
            displayName = displayName,
            sizeBytes = sizeBytes?.takeIf { !isDirectory && it >= 0L },
            lastModifiedMs = lastModifiedMs?.takeIf { it > 0L },
            isDirectory = isDirectory
        )

        companion object {
            fun from(cursor: Cursor): SafDocumentMetadata {
                requireOpaqueDocumentId(
                    cursor.getNullableString(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                )
                val displayName = cursor.getNullableString(DocumentsContract.Document.COLUMN_DISPLAY_NAME).orEmpty()
                val mimeType = cursor.getNullableString(DocumentsContract.Document.COLUMN_MIME_TYPE)
                return SafDocumentMetadata(
                    displayName = displayName,
                    sizeBytes = cursor.getNullableLong(DocumentsContract.Document.COLUMN_SIZE),
                    lastModifiedMs = cursor.getNullableLong(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                    isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR,
                    flags = cursor.getNullableLong(DocumentsContract.Document.COLUMN_FLAGS) ?: 0L
                )
            }
        }
    }

}

/**
 * 在连续写入期间暂存成功的父目录探测结果，缓存只保留很短时间
 */
internal class SafParentDocumentCache<T>(
    private val validateIntervalMs: Long = SAF_PARENT_DOCUMENT_CACHE_VALIDATE_INTERVAL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 64
) {
    private data class Entry<T>(
        val value: T,
        val cachedAtMs: Long
    )

    private val entries = object : LinkedHashMap<String, Entry<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<T>>?): Boolean {
            return size > maxEntries
        }
    }

    init {
        require(validateIntervalMs > 0L)
        require(maxEntries > 0)
    }

    fun getOrLoad(
        key: String,
        load: () -> T,
        shouldCache: (T) -> Boolean
    ): T {
        synchronized(entries) {
            val now = nowMs()
            entries[key]
                ?.takeIf { now - it.cachedAtMs <= validateIntervalMs }
                ?.let { return it.value }
            entries.remove(key)
            val loaded = load()
            if (shouldCache(loaded)) {
                entries[key] = Entry(value = loaded, cachedAtMs = now)
            }
            return loaded
        }
    }

    fun invalidate(key: String) {
        synchronized(entries) {
            entries.remove(key)
        }
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
        }
    }
}

private fun emptyStorageCapabilities() = StorageCapabilities(
    canRead = false,
    canWrite = false,
    canCreate = false,
    canDelete = false,
    canRename = false,
    canMove = false,
    canCopy = false,
    hasReliableSize = false,
    hasReliableLastModified = false
)

internal fun requireOpaqueDocumentId(documentId: String?): String = documentId
    ?: throw IllegalStateException("provider omitted document id")

private val SAF_DOCUMENT_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    DocumentsContract.Document.COLUMN_FLAGS
)

private fun Cursor.getNullableString(column: String): String? {
    val index = getColumnIndex(column)
    return if (index >= 0 && !isNull(index)) getString(index) else null
}

private fun Cursor.getNullableLong(column: String): Long? {
    val index = getColumnIndex(column)
    return if (index >= 0 && !isNull(index)) getLong(index) else null
}

internal const val SAF_UNRESOLVED_BACKUP_SUFFIX = ".unresolved"

/** 写入失败后无法证明目标名下文档归属：上层不能再按目标引用删除它 */
internal class SafReplacementUnresolvedException(message: String) : IllegalStateException(message)

internal fun Throwable.hasUnresolvedSafReplacement(): Boolean {
    val seen = HashSet<Throwable>()
    val pending = ArrayDeque<Throwable>().apply { add(this@hasUnresolvedSafReplacement) }
    while (pending.isNotEmpty()) {
        val error = pending.removeFirst()
        if (!seen.add(error)) continue
        if (error is SafReplacementUnresolvedException) return true
        error.cause?.let(pending::add)
        error.suppressed.forEach(pending::add)
    }
    return false
}

internal enum class SafTargetNameState { Free, Taken, Unknown, PermissionLost }

internal data class SafReplacementRestorePlan(
    val restoreBackup: Boolean,
    val quarantineBackup: Boolean,
    val unresolved: Boolean,
    val protectBackup: Boolean = false
)

/**
 * 自己的文档都删掉以后，按目标名的状态决定备份怎么处理。只有确认空着才改回原名；
 * 被占或不确定时备份另存、写入报告为“归属不明”
 */
internal fun planSafReplacementRestore(
    hasBackup: Boolean,
    targetName: SafTargetNameState
): SafReplacementRestorePlan = when (targetName) {
    SafTargetNameState.Free -> SafReplacementRestorePlan(
        restoreBackup = hasBackup,
        quarantineBackup = false,
        unresolved = false
    )
    // 名字被占：备份改名另存，清理和核对都不再认它
    SafTargetNameState.Taken -> SafReplacementRestorePlan(
        restoreBackup = false,
        quarantineBackup = hasBackup,
        unresolved = true
    )
    // 列不完整只是暂时看不清：备份原名留着并记入保护清单，下次写入前列清楚了再决定恢复还是保留
    SafTargetNameState.Unknown, SafTargetNameState.PermissionLost -> SafReplacementRestorePlan(
        restoreBackup = false,
        quarantineBackup = false,
        unresolved = true,
        protectBackup = hasBackup
    )
}

/**
 * SAF 替换失败、目标名下文档归属不明时留下的旧内容备份。只靠文件名表达"别删"不够：
 * 改名可能失败，列举可能暂时不完整。这里把备份的 URI 记在应用私有目录里，
 * 写入前的备份核对看到记录过的备份不会删除，确认目标名空着后才恢复并移出清单
 */
internal class SafProtectedBackupStore(private val file: java.io.File) {
    private val lock = Any()
    /** 没能落盘的保护：本进程内照样生效，下一次 protect/release 时再尝试写进清单 */
    private val unpersisted = linkedSetOf<String>()

    /**
     * 清单读不出来时不覆盖它：原记录还在文件里，读取恢复后照样生效。返回这条保护是否确实落盘；
     * 没落盘时本进程内仍按受保护处理，调用方应再用改名等不依赖清单的方式留住备份
     */
    fun protect(uri: Uri): Boolean = synchronized(lock) {
        val key = uri.toString()
        val current = readLocked()
        val persisted = when {
            current == null -> false
            key in current && unpersisted.isEmpty() -> true
            else -> writeLocked(current + unpersisted + key)
        }
        if (persisted) unpersisted.clear() else unpersisted += key
        persisted
    }

    fun release(uri: Uri) {
        synchronized(lock) {
            unpersisted -= uri.toString()
            val current = readLocked() ?: return
            if (uri.toString() !in current) return
            writeLocked(current - uri.toString())
        }
    }

    /** 读不出清单时按"受保护"处理：宁可留下备份，也不误删 */
    fun isProtected(uri: Uri): Boolean = synchronized(lock) {
        uri.toString() in unpersisted || readLocked()?.contains(uri.toString()) ?: true
    }

    fun hasAny(): Boolean = synchronized(lock) { unpersisted.isNotEmpty() || readLocked()?.isNotEmpty() ?: true }

    /** 只有明确的"文件不存在"才算空清单；File.exists() 在查询出错时也会返回 false，不能用它判断 */
    private fun readLocked(): Set<String>? = try {
        java.nio.file.Files.readAllLines(file.toPath(), Charsets.UTF_8).filter(String::isNotBlank).toSet()
    } catch (_: java.nio.file.NoSuchFileException) {
        emptySet()
    } catch (error: Exception) {
        NPLogger.e("SafStorageBackend", "受保护备份清单读取失败", error)
        null
    }

    private fun writeLocked(entries: Set<String>): Boolean {
        return runCatching {
            file.parentFile?.mkdirs()
            val temporary = java.io.File(file.parentFile, file.name + ".tmp")
            java.io.FileOutputStream(temporary).use { output ->
                output.write(entries.joinToString("\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) error("rename failed")
        }.onFailure { error -> NPLogger.e("SafStorageBackend", "受保护备份清单写入失败", error) }
            .isSuccess
    }

    companion object {
        private val stores = java.util.concurrent.ConcurrentHashMap<String, SafProtectedBackupStore>()

        fun forContext(context: Context): SafProtectedBackupStore {
            val file = java.io.File(context.applicationContext?.noBackupFilesDir ?: context.noBackupFilesDir, "saf-protected-backups.txt")
            return stores.getOrPut(file.absolutePath) { SafProtectedBackupStore(file) }
        }
    }
}
