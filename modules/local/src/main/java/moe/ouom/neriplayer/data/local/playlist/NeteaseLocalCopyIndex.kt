package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 在线网易云歌曲到本地库副本的索引
 *
 * 下载管理里的文件由下载目录自己的索引负责，这里补上本地音乐库：
 * 扫描进来的文件只要带着网易云来源标记，播放同一首在线歌曲时就能直接用它。
 * 索引跟着歌单快照走，快照没换就不重建
 */
class NeteaseLocalCopyIndex(
    /** 歌单还没加载完时返回 null，此时一律当作没有副本 */
    private val playlists: () -> List<LocalPlaylist>?
) {
    private class Snapshot(val playlists: List<LocalPlaylist>, val copies: Map<Long, SongItem>)

    @Volatile
    private var snapshot: Snapshot? = null

    fun find(song: SongItem): SongItem? {
        val songId = song.remoteNeteaseSongIdOrNull() ?: return null
        val current = playlists() ?: return null
        val cached = snapshot?.takeIf { it.playlists === current }
            ?: Snapshot(current, buildNeteaseLocalCopies(current)).also { snapshot = it }
        return cached.copies[songId]
    }

    companion object {
        fun of(repository: () -> LocalPlaylistRepository): NeteaseLocalCopyIndex = NeteaseLocalCopyIndex {
            repository().takeIf { it.initializationReadyFlow.value }?.playlists?.value
        }
    }
}

/** [isAvailable] 只问其他歌单里的文件：「本地文件」里的由自动刷新负责清理，其他歌单会留着已经删掉的文件 */
internal fun buildNeteaseLocalCopies(
    playlists: List<LocalPlaylist>,
    isAvailable: (SongItem) -> Boolean = { true }
): Map<Long, SongItem> {
    val copies = HashMap<Long, SongItem>()
    // 「本地文件」是扫描结果的归宿，同一首歌有多份时以它为准
    val localFiles = LocalFilesPlaylist.firstOrNull(playlists)
    localFiles?.songs?.forEach { song -> song.libraryNeteaseIdOrNull()?.let { copies.putIfAbsent(it, song) } }
    for (playlist in playlists) {
        if (playlist === localFiles) continue
        for (song in playlist.songs) {
            val songId = song.libraryNeteaseIdOrNull() ?: continue
            if (songId !in copies && isAvailable(song)) copies[songId] = song
        }
    }
    return copies
}

internal fun SongItem.libraryNeteaseIdOrNull(): Long? =
    if (sourceStableKey.isNullOrBlank()) null else neteaseSongIdOfLocalCopyOrNull()
