package moe.ouom.neriplayer.data.local.audioimport

internal data class LocalSidecarDirectoryIndex(
    val filesByName: Map<String, String>,
    val metadataByAudioName: Map<String, String>
)
