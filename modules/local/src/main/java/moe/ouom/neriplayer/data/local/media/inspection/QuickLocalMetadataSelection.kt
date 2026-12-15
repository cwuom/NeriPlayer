package moe.ouom.neriplayer.data.local.media.inspection

internal data class QuickLocalMetadataSelection(
    val title: String,
    val artist: String,
    val album: String,
    val usesFallbackAlbum: Boolean,
    val durationMs: Long
)
