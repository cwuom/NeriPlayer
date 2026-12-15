package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem

internal fun previousSongForLongFormProgress(previousSong: SongItem?, nextSong: SongItem?): SongItem? {
    if (previousSong == null) return null
    if (previousSong.sameIdentityAs(nextSong)) return null
    return previousSong
}

internal fun localPlaylistIdForSong(source: LocalPlaylistPlaybackSource?, song: SongItem?): Long? {
    val playlist = source ?: return null
    return if (playlist.contains(song)) playlist.playlistId else null
}
