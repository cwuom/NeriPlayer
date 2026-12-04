package moe.ouom.neriplayer.core.player.download.wiring

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager

/** 执行宿主 Worker 被取消时要走音频下载共用的取消 owner，才能保留工作文件供后续恢复 */
internal object AudioDownloadManagerExecutionHostPort {
    fun pauseOperationDownloadForExecutionHost(operationId: String): Boolean =
        AudioDownloadManager.cancellation.pauseOperationDownloadForExecutionHost(operationId)
}
