package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

internal data class TreeChildNameRefresh(
    val names: Set<String>,
    val isComplete: Boolean
)

internal data class ExactRootEntryLookup(
    val entry: StoredEntry?,
    val complete: Boolean
)

internal data class BackendReference(
    val backend: StorageBackend,
    val reference: StorageReference
)
