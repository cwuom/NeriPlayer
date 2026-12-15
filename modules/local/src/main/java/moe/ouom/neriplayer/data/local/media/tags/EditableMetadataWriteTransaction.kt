package moe.ouom.neriplayer.data.local.media.tags

import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome

internal data class EditableMetadataWriteTransaction(
    val outcome: LocalMediaMetadataWriteOutcome,
    val rollback: (() -> Unit)? = null,
    val commit: (() -> Unit)? = null
)
