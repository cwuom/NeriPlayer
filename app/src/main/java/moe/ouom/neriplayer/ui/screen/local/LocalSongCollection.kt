package moe.ouom.neriplayer.ui.screen.local

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.tab.library.LocalFolderEntry

/** 专辑详情和文件夹详情共用的页面内容：一个标题区加一串歌曲，中间可以穿插分组标题和子文件夹 */
internal class LocalSongCollection(
    /** 用来区分页面状态 */
    val key: String,
    /** 头部封面从这些歌里取，和列表里对应卡片用的是同一组，见 [rememberLocalSongsCoverUrl] */
    val coverKey: String,
    val coverSongs: List<SongItem>,
    val title: String,
    val subtitle: String,
    val metaItems: List<PlaylistHeroMeta>,
    /** “播放全部”和点歌时的队列顺序 */
    val songs: List<SongItem>,
    /** 没在搜索时列表里从上到下的内容 */
    val entries: List<LocalCollectionEntry>,
    val searchPlaceholder: String,
    val emptyText: String,
    /** 文件夹页顶部的位置导航，专辑页没有 */
    val breadcrumb: List<LocalFolderCrumb> = emptyList(),
    /** 对应存储上真实的目录，可以整个移出本地库；专辑、“全部位置”和“其他位置”没有 */
    val folderPath: String? = null
) {
    private val queueIndices: Map<String, Int> = buildMap(songs.size) {
        songs.forEachIndexed { index, song -> putIfAbsent(song.stableKey(), index) }
    }

    /** 搜索结果里显示的编号和不搜索时保持一致，不会因为过滤而重新从 1 数起 */
    private val numbersByKey: Map<String, Int> =
        entries.filterIsInstance<LocalCollectionEntry.Song>().associate { it.key to it.number }

    val songKeys: Set<String> get() = queueIndices.keys

    fun queueIndexOf(songKey: String): Int? = queueIndices[songKey]

    fun numberOf(songKey: String): Int? = numbersByKey[songKey]

    fun selectedSongs(keys: Set<String>): List<SongItem> =
        if (keys.isEmpty()) emptyList() else songs.filter { it.stableKey() in keys }
}

internal sealed interface LocalCollectionEntry {
    val key: String

    class Section(override val key: String, val title: String) : LocalCollectionEntry

    class Folder(val entry: LocalFolderEntry) : LocalCollectionEntry {
        override val key: String = "folder:${entry.path}"
    }

    /** [number] 是行首显示的编号：专辑里是曲目号，文件夹里是顺序 */
    class Song(val song: SongItem, val number: Int) : LocalCollectionEntry {
        override val key: String = song.stableKey()
    }
}

internal class LocalFolderCrumb(val path: String, val label: String)

/** 歌曲菜单里能跳去的地方；哪一项为 null 就不显示哪一项 */
internal class LocalSongDestinations(
    val artist: String? = null,
    val album: (() -> Unit)? = null,
    val folder: (() -> Unit)? = null
)
