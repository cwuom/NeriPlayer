package moe.ouom.neriplayer.data.local.media.document

import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences

internal data class DocumentLyricReferenceResolution(
    val references: NearbyLyricReferences,
    val createdReferences: Map<String, DocumentChild>,
    val lookupSucceeded: Boolean = true
)
