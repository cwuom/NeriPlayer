package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal data class ParsedPlaylistCandidate(
    val decoded: List<LocalPlaylist>,
    val normalized: List<LocalPlaylist>
)
