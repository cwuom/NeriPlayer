package moe.ouom.neriplayer.engine.library

import moe.ouom.neriplayer.data.local.library.buildLocalAlbums
import moe.ouom.neriplayer.data.local.library.buildLocalFolderTree
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalFolderTree
import moe.ouom.neriplayer.data.model.library.LocalTrackTags

/** 媒体库按歌手、专辑和文件夹归类的规则，与安卓相同 */
object LibraryRules {
    /** 文件标签里几位歌手写在一起时拆开；没写歌手时为空 */
    fun artists(text: String): List<String> = splitLocalArtistNames(text, "").filter(String::isNotEmpty)

    fun albums(songs: List<SongItem>, tagsOf: (SongItem) -> LocalTrackTags?, directoryOf: (SongItem) -> String?): List<LocalAlbumSummary> =
        buildLocalAlbums(songs, tagsOf, directoryOf, unknownArtist = "")

    fun folders(songs: List<SongItem>, directoryOf: (SongItem) -> String?): LocalFolderTree = buildLocalFolderTree(songs, directoryOf)
}
