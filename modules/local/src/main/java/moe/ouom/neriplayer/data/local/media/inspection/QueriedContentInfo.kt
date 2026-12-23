package moe.ouom.neriplayer.data.local.media.inspection

internal data class QueriedContentInfo(
    val displayName: String?,
    val sizeBytes: Long?,
    val mimeType: String?,
    val lastModifiedMs: Long?,
    val filePath: String?,
    val relativePath: String?,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val volumeName: String? = null
)
