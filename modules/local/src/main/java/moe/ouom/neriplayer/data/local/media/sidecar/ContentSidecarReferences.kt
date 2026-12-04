package moe.ouom.neriplayer.data.local.media.sidecar

import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.document.DocumentChild

internal data class ContentSidecarReferences(
    val metadataReference: String?,
    val lyricReferences: NearbyLyricReferences,
    val mutationParentChildren: List<DocumentChild>? = null,
    val mutationParentChildrenFresh: Boolean = false
)
