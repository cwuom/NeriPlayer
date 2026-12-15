package moe.ouom.neriplayer.core.player.download


internal enum class DownloadTransportKind {
    DIRECT,
    CHUNKED_RANGE,
    HLS
}
