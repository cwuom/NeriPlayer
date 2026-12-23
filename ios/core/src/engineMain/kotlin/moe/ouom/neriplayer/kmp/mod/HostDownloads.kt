package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.mod.broker.data.ModDownload
import moe.ouom.neriplayer.mod.broker.data.ModDownloadPage
import moe.ouom.neriplayer.mod.broker.data.ModDownloads

/** 应用自己的下载记录。真正下载和删文件的是界面那边的下载管理，和用户自己点的走同一条路 */
internal class HostDownloads(private val library: LibraryStore, private val songs: SongBridge, private val screen: HostScreen) : ModDownloads {
    override suspend fun list(query: String, after: Int, limit: Int): ModDownloadPage = forMods {
        val words = query.trim()
        val found = library.finishedDownloads().filter { (record) ->
            words.isEmpty() || listOf(record.song.title, record.song.artist, record.song.album).any { it.contains(words, ignoreCase = true) }
        }
        val items = found.drop(after).take(limit).map { (record, at) ->
            ModDownload(songs.item(record.song), record.sizeBytes, record.fileName.substringAfterLast('.', "").lowercase().takeIf(FORMAT::matches).orEmpty(), at)
        }
        ModDownloadPage(items, found.size, found.sumOf { (record) -> record.sizeBytes })
    }

    override suspend fun has(songs: List<SongItem>): List<Boolean> = forMods {
        val present = library.finishedDownloads().mapTo(HashSet()) { (record) -> record.song.key }
        songs.map { this.songs.song(it)?.key in present }
    }

    override suspend fun start(songs: List<SongItem>): Int = forMods { screen.hand(this.songs.songs(songs)) { startDownloads(it) } }

    override suspend fun delete(songs: List<SongItem>): Int = forMods {
        screen.hand(this.songs.songs(songs)) { deleteDownloads(it) }.also { if (it == 0) throw IOException("the files could not be deleted") }
    }

    private companion object {
        val FORMAT = Regex("[a-z0-9]{1,5}")
    }
}
