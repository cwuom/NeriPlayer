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

    internal suspend fun replaceKnownRecoverable(
        target: StorageTarget.SafTarget,
        existingReference: StorageReference.SafRef,
        writer: suspend (OutputStream) -> Unit
    ): StorageWriteResult {
        return writeSafRecoverable(
            safTarget = target,
            expectedAbsent = false,
            knownExistingReference = existingReference,
            writer = writer
        ).logWriteFailure(target)
    }

    private suspend fun writeSafRecoverable(
        safTarget: StorageTarget.SafTarget,
        expectedAbsent: Boolean,
        knownExistingReference: StorageReference.SafRef? = null,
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
            return@withContext StorageWriteResult.PermissionLost.causedBy("create", error)
        } catch (error: UnsupportedOperationException) {
            invalidateParentDocument(parentUri)
            return@withContext StorageWriteResult.Unsupported("provider create")
        } catch (error: Throwable) {
            invalidateParentDocument(parentUri)
            return@withContext StorageWriteResult.ProviderFailure(error)
        } ?: run {
            invalidateParentDocument(parentUri)
            return@withContext StorageWriteResult.ProviderFailure(
                IllegalStateException("provider refused temporary file creation")
            )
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

        val output = try {
            context.contentResolver.openOutputStream(temporaryUri, "w")
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            return@withContext cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.PermissionLost.causedBy("open", error)
            )
        } catch (error: FileNotFoundException) {
            return@withContext cleanupTemporarySafWriteFailure(
                temporaryUri,
                when (classifySafFileNotFound(error)) {
                    SafFileFailure.Missing -> StorageWriteResult.Missing
                    SafFileFailure.OutOfScope -> StorageWriteResult.OutOfScope
                    SafFileFailure.PermissionLost -> StorageWriteResult.PermissionLost
                    SafFileFailure.ProviderFailure -> StorageWriteResult.ProviderFailure(error)
                }
            )
        } catch (error: Throwable) {
            return@withContext cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(error)
            )
        } ?: run {
            return@withContext cleanupTemporarySafWriteFailure(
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
            return@withContext cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(error)
            )
        }

        // 目标状态已知且名字不会被 Provider 改写时，同目录不同文件名的提交可以并行；
        // 其余情况（要列目录对账备份、名字可能被改写）仍独占整个目录
        val writeResult = ManagedDownloadTreeMutationLocks.withCommitLock(
            baseUri = parentUri,
            displayName = safTarget.displayName,
            targetStateKnown = expectedAbsent || knownExistingReference != null
        ) commit@{
        val temporaryStat = when (val result = queryDocument(temporaryUri)) {
            SafQueryResult.Missing -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(
                        IllegalStateException("temporary file disappeared after write")
                    )
                )
            }
            SafQueryResult.OutOfScope -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.OutOfScope
                )
            }
            SafQueryResult.PermissionLost -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.PermissionLost
                )
            }
            is SafQueryResult.ProviderFailure -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(result.error)
                )
            }
            is SafQueryResult.Found -> result.document
        }
        if (temporaryStat.isDirectory) {
            return@commit cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.ProviderFailure(
                    IllegalStateException("provider created a directory for a file write")
                )
            )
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

        if (!expectedAbsent && knownExistingReference == null) {
            reconcileSafBackupBeforeWrite(parentUri, safTarget.displayName)?.let { result ->
                return@commit cleanupTemporarySafWriteFailure(temporaryUri, result)
            }
        }

        val existingTarget = if (expectedAbsent) {
            null
        } else if (knownExistingReference != null) {
            when (val existing = queryDocument(knownExistingReference.uri)) {
                SafQueryResult.Missing -> {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(
                            StorageTargetChangedException(
                                "known SAF target disappeared: ${safTarget.displayName}"
                            )
                        )
                    )
                }
                SafQueryResult.OutOfScope -> {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.OutOfScope
                    )
                }
                SafQueryResult.PermissionLost -> {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.PermissionLost
                    )
                }
                is SafQueryResult.ProviderFailure -> {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(existing.error)
                    )
                }
                is SafQueryResult.Found -> {
                    if (existing.document.displayName != safTarget.displayName) {
                        return@commit cleanupTemporarySafWriteFailure(
                            temporaryUri,
                            StorageWriteResult.ProviderFailure(
                                StorageTargetChangedException(
                                    "known SAF target changed name: " +
                                        "expected=${safTarget.displayName} " +
                                        "actual=${existing.document.displayName}"
                                )
                            )
                        )
                    }
                    existing.document.toStat(knownExistingReference.uri)
                }
            }
        } else when (val children = queryChildren(parentUri)) {
            is SafChildrenResult.Found -> children.entries.firstOrNull {
                it.displayName == safTarget.displayName
            }
            SafChildrenResult.Missing -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(
                        IllegalStateException("provider lost parent children during write")
                    )
                )
            }
            SafChildrenResult.OutOfScope -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.OutOfScope
                )
            }
            SafChildrenResult.PermissionLost -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.PermissionLost
                )
            }
            is SafChildrenResult.ProviderFailure -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.ProviderFailure(children.error)
                )
            }
        }
        if (existingTarget?.isDirectory == true) {
            return@commit cleanupTemporarySafWriteFailure(
                temporaryUri,
                StorageWriteResult.Unsupported("target directory exists")
            )
        }
        val canRename = temporaryStat.flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME.toLong() != 0L
        if (expectedAbsent && canRename) {
            return@commit commitSafCreateOnlyByRename(
                temporaryUri = temporaryUri,
                displayName = safTarget.displayName
            )
        }
        when (chooseSafWriteCommitMode(canRename, existingTarget != null)) {
            SafWriteCommitMode.Unsupported -> {
                return@commit cleanupTemporarySafWriteFailure(
                    temporaryUri,
                    StorageWriteResult.Unsupported("provider rename")
                )
            }
            SafWriteCommitMode.DirectCreate -> {
                var directTargetUri: Uri? = null
                try {
                    val finalUri = when (val createResult = createDirectSafTarget(
                        parentUri = parentUri,
                        mimeType = safTarget.mimeType,
                        displayName = safTarget.displayName
                    )) {
                        is DirectSafCreateResult.Created -> createResult.uri
                        DirectSafCreateResult.Unsupported -> {
                            return@commit cleanupTemporarySafWriteFailure(
                                temporaryUri,
                                StorageWriteResult.Unsupported("provider direct create")
                            )
                        }
                        DirectSafCreateResult.PermissionLost -> {
                            return@commit cleanupTemporarySafWriteFailure(
                                temporaryUri,
                                StorageWriteResult.PermissionLost
                            )
                        }
                        is DirectSafCreateResult.ProviderFailure -> {
                            return@commit cleanupTemporarySafWriteFailure(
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
                            return@commit if (temporaryCleanupError == null) {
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
                            return@commit cleanupError?.let(::storageWriteFailure)
                                ?: StorageWriteResult.PermissionLost
                        }
                        is DirectSafCopyResult.ProviderFailure -> {
                            val cleanupError = cleanupDirectSafCreateFailure(
                                directTargetUri = finalUri,
                                temporaryUri = temporaryUri
                            )
                            return@commit cleanupError?.let(::storageWriteFailure)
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
            SafWriteCommitMode.AtomicRename -> Unit
        }

        val backupUri = existingTarget?.reference
            ?.let { it as? StorageReference.SafRef }
            ?.uri
            ?.let { existingUri ->
                val backupName = if (knownExistingReference == null) {
                    safBackupName(safTarget.displayName)
                } else {
                    ".${safTarget.displayName}.${UUID.randomUUID()}.backup"
                }
                val renamedUri = try {
                    DocumentsContract.renameDocument(context.contentResolver, existingUri, backupName)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SecurityException) {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.PermissionLost.causedBy("rename_to_backup", error)
                    )
                } catch (error: UnsupportedOperationException) {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.Unsupported("provider rename")
                    )
                } catch (error: Throwable) {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.ProviderFailure(error)
                    )
                } ?: run {
                    return@commit cleanupTemporarySafWriteFailure(
                        temporaryUri,
                        StorageWriteResult.Unsupported("provider rename")
                    )
                }
                confirmSafDocumentName(renamedUri, backupName)?.let { error ->
                    val restoreError = restoreBackupAndConfirm(
                        uri = renamedUri,
                        displayName = safTarget.displayName
                    )
                    val temporaryCleanupError = deleteSafDocumentAndConfirm(temporaryUri)
                    return@commit restoreError?.let(::storageWriteFailure)
                        ?: temporaryCleanupError?.let(::storageWriteFailure)
                        ?: storageWriteFailure(error)
                }
                renamedUri
            }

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
            return@commit rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.PermissionLost.causedBy("rename_to_target", error)
            )
        } catch (error: UnsupportedOperationException) {
            return@commit rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.Unsupported("provider rename")
            )
        } catch (error: Throwable) {
            return@commit rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.ProviderFailure(error)
            )
        } ?: run {
            return@commit rollbackSafReplacement(
                parentUri = parentUri,
                temporaryUri = temporaryUri,
                finalUri = null,
                backupUri = backupUri,
                displayName = safTarget.displayName,
                initialResult = StorageWriteResult.Unsupported("provider rename")
            )
        }

        when (val result = queryDocument(finalUri)) {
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
                return@commit rollbackSafReplacement(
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
                SafChildrenResult.Found(entries)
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
            is SafChildrenResult.Found -> result.entries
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
        val backups = children.filter { entry ->
            isSafBackupName(entry.displayName, displayName)
        }
        if (backups.isEmpty()) {
            return null
        }
        val finalExists = children.any { entry -> entry.displayName == displayName }
        if (finalExists) {
            backups.forEach { backup ->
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
        val observedFinalUri = finalUri ?: when (
            val owned = findOwnedRenamedTemporary(parentUri, temporaryUri, displayName)
        ) {
            OwnedRenamedTemporary.RenamedInPlace -> temporaryUri
            OwnedRenamedTemporary.NotRenamed, OwnedRenamedTemporary.NameFree -> null
            OwnedRenamedTemporary.NameTakenUnproven -> {
                // 临时文件的 URI 已经查不到，目标名下又有一个文档：它多半是改了名的临时文件，
                // 但无法证明。不删它，也不把备份改回原名去和它抢名字；旧内容留在备份里
                NPLogger.w(
                    "SafStorageBackend",
                    "SAF 替换失败后无法确认同名文件归属，保留同名文件和备份: $displayName, backup=$backupUri"
                )
                return StorageWriteResult.ProviderFailure(
                    IllegalStateException("SAF 替换失败后同名文件归属不明: $displayName")
                )
            }
            OwnedRenamedTemporary.OutOfScope -> return StorageWriteResult.OutOfScope
            OwnedRenamedTemporary.PermissionLost -> return StorageWriteResult.PermissionLost
            is OwnedRenamedTemporary.ProviderFailure -> {
                return StorageWriteResult.ProviderFailure(owned.error)
            }
        }
        observedFinalUri?.let { uri ->
            deleteSafDocumentAndConfirm(uri)?.let { error ->
                return storageWriteFailure(error)
            }
        }
        val temporaryCleanupError = deleteSafDocumentAndConfirm(temporaryUri)
        val backupRestoreError = backupUri?.let { uri ->
            restoreBackupAndConfirm(uri, displayName)?.also { NPLogger.e("SafStorageBackend", "SAF 替换失败后旧文件未能恢复，只剩备份: $displayName, backup=$uri", it) }
        }
        return temporaryCleanupError?.let(::storageWriteFailure)
            ?: backupRestoreError?.let(::storageWriteFailure)
            ?: initialResult
    }

    /**
     * 临时文件改名到目标名的调用抛错或没返回新 URI 时，改名可能已经生效。只认 URI 本身：
     * 临时文件的 URI 还在且已叫目标名，说明原地改名成功，那就是自己的文件；还叫临时名，
     * 说明没改成。URI 查不到时目标名下的文档无法证明归属，只看名字是否空着
     */
    private fun findOwnedRenamedTemporary(
        parentUri: Uri,
        temporaryUri: Uri,
        displayName: String
    ): OwnedRenamedTemporary {
        val temporaryName = when (val temporary = queryDocument(temporaryUri)) {
            is SafQueryResult.Found -> temporary.document.displayName
            SafQueryResult.Missing -> null
            SafQueryResult.OutOfScope -> return OwnedRenamedTemporary.OutOfScope
            SafQueryResult.PermissionLost -> return OwnedRenamedTemporary.PermissionLost
            is SafQueryResult.ProviderFailure -> return OwnedRenamedTemporary.ProviderFailure(temporary.error)
        }
        val nameTaken = if (temporaryName != null) {
            false
        } else {
            when (val children = queryChildren(parentUri)) {
                is SafChildrenResult.Found -> children.entries.any { it.displayName == displayName }
                SafChildrenResult.Missing -> false
                SafChildrenResult.OutOfScope -> return OwnedRenamedTemporary.OutOfScope
                SafChildrenResult.PermissionLost -> return OwnedRenamedTemporary.PermissionLost
                is SafChildrenResult.ProviderFailure -> return OwnedRenamedTemporary.ProviderFailure(children.error)
            }
        }
        return classifyUnconfirmedSafRename(temporaryName, displayName, nameTaken)
    }

    internal sealed interface OwnedRenamedTemporary {
        /** 临时文件 URI 没变，已经叫目标名：就是自己的文件 */
        data object RenamedInPlace : OwnedRenamedTemporary
        /** 临时文件还叫临时名：改名没有发生 */
        data object NotRenamed : OwnedRenamedTemporary
        /** 临时文件 URI 查不到，目标名空着：可以放心把备份改回原名 */
        data object NameFree : OwnedRenamedTemporary
        /** 临时文件 URI 查不到，目标名被占：无法证明归属，保留现场 */
        data object NameTakenUnproven : OwnedRenamedTemporary
        data object OutOfScope : OwnedRenamedTemporary
        data object PermissionLost : OwnedRenamedTemporary
        data class ProviderFailure(val error: Throwable) : OwnedRenamedTemporary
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
        data class Found(val entries: List<StorageStat>) : SafChildrenResult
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

/**
 * 改名调用失败后，按临时文件 URI 现在的名字（查不到为 null）和目标名是否被占，判断现场。
 * 大小、修改时间都不能当作归属证明
 */
internal fun classifyUnconfirmedSafRename(
    temporaryCurrentName: String?,
    targetName: String,
    targetNameTaken: Boolean
): SafStorageBackend.OwnedRenamedTemporary = when {
    temporaryCurrentName == targetName -> SafStorageBackend.OwnedRenamedTemporary.RenamedInPlace
    temporaryCurrentName != null -> SafStorageBackend.OwnedRenamedTemporary.NotRenamed
    targetNameTaken -> SafStorageBackend.OwnedRenamedTemporary.NameTakenUnproven
    else -> SafStorageBackend.OwnedRenamedTemporary.NameFree
}
