package moe.ouom.neriplayer.data.model.download

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus

data class DownloadTask(
    val song: SongItem,
    val progress: DownloadProgress?,
    val status: DownloadStatus,
    val attemptId: Long = 0L,
    val failureReason: DownloadFailureReason? = null,
    /** 来源自己说的原因，有的话比 [failureReason] 的说明更准 */
    val failureMessage: String? = null
)
