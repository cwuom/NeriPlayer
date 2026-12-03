package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.core.download.ManagedDownloadStorage

internal data class CoreCommittedAudio(
    val audio: ManagedDownloadStorage.StoredEntry,
    val transferredBytes: Long,
    val operationCoreCommitted: Boolean,
    val transferOwnerToken: Long? = null
)
