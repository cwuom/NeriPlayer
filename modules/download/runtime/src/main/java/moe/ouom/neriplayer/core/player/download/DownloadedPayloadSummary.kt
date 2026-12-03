package moe.ouom.neriplayer.core.player.download


internal data class DownloadedPayloadSummary(
    val actualBytes: Long,
    val expectedBytes: Long?,
    val resumeMetadataAvailable: Boolean = true
)
