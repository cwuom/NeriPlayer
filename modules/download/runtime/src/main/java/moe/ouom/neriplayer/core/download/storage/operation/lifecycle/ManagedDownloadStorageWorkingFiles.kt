package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import java.io.File
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadRecoveryFiles
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.stableKey

internal fun buildWorkingFileName(
    songKey: String,
    fileName: String,
    operationId: String? = null
): String {
    return ManagedDownloadRecoveryFiles.buildWorkingFileName(songKey, fileName, operationId)
}

internal fun createWorkingFile(
    context: Context,
    songKey: String,
    fileName: String,
    operationId: String? = null
): File {
    return ManagedDownloadRecoveryFiles.createWorkingFile(
        context,
        songKey,
        fileName,
        operationId
    )
}

internal fun buildWorkingHlsCheckpointFile(workingFile: File): File {
    return ManagedDownloadRecoveryFiles.buildWorkingHlsCheckpointFile(workingFile)
}

internal fun buildWorkingResumeMetadataFile(workingFile: File): File {
    return ManagedDownloadRecoveryFiles.buildWorkingResumeMetadataFile(workingFile)
}

internal fun shouldPreserveWorkingFileForResume(
    entry: File,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    return ManagedDownloadRecoveryFiles.shouldPreserveWorkingFileForResume(entry, nowMs)
}

internal fun shouldPreserveWorkingCheckpointForResume(
    entry: File,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    return ManagedDownloadRecoveryFiles.shouldPreserveWorkingCheckpointForResume(entry, nowMs)
}

internal fun saveWorkingResumeMetadata(
    workingFile: File,
    song: SongItem,
    operationId: String? = null
): Boolean {
    return ManagedDownloadRecoveryFiles.saveWorkingResumeMetadata(workingFile, song, operationId)
}

internal fun findWorkingFileForResume(
    context: Context,
    songKey: String
): File? {
    return ManagedDownloadRecoveryFiles.listPendingResumableDownloads(context)
        .firstOrNull { pending -> pending.song.stableKey() == songKey }
        ?.workingFile
}

internal fun readWorkingResumeFingerprint(workingFile: File): WorkingResumeFingerprint? {
    return ManagedDownloadRecoveryFiles.readWorkingResumeFingerprint(workingFile)
}

internal fun updateWorkingResumeFingerprint(
    workingFile: File,
    fingerprint: WorkingResumeFingerprint
): Boolean {
    return ManagedDownloadRecoveryFiles.updateWorkingResumeFingerprint(workingFile, fingerprint)
}

internal fun deleteWorkingResumeMetadata(workingFile: File?) {
    ManagedDownloadRecoveryFiles.deleteWorkingResumeMetadata(workingFile)
}

internal fun deleteWorkingDownloadArtifacts(workingFile: File?) {
    ManagedDownloadRecoveryFiles.deleteWorkingDownloadArtifacts(workingFile)
}

internal fun deletePendingWorkingDownloadArtifacts(
    context: Context,
    songKeys: Collection<String>
): Set<String> {
    return ManagedDownloadRecoveryFiles.deletePendingWorkingDownloadArtifacts(context, songKeys)
}

internal fun deletePendingWorkingDownloadArtifactsInDirectory(
    stagingDir: File,
    songKeys: Collection<String>
): Set<String> {
    return ManagedDownloadRecoveryFiles.deletePendingWorkingDownloadArtifactsInDirectory(stagingDir, songKeys)
}

internal fun listPendingResumableDownloads(context: Context): List<PendingResumableDownload> {
    return ManagedDownloadRecoveryFiles.listPendingResumableDownloads(context)
}

internal fun upsertPendingDownloadQueue(
    context: Context,
    songs: List<SongItem>,
    userInitiated: Boolean = false,
    requiresWifiNetwork: Boolean = true,
    downloadAudioQuality: DownloadAudioQualitySelection? = null
): List<String> {
    return ManagedDownloadRecoveryFiles.upsertPendingDownloadQueue(
        context = context,
        songs = songs,
        userInitiated = userInitiated,
        requiresWifiNetwork = requiresWifiNetwork,
        downloadAudioQuality = downloadAudioQuality
    )
}

internal fun listPendingQueuedDownloads(context: Context): List<PendingDownloadQueueEntry> {
    return ManagedDownloadRecoveryFiles.listPendingQueuedDownloads(context)
}

internal fun countPendingQueuedDownloads(context: Context): Int {
    return ManagedDownloadRecoveryFiles.countPendingQueuedDownloads(context)
}

internal fun findQueuedOperationIdForSong(context: Context, songKey: String): String? {
    return ManagedDownloadRecoveryFiles.findQueuedOperationIdForSong(context, songKey)
}

internal fun removePendingDownloadQueueEntries(
    context: Context,
    songKeys: Collection<String>
) {
    ManagedDownloadRecoveryFiles.removePendingDownloadQueueEntries(context, songKeys)
}

internal fun removePendingDownloadQueueOperationIds(
    context: Context,
    operationIds: Collection<String>
) {
    ManagedDownloadRecoveryFiles.removePendingDownloadQueueOperationIds(
        context,
        operationIds
    )
}

internal fun clearPendingDownloadQueue(context: Context) {
    ManagedDownloadRecoveryFiles.clearPendingDownloadQueue(context)
}

internal fun listPendingResumableDownloadsInDirectory(
    stagingDir: File,
    nowMs: Long = System.currentTimeMillis()
): List<PendingResumableDownload> {
    return ManagedDownloadRecoveryFiles.listPendingResumableDownloadsInDirectory(stagingDir, nowMs)
}

