package moe.ouom.neriplayer.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.util.media.isRemoteImageSource

internal fun directSongRowArtwork(song: SongItem, downloaded: Boolean): String? {
    if (downloaded || song.isLocalSong()) return null
    return song.displayCoverUrl()?.trim()?.takeIf(::isRemoteImageSource)
}

@Composable
internal fun rememberOnlineSongRowCoverUrl(song: SongItem, downloadPresenceVersion: Int): String? {
    val remote = remember(song, downloadPresenceVersion) {
        directSongRowArtwork(song, GlobalDownloadManager.hasDownloadedSongCached(song))
    }
    return remote ?: rememberSongDisplayCoverUrl(song)
}
