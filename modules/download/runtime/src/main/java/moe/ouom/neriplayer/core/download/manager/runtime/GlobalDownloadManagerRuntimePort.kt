package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal object GlobalDownloadManagerRuntimePort : DownloadRuntimePort {
    override fun resolveSongLocation(song: SongItem): String? = GlobalDownloadManager.resolveSongLocation(song)

    override fun buildOptimisticDownloadedSong(
        song: SongItem,
        storedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences?
    ): DownloadedSong = GlobalDownloadManager.buildOptimisticDownloadedSong(song, storedAudio, sidecarReferences)
}
