package moe.ouom.neriplayer.core.player.download.transfer


internal data class ParsedContentRange(
    val start: Long,
    val end: Long,
    val total: Long
) {
    val length: Long
        get() = end - start + 1L
}
