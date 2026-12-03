package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.core.download.StoredEntry

internal data class CoreCommittedAudio(
    val audio: StoredEntry,
    val transferredBytes: Long,
    val operationCoreCommitted: Boolean,
    val transferOwnerToken: Long? = null
)
