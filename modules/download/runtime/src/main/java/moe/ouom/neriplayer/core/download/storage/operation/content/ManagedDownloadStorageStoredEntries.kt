package moe.ouom.neriplayer.core.download.storage.operation.content

import androidx.documentfile.provider.DocumentFile
import java.io.File
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageStat

internal fun StorageStat.toStoredEntryForBackend(fileRoot: File?): StoredEntry {
    val reference = when (val value = reference) {
        is StorageReference.FileRef -> fileRoot?.let { File(it, value.logicalPath).absolutePath }
            ?: value.logicalPath
        is StorageReference.SafRef -> value.uri.toString()
    }
    val localPath = (this.reference as? StorageReference.FileRef)
        ?.let { fileRoot?.let { root -> File(root, it.logicalPath).absolutePath } }
    return StoredEntry(
        name = displayName,
        reference = reference,
        mediaUri = reference,
        localFilePath = localPath,
        sizeBytes = sizeBytes ?: 0L,
        lastModifiedMs = lastModifiedMs ?: 0L,
        sizeKnown = sizeBytes != null,
        isDirectory = isDirectory
    )
}

internal fun File.toStoredEntry(): StoredEntry {
    return ManagedDownloadStoredEntryMapper.fromFile(this)
}

internal fun QueriedTreeChild.toStoredEntry(): StoredEntry {
    return ManagedDownloadStoredEntryMapper.fromTreeChild(this)
}

internal fun storedEntryFromTreeChild(
    name: String,
    documentReference: String,
    sizeBytes: Long,
    lastModifiedMs: Long,
    isDirectory: Boolean
): StoredEntry {
    return ManagedDownloadStoredEntryMapper.fromTreeChild(
        name = name,
        documentReference = documentReference,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        isDirectory = isDirectory
    )
}

internal fun DocumentFile.toStoredEntry(
    knownName: String? = null,
    knownSizeBytes: Long? = null,
    knownLastModifiedMs: Long? = null,
    knownIsDirectory: Boolean? = null
): StoredEntry? {
    return ManagedDownloadStoredEntryMapper.fromDocumentFile(
        documentFile = this,
        knownName = knownName,
        knownSizeBytes = knownSizeBytes,
        knownLastModifiedMs = knownLastModifiedMs,
        knownIsDirectory = knownIsDirectory
    )
}

