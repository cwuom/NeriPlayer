package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry

internal val pendingAudioWriteNames = ManagedDownloadPendingAudioWriteNames()

data class StoredEntry(
    override val name: String,
    override val reference: String,
    override val mediaUri: String,
    override val localFilePath: String?,
    override val sizeBytes: Long,
    override val lastModifiedMs: Long,
    /** Provider 没有返回可信大小时为 false */
    override val sizeKnown: Boolean = true,
    override val isDirectory: Boolean = false
) : DownloadLibraryEntry {
    override val isPendingAudioWrite: Boolean
        get() = ManagedDownloadPendingAudioWriteNames.isArtifactName(name)
    override val logicalName: String
        get() = pendingAudioWriteNames.logicalAudioName(name)
    override val extension: String
        get() = if (isPendingAudioWrite) {
            ""
        } else {
            name.substringAfterLast('.', "").lowercase()
        }
    override val nameWithoutExtension: String
        get() = logicalName.substringBeforeLast('.', logicalName)
    override val playbackUri: String
        get() = mediaUri.takeUnless { isPendingAudioWrite }.orEmpty()
    override val displayName: String
        get() = logicalName
}
