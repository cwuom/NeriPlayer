package moe.ouom.neriplayer.ui.screen.local

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.playlist.sort.PlaylistSongInfoFields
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
    val folderPath: String? = null,
    /** 这一页的歌怎么排序；没有直接列出歌曲的页面为 null */
    val sort: LocalCollectionSortProfile? = null,
    /** 专辑页说的是哪张专辑，给模组用；文件夹没有 */
    val subject: ModSubject.Collection? = null
) {
    private val pending = entries as? PendingSongEntries

    /** 这一页直接列出来的歌；[songs] 里还可能有子文件夹的歌，它们不参与排序 */
    val listedSongs: List<SongItem> =
        pending?.listed ?: entries.mapNotNull { (it as? LocalCollectionEntry.Song)?.song }

    /** 歌曲中间插着碟片标题，这时没法直接拖动 */
    val grouped: Boolean = pending == null && entries.any { it is LocalCollectionEntry.Section && it.groupsSongs }

    private val queueIndices: Map<String, Int> = pending?.source?.queueIndices ?: buildMap(songs.size) {
        songs.forEachIndexed { index, song -> putIfAbsent(song.stableKey(), index) }
    }

    /** 搜索结果里显示的编号和不搜索时保持一致，不会因为过滤而重新从 1 数起 */
    private val numbersByKey: Map<String, Int> = pending?.source?.numbersByKey
        ?: entries.filterIsInstance<LocalCollectionEntry.Song>().associate { it.key to it.number }

    val songKeys: Set<String> = pending?.source?.songKeys ?: queueIndices.keys
    val listedKeys: Set<String> get() = numbersByKey.keys

    fun shownKeys(): List<String> = pending?.listed?.map { it.stableKey() } ?: listedKeys.toList()

    // 子目录歌曲始终在直接列出的歌曲之后，拖动不改变它们的队列位置
    fun queueIndexOf(songKey: String): Int? = pending?.numberOf(songKey)?.minus(1) ?: queueIndices[songKey]

    /** 歌曲在列表里的行号，前面的位置条、子文件夹和分组标题都算在内；不在这一页时返回 -1 */
    fun rowOf(songKey: String?): Int {
        val index = pending?.rowOf(songKey) ?: entries.indexOfFirst { it.key == songKey }
        return if (index >= 0 && breadcrumb.isNotEmpty()) index + 1 else index
    }

    private val leadingEntries by lazy(LazyThreadSafetyMode.NONE) {
        entries.takeWhile { it !is LocalCollectionEntry.Song }
            .filterNot { it is LocalCollectionEntry.Section && it.groupsSongs }
    }

    /** 碟片标题在排序后不再成立，去掉后从 1 重新编号，子文件夹的歌仍然接在后面 */
    fun sortedAs(listed: List<SongItem>): LocalSongCollection {
        val sortedKeys = listed.mapTo(HashSet(listed.size)) { it.stableKey() }
        return withOrder(
            listed + songs.filterNot { it.stableKey() in sortedKeys },
            leadingEntries + listed.mapIndexed { index, song -> LocalCollectionEntry.Song(song, index + 1) }
        )
    }

    private val folderTail by lazy(LazyThreadSafetyMode.NONE) { songs.filterNot { it.stableKey() in listedKeys } }
    private val listedByKey by lazy(LazyThreadSafetyMode.NONE) {
        listedSongs.withIndex().associateBy { it.value.stableKey() }
    }

    fun reordered(keys: List<String>): LocalSongCollection {
        val byKey = listedByKey
        // 直接用原位置查新编号，0 表示还没排到，也能跳过重复的键
        val numbers = IntArray(listedSongs.size)
        val listed = ArrayList<SongItem>(byKey.size)
        fun append(item: IndexedValue<SongItem>) {
            if (numbers[item.index] != 0) return
            listed.add(item.value)
            numbers[item.index] = listed.size
        }
        for (key in keys) append(byKey[key] ?: continue)
        // 拖动期间新出现的歌还没有位置，按原先的顺序接在末尾
        if (listed.size < byKey.size) byKey.values.forEach(::append)
        val queue = if (folderTail.isEmpty()) listed else listed + folderTail
        return withOrder(queue, PendingSongEntries(this, leadingEntries, listed, byKey, numbers))
    }

    private fun withOrder(queue: List<SongItem>, rows: List<LocalCollectionEntry>): LocalSongCollection =
        LocalSongCollection(
            key = key, coverKey = coverKey, coverSongs = coverSongs, title = title, subtitle = subtitle,
            metaItems = metaItems, songs = queue, entries = rows,
            searchPlaceholder = searchPlaceholder, emptyText = emptyText, breadcrumb = breadcrumb,
            folderPath = folderPath, sort = sort, subject = subject
        )

    /** 子文件夹里的歌不在这一页的先后里，选中了它们就没有“第几位”可移 */
    fun canMove(selected: List<SongItem>): Boolean =
        selected.isNotEmpty() && selected.size < listedSongs.size && selected.all { it.stableKey() in numbersByKey }

    fun numberOf(songKey: String): Int? = pending?.numberOf(songKey) ?: numbersByKey[songKey]

    fun selectedSongs(keys: Set<String>): List<SongItem> =
        if (keys.isEmpty()) emptyList() else songs.filter { it.stableKey() in keys }
}

