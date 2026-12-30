package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.refresh.AndroidLocalLibraryStorage
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryFileProbe
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryFileState
import moe.ouom.neriplayer.data.local.refresh.songsSharingFiles
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 本地库里认得出网易云来源的文件，界面把它们当作已下载的歌曲
 *
 * 和播放时的 [NeteaseLocalCopyIndex] 用同一套规则：标着已下载的歌曲，播放时一定用得上本地文件
 */
class NeteaseLibraryCopies private constructor(
    private val copies: Map<Long, SongItem>,
    /** 从文件夹导入的那些，同一首歌只留一份，保持导入的先后顺序 */
    val imported: List<SongItem>
) {
    /** [song] 是在线歌曲时看有没有本地文件，是本地文件时看它自己是不是网易云歌曲 */
    operator fun contains(song: SongItem): Boolean {
        val songId = song.remoteNeteaseSongIdOrNull() ?: song.neteaseSongIdOfLocalCopyOrNull()
        return songId != null && songId in copies
    }

    /** 收藏、改歌单都会重算一遍，内容没变就当作同一份，订阅的界面不用跟着重建整个列表 */
    override fun equals(other: Any?): Boolean =
        this === other || other is NeteaseLibraryCopies && copies == other.copies && imported == other.imported

    override fun hashCode(): Int = copies.keys.hashCode()

    companion object {
        val EMPTY = NeteaseLibraryCopies(emptyMap(), emptyList())

        fun of(playlists: List<LocalPlaylist>, isAvailable: (SongItem) -> Boolean = { true }): NeteaseLibraryCopies {
            val copies = buildNeteaseLocalCopies(playlists, isAvailable)
            if (copies.isEmpty()) return EMPTY
            val imported = LocalFilesPlaylist.firstOrNull(playlists)?.songs.orEmpty()
                .filter { song -> song.neteaseSongIdOfLocalCopyOrNull()?.let { copies[it] === song } == true }
            return NeteaseLibraryCopies(copies, imported)
        }

        fun observe(
            context: Context,
            playlists: Flow<List<LocalPlaylist>>,
            scope: CoroutineScope
        ): StateFlow<NeteaseLibraryCopies> {
            val probe = LocalLibraryFileProbe(AndroidLocalLibraryStorage(context), knownVolumes = emptySet())
            return playlists
                .map { current ->
                    of(current) { song ->
                        // 下载目录里有没有这首歌由下载管理回答，歌单里的旧条目不能替它作主
                        !LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context, song) &&
                            probe.stateOf(song) != LocalLibraryFileState.MISSING
                    }
                }
                .flowOn(Dispatchers.IO)
                .stateIn(scope, SharingStarted.Eagerly, EMPTY)
        }
    }
}

/**
 * 去掉本地已经有文件的网易云歌曲，剩下的才需要下载
 *
 * 只看播放时会选中的那一份，而且要此刻确实读得到：选中的已经删掉时，就算别的歌单里还有能读的，播放也用不上
 */
suspend fun List<SongItem>.withoutLocalCopies(context: Context, playlists: List<LocalPlaylist>): List<SongItem> =
    withContext(Dispatchers.IO) {
        val copies = buildNeteaseLocalCopies(playlists)
        val scannedIds = LocalFilesPlaylist.firstOrNull(playlists)?.songs.orEmpty()
            .mapNotNullTo(HashSet()) { it.libraryNeteaseIdOrNull() }
        val probe = LocalLibraryFileProbe(AndroidLocalLibraryStorage(context), knownVolumes = emptySet())
        filterNot { song ->
            val songId = song.remoteNeteaseSongIdOrNull() ?: return@filterNot false
            val copy = copies[songId] ?: return@filterNot false
            // 其他歌单里指向下载目录的旧条目由下载管理回答，不能替它作主
            val downloaded = songId !in scannedIds &&
                LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context, copy)
            !downloaded && probe.isReadable(copy)
        }
    }

/** 「已下载的歌曲」里的内容：下载目录里的歌曲，加上导入进来、下载目录里还没有的网易云歌曲 */
fun mergeDownloadedSongs(downloads: List<SongItem>, imported: List<SongItem>): List<SongItem> {
    if (imported.isEmpty()) return downloads
    val downloadedIds = downloads.mapNotNullTo(HashSet()) {
        it.neteaseSongIdOfLocalCopyOrNull() ?: it.remoteNeteaseSongIdOrNull()
    }
    val remaining = imported.filter { it.neteaseSongIdOfLocalCopyOrNull() !in downloadedIds }
    return downloads + (remaining - songsSharingFiles(remaining, downloads).toSet())
}
