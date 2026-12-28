package moe.ouom.neriplayer.core.download.storage.backend

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceGuard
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
    ): StorageWriteResult = writeRecoverable(target, null, writer)

    internal suspend fun writeRecoverable(
        target: StorageTarget,
        expectedSizeBytes: Long?,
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
                        expectedAdditionalBytes = expectedSizeBytes
                            ?.coerceAtMost(DownloadStorageSpaceGuard.DEFAULT_UNKNOWN_RESERVATION_BYTES)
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
