package moe.ouom.neriplayer.ui.screen.download

import java.util.IdentityHashMap
import moe.ouom.neriplayer.data.identity.toPlaybackSongItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

/** 勾选每变一次都要重新取一遍选中的歌，全选时有几千首。同一条下载记录只转换一次，再取时还是原来那个对象 */
internal class PlayableDownloads(private val convert: (DownloadedSong) -> SongItem = { it.toPlaybackSongItem() }) {
    private val converted = IdentityHashMap<DownloadedSong, SongItem>()

    fun of(song: DownloadedSong): SongItem = converted.getOrPut(song) { convert(song) }
}