/** 拖动时从 1 连续编号，只有列表实际取用的行才需要创建 */
private class PendingSongEntries(
    val source: LocalSongCollection,
    private val leading: List<LocalCollectionEntry>,
    val listed: List<SongItem>,
    private val byKey: Map<String, IndexedValue<SongItem>>,
    private val numbers: IntArray
) : AbstractList<LocalCollectionEntry>() {
    override val size: Int = leading.size + listed.size
    override fun get(index: Int): LocalCollectionEntry {
        val offset = index - leading.size
        return if (offset < 0) leading[index] else LocalCollectionEntry.Song(listed[offset], offset + 1)
    }

    fun numberOf(key: String): Int? = byKey[key]?.let { numbers[it.index] }

    fun rowOf(key: String?): Int = key?.let(::numberOf)?.let { leading.size + it - 1 }
        ?: leading.indexOfFirst { it.key == key }
}

internal sealed interface LocalCollectionEntry {
    val key: String

    /** [groupsSongs] 为 true 时标题把歌曲隔成几段，换了排序就不再适用 */
    class Section(
        override val key: String,
        val title: String,
        val groupsSongs: Boolean = false
    ) : LocalCollectionEntry

    class Folder(val entry: LocalFolderEntry) : LocalCollectionEntry {
        override val key: String = "folder:${entry.path}"
    }

    /** [number] 是行首显示的编号：专辑里是曲目号，文件夹里是顺序 */
    class Song(val song: SongItem, val number: Int) : LocalCollectionEntry {
        override val key: String = song.stableKey()
    }
}

/**
 * 一个页面的排序选项
 *
 * [key] 用来记住用户的选择；[default] 的正序就是页面原来的先后
 */
internal class LocalCollectionSortProfile(
    val key: String,
    val default: LocalPlaylistSortOrder,
    val fields: List<LocalPlaylistSortField>,
    /** 整页都是同一张专辑时，不用再把专辑名当作排序依据标在歌曲旁 */
    val singleAlbum: Boolean
) {
    companion object {
        fun folder(path: String) = LocalCollectionSortProfile(
            key = "folder:$path",
            default = LocalPlaylistSortOrder.defaultFor(LocalPlaylistSortField.FILE_NAME),
            fields = listOf(LocalPlaylistSortField.FILE_NAME) + PlaylistSongInfoFields,
            singleAlbum = false
        )

        fun album(albumKey: String) = LocalCollectionSortProfile(
            key = "album:$albumKey",
            default = LocalPlaylistSortOrder.defaultFor(LocalPlaylistSortField.TRACK_NUMBER),
            fields = PlaylistSongInfoFields.map {
                if (it == LocalPlaylistSortField.ALBUM) LocalPlaylistSortField.FILE_NAME else it
            },
            singleAlbum = true
        )
    }
}

internal class LocalFolderCrumb(val path: String, val label: String)

/** 歌曲菜单里能跳去的地方；哪一项为 null 就不显示哪一项 */
internal class LocalSongDestinations(
    val artist: String? = null,
    val album: (() -> Unit)? = null,
    val folder: (() -> Unit)? = null
)
