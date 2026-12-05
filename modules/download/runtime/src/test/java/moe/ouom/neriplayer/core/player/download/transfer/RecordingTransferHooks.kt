package moe.ouom.neriplayer.core.player.download.transfer

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** 不经过下载任务状态机、直接执行请求的 hooks，记下进度供断言 */
internal class RecordingTransferHooks : AudioDownloadFileTransfer.Hooks {
    val progress = CopyOnWriteArrayList<DownloadProgress>()

    override fun ensureDownloadNotCancelled(
        songId: Long,
        songKey: String,
        destFile: File,
        batchSessionId: Long?,
        attemptId: Long?,
        operationId: String?
    ) = Unit

    override fun <T> withWorkingFileMutation(
        songKey: String,
        stage: String,
        batchSessionId: Long?,
        attemptId: Long?,
        operationId: String?,
        block: () -> T
    ): T = block()

    override fun deleteWorkingFile(file: File?) {
        deleteWorkingDownloadArtifacts(file)
    }

    override fun storageSpaceOwnerKey(
        operationId: String?,
        attemptId: Long?,
        songKey: String,
        file: File
    ): String = "transfer-test:${file.absolutePath}"

    override fun <T> executeTrackedCall(
        client: OkHttpClient,
        request: Request,
        songKey: String,
        operationId: String?,
        block: (Response) -> T
    ): T = client.newCall(request).execute().use(block)

    override fun newTrafficAccumulator(): TrafficByteAccumulator =
        TrafficByteAccumulator(Long.MAX_VALUE) {}

    override fun markTransferNetworkActivity(
        operationId: String?,
        attemptId: Long?,
        songKey: String,
        transferGeneration: Long?
    ) = Unit

    override fun publishProgress(progress: DownloadProgress) {
        this.progress += progress
    }

    override fun resolveVisibleDownloadFileName(
        requestedName: String,
        actualName: String
    ): String = requestedName
}
