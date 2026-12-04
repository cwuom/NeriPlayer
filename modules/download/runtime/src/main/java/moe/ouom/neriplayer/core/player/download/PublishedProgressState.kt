package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.data.model.download.DownloadStage

internal data class PublishedProgressState(
    val attemptId: Long?,
    val operationId: String? = null,
    val bytesRead: Long,
    val totalBytes: Long,
    val percentage: Int,
    val stage: DownloadStage,
    val emittedAtNs: Long
)
