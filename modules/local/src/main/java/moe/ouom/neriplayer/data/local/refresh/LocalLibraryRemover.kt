package moe.ouom.neriplayer.data.local.refresh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

class LocalLibraryRemoval internal constructor(
    val removedCount: Int,
    /** 还在其他歌单里的歌曲，移除之后照样会显示在文件夹里 */
    val stillListedCount: Int,
    val undo: suspend () -> Boolean
)

/** 把歌曲移出本地库，音频文件和其他歌单都不动 */
class LocalLibraryRemover(private val repository: LocalPlaylistRepository) {
    /** 移除整个文件夹时由 [stopScanning] 停掉对它的自动扫描，它返回的函数用来恢复 */
    suspend fun remove(
        songs: List<SongItem>,
        stopScanning: (suspend () -> (suspend () -> Unit))? = null
    ): LocalLibraryRemoval = withContext(Dispatchers.Default) {
        val stored = storedEntriesOf(songs)
        if (stored.isEmpty()) return@withContext LocalLibraryRemoval(0, songs.size) { true }
        val resumeScanning = stopScanning?.invoke()
        val removed = try {
            repository.removeSongsFromPlaylistByIdentityWithResult(LocalFilesPlaylist.SYSTEM_ID, stored)
        } catch (error: Throwable) {
            resumeScanning?.invoke()
            throw error
        }
        val elsewhere = repository.playlists.value
            .filterNot { it.id == LocalFilesPlaylist.SYSTEM_ID }
            .flatMap { it.songs }
        LocalLibraryRemoval(removed.size, songsSharingFiles(songs, elsewhere).size) {
            repository.restoreDeletedSongs(removed).also { resumeScanning?.invoke() }
        }
    }

    /**
     * 下载的文件被删掉后，把指向同一个文件的条目也移除
     *
     * 扫描过下载目录时会有这样的条目，留着它会变成一首放不出来、却显示已下载的歌曲
     */
    suspend fun removeDeletedFiles(deleted: List<SongItem>): Unit = withContext(Dispatchers.Default) {
        val stale = storedEntriesOf(deleted)
        if (stale.isNotEmpty()) repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, stale)
    }

    private fun storedEntriesOf(songs: List<SongItem>): List<SongItem> =
        songsSharingFiles(LocalFilesPlaylist.firstOrNull(repository.playlists.value)?.songs.orEmpty(), songs)
}
