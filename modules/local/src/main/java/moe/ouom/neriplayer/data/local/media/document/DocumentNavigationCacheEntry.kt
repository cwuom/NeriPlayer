package moe.ouom.neriplayer.data.local.media.document

import moe.ouom.neriplayer.data.local.media.LocalDocumentNavigation

internal data class DocumentNavigationCacheEntry(
    val navigation: LocalDocumentNavigation?,
    val cachedAtMs: Long
)
