package moe.ouom.neriplayer.core.player.download


internal data class HlsResumeState(
    val playlistFingerprint: String,
    val nextSegmentIndex: Int,
    val downloadedBytes: Long,
    val durablePrefixSha256: String = "",
    val operationId: String = "",
    val mediaSequence: Long? = null
) {
    val durableBytes: Long
        get() = downloadedBytes
}
