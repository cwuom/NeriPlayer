package moe.ouom.neriplayer.core.player.download

import java.io.File
import java.security.MessageDigest
import moe.ouom.neriplayer.core.player.download.network.newDownloadTrafficAccumulator
import moe.ouom.neriplayer.core.player.download.playback.resolveVisibleDownloadFileName
// 端口方法与顶层实现同名，别名让 override 调用到顶层实现而不是递归调用自己
import moe.ouom.neriplayer.core.player.download.runtime.resolveWorkingFileBytes as workingFileBytes
import moe.ouom.neriplayer.core.player.download.runtime.storageSpaceOwnerKey as spaceOwnerKey
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadFileTransfer
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadHlsTransfer
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator
import okhttp3.OkHttpClient
import okhttp3.Request

internal object AudioDownloadManagerTransferPort :
    AudioDownloadHlsTransfer.Hooks,
    AudioDownloadFileTransfer.Hooks {
    override fun markTransferNetworkActivity(
        operationId: String?,
        attemptId: Long?,
        songKey: String,
        transferGeneration: Long?
    ) {
        AudioDownloadManager.transferCycle.markTransferNetworkActivity(
            operationId = operationId,
            attemptId = attemptId,
            songKey = songKey,
            transferGeneration = transferGeneration
        )
    }

    override fun <T> executeTrackedCall(
        client: okhttp3.OkHttpClient,
        request: Request,
        songKey: String,
        operationId: String?,
        block: (okhttp3.Response) -> T
    ): T = AudioDownloadManager.cancellation.executeTrackedCall(
        client = client,
        request = request,
        songKey = songKey,
        operationId = operationId,
        block = block
    )

    override fun ensureDownloadNotCancelled(
        songId: Long,
        songKey: String,
        destFile: File,
        batchSessionId: Long?,
        attemptId: Long?,
        operationId: String?
    ) {
        AudioDownloadManager.cancellation.ensureDownloadNotCancelled(
            songId = songId,
            songKey = songKey,
            destFile = destFile,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = operationId
        )
    }

    override fun <T> withWorkingFileMutation(
        songKey: String,
        stage: String,
        batchSessionId: Long?,
        attemptId: Long?,
        operationId: String?,
        block: () -> T
    ): T = AudioDownloadManager.cancellation.withNetworkPolicyMutationPermit(
        songKey = songKey,
        stage = stage,
        batchSessionId = batchSessionId,
        attemptId = attemptId,
        operationId = operationId,
        block = block
    )

    override fun resolveHlsResumeState(
        destFile: File,
        playlistFingerprint: String,
        operationId: String
    ): HlsResumeState? = AudioDownloadManager.hlsResumeStore.resolve(
        destFile = destFile,
        playlistFingerprint = playlistFingerprint,
        operationId = operationId
    )

    override fun isHlsResumeStateCompatible(
        state: HlsResumeState,
        actualFileLength: Long,
        actualPrefixSha256: String,
        segmentCount: Int
    ): Boolean = AudioDownloadManager.hlsResumeStore.isCompatible(
        state = state,
        actualFileLength = actualFileLength,
        actualPrefixSha256 = actualPrefixSha256,
        segmentCount = segmentCount
    )

    override fun sha256FilePrefix(file: File, byteCount: Long): String =
        AudioDownloadManager.hlsResumeStore.sha256FilePrefix(file, byteCount)

    override fun sha256FilePrefixDigest(file: File, byteCount: Long): MessageDigest =
        AudioDownloadManager.hlsResumeStore.sha256FilePrefixDigest(file, byteCount)

    override fun digestHexSnapshot(
        digest: MessageDigest,
        file: File,
        byteCount: Long
    ): String = AudioDownloadManager.hlsResumeStore.digestHexSnapshot(
        digest = digest,
        file = file,
        byteCount = byteCount
    )

    override fun hasHlsResumeState(file: File?): Boolean =
        AudioDownloadManager.hlsResumeStore.has(file)

    override fun clearHlsResumeState(file: File?) {
        AudioDownloadManager.hlsResumeStore.clear(file)
    }

    override fun resolveWorkingFileBytes(file: File?): Long =
        workingFileBytes(file)

    override fun truncateWorkingFile(file: File, byteCount: Long) {
        AudioDownloadManager.hlsResumeStore.truncate(file, byteCount)
    }

    override fun deleteWorkingFile(file: File?) {
        AudioDownloadManager.cancellation.deleteWorkingFile(file)
    }

    override fun storageSpaceOwnerKey(
        operationId: String?,
        attemptId: Long?,
        songKey: String,
        file: File
    ): String = spaceOwnerKey(
        operationId = operationId,
        attemptId = attemptId,
        songKey = songKey,
        file = file
    )

    override fun newTrafficAccumulator(): TrafficByteAccumulator =
        newDownloadTrafficAccumulator()

    override fun rememberHlsResumeState(
        destFile: File,
        playlistFingerprint: String,
        nextSegmentIndex: Int,
        durableBytes: Long,
        durablePrefixSha256: String,
        operationId: String,
        mediaSequence: Long?
    ) {
        AudioDownloadManager.hlsResumeStore.remember(
            destFile = destFile,
            playlistFingerprint = playlistFingerprint,
            nextSegmentIndex = nextSegmentIndex,
            durableBytes = durableBytes,
            durablePrefixSha256 = durablePrefixSha256,
            operationId = operationId,
            mediaSequence = mediaSequence
        )
    }

    override fun publishProgress(progress: DownloadProgress) {
        AudioDownloadManager.progressPublisher.publishProgress(progress)
    }

    override fun resolveVisibleDownloadFileName(
        requestedName: String,
        actualName: String
    ): String = moe.ouom.neriplayer.core.player.download.playback
        .resolveVisibleDownloadFileName(requestedName, actualName)
}
