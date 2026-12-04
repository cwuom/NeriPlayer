package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaselinePort
import moe.ouom.neriplayer.core.player.persistence.resolveLocalSidecarWriteSong
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerLocalMetadataBaselinePort : LocalMetadataBaselinePort {
    override suspend fun resolveLocalSidecarWriteSong(song: SongItem): SongItem? = PlayerManager.resolveLocalSidecarWriteSong(song)
}
