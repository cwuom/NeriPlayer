package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.data.model.SongItem


abstract class GlobalDownloadManagerStartupPolicyTestSupport {


    protected fun recoverySong(id: Long, name: String): SongItem {
        return SongItem(
            id = id,
            name = name,
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 1_000L,
            coverUrl = null,
            mediaUri = "https://example.com/$id"
        )
    }

}
