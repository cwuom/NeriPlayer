package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.mimeTypeFromName
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult

internal class ManagedDownloadStorageAssetWrites(
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal fun commitCoverBytes(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String?
    ): StoredEntry? {
        return commitCoverBytesImpl(context, bytes, fileName, mimeType)
    }

    internal suspend fun persistRemoteCoverStream(
        context: Context,
        input: InputStream,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null
    ): String? = persistRemoteCoverStreamImpl(context, input, fileName, mimeType, expectedSizeBytes)

    internal fun overwriteLyric(context: Context, fileName: String, content: String): String? {
        return saveLyricTextBlocking(context, fileName, content)
    }

    internal fun commitCoverBytesImpl(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String?
    ): StoredEntry? {
        if (bytes.isEmpty()) {
            return null
        }
        return writeSubdirectoryBytesBlocking(
            context = context,
            subdirectory = COVER_SUBDIRECTORY,
            displayName = fileName,
            bytes = bytes,
            mimeType = mimeTypeFromName(fileName, mimeType)
        )
    }

    internal suspend fun persistRemoteCoverStreamImpl(
        context: Context,
        input: InputStream,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null
    ): String? = withContext(Dispatchers.IO) {
        writeSubdirectoryStreamBlocking(
            context = context,
            subdirectory = COVER_SUBDIRECTORY,
            displayName = fileName,
            input = input,
            mimeType = mimeTypeFromName(fileName, mimeType),
            expectedSizeBytes = expectedSizeBytes
        )?.reference
    }

    internal fun saveLyricTextBlocking(context: Context, displayName: String, content: String): String? {
        return writeSubdirectoryBytesBlocking(
            context = context,
            subdirectory = LYRIC_SUBDIRECTORY,
            displayName = displayName,
            bytes = content.toByteArray(Charsets.UTF_8),
            mimeType = mimeTypeFromName(displayName, null)
        )?.reference
    }


    internal fun writeSubdirectoryBytesBlocking(
        context: Context,
        subdirectory: String,
        displayName: String,
        bytes: ByteArray,
        mimeType: String
    ): StoredEntry? {
        return commitWriter.writeSubdirectoryBytes(
            context = context,
            root = directoryAccess.resolveRootBlocking(context),
            subdirectory = subdirectory,
            displayName = displayName,
            bytes = bytes,
            mimeType = mimeType
        ).also { entry ->
            updateSnapshotAfterSubdirectoryWrite(context, subdirectory, entry)
        }
    }

    internal fun writeSubdirectoryStreamBlocking(
        context: Context,
        subdirectory: String,
        displayName: String,
        input: InputStream,
        mimeType: String,
        expectedSizeBytes: Long?
    ): StoredEntry? {
        return commitWriter.writeSubdirectoryStream(
            context = context,
            root = directoryAccess.resolveRootBlocking(context),
            subdirectory = subdirectory,
            displayName = displayName,
            mimeType = mimeType,
            input = input,
            expectedSizeBytes = expectedSizeBytes
        ).also { entry ->
            updateSnapshotAfterSubdirectoryWrite(context, subdirectory, entry)
        }
    }

    internal fun updateSnapshotAfterSubdirectoryWrite(
        context: Context,
        subdirectory: String,
        entry: StoredEntry?
    ) {
        entry ?: return
        val bucket = when (subdirectory) {
            COVER_SUBDIRECTORY -> SnapshotEntryBucket.COVER
            LYRIC_SUBDIRECTORY -> SnapshotEntryBucket.LYRIC
            else -> null
        }
        if (bucket == null || !snapshotPublication.updateSnapshotCacheAfterStoredEntryWrite(context, entry, bucket)) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
    }



}

internal suspend fun writeTextThroughBackend(
    context: Context,
    root: RootHandle,
    displayName: String,
    content: String,
    temporaryWriteOwnerName: String? = null
): StorageWriteResult {
    val backend: StorageBackend
    val target: StorageTarget
    when (root) {
        is RootHandle.FileRoot -> {
            backend = FileStorageBackend(root.dir)
            target = StorageTarget.FileTarget(
                logicalPath = displayName,
                temporaryWriteOwnerName = temporaryWriteOwnerName
            )
        }
        is RootHandle.TreeRoot -> {
            backend = SafStorageBackend(context)
            target = StorageTarget.SafTarget(
                parent = StorageReference.SafRef(root.tree.uri),
                displayName = displayName,
                mimeType = "application/octet-stream",
                temporaryWriteOwnerName = temporaryWriteOwnerName
            )
        }
    }
    return backend.writeRecoverable(target) { output ->
        output.write(content.toByteArray(Charsets.UTF_8))
    }
}
