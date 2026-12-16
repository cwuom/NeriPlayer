package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.BackendReference
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.readPreservingBlockFailure
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

internal class ManagedDownloadStorageReferenceAccess(
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess
) {
    internal suspend fun snapshotRootKeyForOperation(
        context: Context,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): String? = snapshotRootKeyForOperationImpl(context, directoryUri, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun snapshotRootKeyForOperationImpl(
        context: Context,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val root = directoryAccess.resolveRootForOperation(
            context = context.applicationContext,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing,
            unavailableMessage = "读取操作源目录身份失败, 保留恢复凭据"
        ) ?: return@withContext null
        rootKeyForResolvedRoot(root)
    }
}

internal suspend fun readText(context: Context, reference: String): String? = withContext(Dispatchers.IO) {
    readTextInternal(context, reference)
}

internal suspend fun hasReadableContent(
    context: Context,
    entry: StoredEntry
): Boolean = hasReadableContentImpl(context, entry)

internal fun toPlayableUri(reference: String?): String? {
    if (reference.isNullOrBlank()) return null
    return if (reference.startsWith("/")) {
        Uri.fromFile(File(reference)).toString()
    } else {
        reference
    }
}

internal fun resolveStoredEntryPlaybackUri(
    entry: StoredEntry,
    allowPending: Boolean = false
): String? {
    return resolveStoredEntryPlaybackUriImpl(entry, allowPending)
}

internal suspend fun <T> readStoredEntryForMigration(
    context: Context,
    entry: StoredEntry,
    block: suspend (InputStream) -> T
): StorageLookupResult<Result<T>> {
    return readStoredEntryForMigrationImpl(context, entry, block)
}

internal fun Throwable.toMigrationDeletionResult(): StorageMutationResult {
    return if (this is SecurityException) {
        StorageMutationResult.PermissionLost
    } else {
        StorageMutationResult.ProviderFailure(this)
    }
}

internal fun StorageMutationResult.isConfirmedStorageMutation(): Boolean {
    return this is StorageMutationResult.Deleted || this is StorageMutationResult.Missing
}

internal fun isMissingManagedDocumentFailure(error: Throwable): Boolean {
    return ManagedDownloadReferenceIo.isMissingDocumentFailure(error)
}

internal suspend fun hasReadableContentImpl(
    context: Context,
    entry: StoredEntry
): Boolean = withContext(Dispatchers.IO) {
    if (entry.isDirectory) {
        return@withContext false
    }
    if (entry.sizeBytes > 0L) {
        return@withContext inspectStorageReference(
            context,
            entry.reference
        ) == ManagedDownloadReferenceIo.AccessResult.Accessible
    }
    try {
        when (
            val result = readStoredEntryForMigration(context, entry) { input ->
                input.read() != -1
            }
        ) {
            is StorageLookupResult.Found -> result.value.getOrThrow()
            else -> false
        }
    } catch (error: java.util.concurrent.CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.fallback(TAG, "读取文件内容失败，按不可读处理: name=${entry.name}", error)
        false
    }
}

internal fun resolveStoredEntryPlaybackUriImpl(
    entry: StoredEntry,
    allowPending: Boolean = false
): String? {
    if (entry.isPendingAudioWrite && !allowPending) {
        return null
    }
    val mediaReference = entry.mediaUri
        .trim()
        .takeIf(::isLocalStorageReference)
    val storageReference = entry.reference
        .trim()
        .takeIf(::isLocalStorageReference)
    // 调用方会在需要时把绝对路径转换为 file URI，这里保持原始引用，
    // 也让 Room/JSON 恢复逻辑不依赖 Android Uri 实现
    return mediaReference ?: storageReference
}

internal suspend fun <T> readStoredEntryForMigrationImpl(
    context: Context,
    entry: StoredEntry,
    block: suspend (InputStream) -> T
): StorageLookupResult<Result<T>> {
    val target = backendReference(context, entry.reference)
        ?: return StorageLookupResult.OutOfScope
    return target.backend.readPreservingBlockFailure(target.reference, block)
}

internal fun readTextInternal(context: Context, reference: String): String? {
    return runBlocking(Dispatchers.IO) {
        readTextInternalSuspending(context, reference)
    }
}

internal suspend fun readTextInternalSuspending(
    context: Context,
    reference: String
): String? {
    val target = backendReference(context, reference) ?: return null
    return when (val result = target.backend.read(target.reference) { input ->
        input.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }) {
        is StorageLookupResult.Found -> {
            result.value
        }
        StorageLookupResult.Missing -> null
        StorageLookupResult.PermissionLost -> {
            throw SecurityException("storage permission lost: $reference")
        }
        is StorageLookupResult.ProviderFailure -> {
            // DocumentsProvider 可能把已经删除的 child 包装成
            // IllegalArgumentException。它不是 root 故障，不能让一次陈旧
            // sidecar 读取升级为未捕获异常或阻塞整批扫描
            // 未知 FileNotFound 只能由同一完整引用的精确查询确认缺失，不能猜测暂时不可读的文档
            val confirmedMissing = ManagedDownloadReferenceIo.isMissingDocumentFailure(result.error) ||
                (generateSequence(result.error) { it.cause }.any { it is FileNotFoundException } &&
                    !ManagedDownloadReferenceIo.isPermissionDocumentFailure(result.error) &&
                    target.backend.stat(target.reference) == StorageLookupResult.Missing)
            if (confirmedMissing) {
                NPLogger.d(
                    TAG,
                    "读取托管文本时确认文件已不存在，按缺失处理: reference=$reference"
                )
                null
            } else {
                throw ManagedDownloadRootProviderException(reference, result.error)
            }
        }
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.Unsupported -> null
    }
}

internal fun inspectStorageReference(
    context: Context,
    reference: String?
): ManagedDownloadReferenceIo.AccessResult {
    val target = backendReference(context, reference)
        ?: return ManagedDownloadReferenceIo.AccessResult.Missing
    return try {
        runBlocking(Dispatchers.IO) {
            when (val result = target.backend.stat(target.reference)) {
                is StorageLookupResult.Found -> {
                    ManagedDownloadReferenceIo.AccessResult.Accessible
                }
                StorageLookupResult.Missing -> {
                    ManagedDownloadReferenceIo.AccessResult.Missing
                }
                StorageLookupResult.PermissionLost -> {
                    ManagedDownloadReferenceIo.AccessResult.PermissionLost
                }
                is StorageLookupResult.ProviderFailure -> {
                    ManagedDownloadReferenceIo.AccessResult.ProviderFailure(result.error)
                }
                StorageLookupResult.OutOfScope -> {
                    ManagedDownloadReferenceIo.AccessResult.ProviderFailure(
                        IllegalArgumentException("storage reference out of scope")
                    )
                }
                is StorageLookupResult.Unsupported -> {
                    ManagedDownloadReferenceIo.AccessResult.ProviderFailure(
                        UnsupportedOperationException(result.operation)
                    )
                }
            }
        }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: SecurityException) {
        ManagedDownloadReferenceIo.AccessResult.PermissionLost
    } catch (error: Throwable) {
        ManagedDownloadReferenceIo.AccessResult.ProviderFailure(error)
    }
}

internal fun backendReference(
    context: Context,
    rawReference: String?
): BackendReference? {
    val normalized = rawReference?.trim()?.takeIf(String::isNotBlank) ?: return null
    val uri = runCatching { normalized.toUri() }.getOrNull()
    if (uri?.scheme.equals("content", ignoreCase = true) && uri != null) {
        return BackendReference(
            backend = SafStorageBackend(context),
            reference = StorageReference.SafRef(uri)
        )
    }
    val path = when {
        normalized.startsWith("/", ignoreCase = false) -> normalized
        uri?.scheme?.equals("file", ignoreCase = true) == true -> uri.path
        else -> normalized
    }?.takeIf(String::isNotBlank) ?: return null
    val file = File(path)
    val parent = file.parentFile ?: return null
    return BackendReference(
        backend = FileStorageBackend(parent),
        reference = StorageReference.FileRef(file.name)
    )
}

internal fun storageReferenceForInspection(entry: StoredEntry): String {
    return resolveStoredEntryPlaybackUri(entry, allowPending = true)
        ?: entry.reference
}

internal fun isLocalStorageReference(reference: String): Boolean {
    return reference.startsWith("/") ||
        reference.startsWith("content:", ignoreCase = true) ||
        reference.startsWith("file:", ignoreCase = true)
}
