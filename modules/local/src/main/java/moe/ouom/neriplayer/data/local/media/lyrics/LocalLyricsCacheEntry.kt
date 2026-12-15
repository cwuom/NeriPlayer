package moe.ouom.neriplayer.data.local.media.lyrics

import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata

internal data class LocalLyricsCacheEntry(
    val value: LocalLyricsScanMetadata,
    val cachedAtMs: Long
)
