package moe.ouom.neriplayer.core.player.download


internal data class YouTubeDownloadResolveAttempt(
    val forceRefresh: Boolean,
    val requireDirect: Boolean,
    val timeoutMs: Long,
    val shareInFlight: Boolean
) {
    val logLabel: String
        get() = buildString {
            append(if (forceRefresh) "fresh" else "shared")
            append('_')
            append(if (requireDirect) "direct" else "playable")
        }
}
