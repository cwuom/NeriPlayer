package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.mod.hook.ModPlayback

/** 下载之前问模组，下好以后告诉模组。问的是平台上原来的歌名，不是别的模组改过的 */
class ModDownloads internal constructor(private val playback: ModPlayback, private val songs: SongBridge) {
    val asks: Boolean get() = playback.asksBeforeDownload

    /** 模组让下载的那些，顺序不变 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun allowed(wanted: List<Song>): List<Song> = modGuarded {
        if (!asks) return@modGuarded wanted
        wanted.chunked(ASKED_TOGETHER).flatMap { some ->
            coroutineScope { some.map { song -> async { song.takeIf { playback.mayDownload(songs.item(ShownLabels.original(it))) } } }.awaitAll() }
        }.filterNotNull()
    }

    /** 写进文件的歌名和歌手。没有模组要改时就是 [song] 自己，应用里显示的不变 */
    suspend fun tagged(song: Song): Song {
        if (!playback.changesTags) return song
        val item = songs.item(ShownLabels.original(song))
        val tagged = playback.tagged(item)
        if (tagged === item) return song
        return song.copy(
            title = if (tagged.name == item.name) song.title else tagged.name, artist = if (tagged.artist == item.artist) song.artist else tagged.artist
        )
    }

    fun finished(song: Song) = playback.downloaded(songs.item(ShownLabels.original(song)))

    private companion object {
        const val ASKED_TOGETHER = 16
    }
}
