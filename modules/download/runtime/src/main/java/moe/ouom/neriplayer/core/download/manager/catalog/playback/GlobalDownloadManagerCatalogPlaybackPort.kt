package moe.ouom.neriplayer.core.download.manager.catalog.playback

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.findFastCachedDownloadedSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal object GlobalDownloadManagerCatalogPlaybackPort : DownloadCatalogPlaybackPort {
    override fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem
    ): DownloadedSong? =
        GlobalDownloadManager.findFastCachedDownloadedSong(context = context, song = song)
}
