package moe.ouom.neriplayer.ui.screen.tab.library

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.content.edit
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.search.SearchTextQuery
import moe.ouom.neriplayer.data.local.library.NaturalNameOrder
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalFolderNode
import moe.ouom.neriplayer.data.model.library.LocalFolderTree
import moe.ouom.neriplayer.ui.screen.local.LOCAL_FOLDER_OTHER_LOCATIONS

internal const val LOCAL_CATEGORY_ALBUM = 2
internal const val LOCAL_CATEGORY_FOLDER = 3
internal const val KEY_LOCAL_ALBUM_SORT_MODE = "local_album_sort_mode"
internal const val KEY_LOCAL_FOLDER_SORT_MODE = "local_folder_sort_mode"

internal enum class LocalLibrarySortMode(@StringRes val labelRes: Int) {
    NAME(AppR.string.local_library_sort_name),
    ARTIST(AppR.string.local_library_sort_artist),
    YEAR(AppR.string.local_library_sort_year),
    SONG_COUNT(AppR.string.local_library_sort_count),
    RECENT_ADDED(AppR.string.local_library_sort_recent)
}

internal val LocalAlbumSortModes = LocalLibrarySortMode.entries

/** 文件夹没有歌手和年份 */
internal val LocalFolderSortModes = listOf(
    LocalLibrarySortMode.NAME,
    LocalLibrarySortMode.SONG_COUNT,
    LocalLibrarySortMode.RECENT_ADDED
)

internal fun readLocalLibrarySortMode(
    context: Context,
    key: String,
    allowed: List<LocalLibrarySortMode>
): LocalLibrarySortMode {
    val stored = context.getSharedPreferences(LIBRARY_UI_PREFS, Context.MODE_PRIVATE).getString(key, null)
    return allowed.firstOrNull { it.name == stored } ?: LocalLibrarySortMode.NAME
}

internal fun persistLocalLibrarySortMode(context: Context, key: String, mode: LocalLibrarySortMode) {
    context.getSharedPreferences(LIBRARY_UI_PREFS, Context.MODE_PRIVATE).edit { putString(key, mode.name) }
}

internal fun filterLocalAlbums(
    albums: List<LocalAlbumSummary>,
    query: String,
    titleOf: (LocalAlbumSummary) -> String,
    artistOf: (LocalAlbumSummary) -> String
): List<LocalAlbumSummary> {
    val term = query.trim()
    if (term.isEmpty()) return albums
    val songTitleQuery = SearchTextQuery(term)
    return albums.filter { album ->
        titleOf(album).contains(term, ignoreCase = true) ||
            artistOf(album).contains(term, ignoreCase = true) ||
            album.year?.toString() == term ||
            album.songs.any { it.matchesLocalLibrarySearch(term, songTitleQuery) }
    }
}

private fun SongItem.matchesLocalLibrarySearch(term: String, titleQuery: SearchTextQuery): Boolean =
    titleQuery.matches(displayName()) ||
        titleQuery.matches(subtitle) ||
        displayArtist().contains(term, ignoreCase = true) ||
        localFileName?.contains(term, ignoreCase = true) == true

/** 没有专辑信息的那一组不参与排序，始终垫在最后，免得“未知专辑”抢到第一位 */
internal fun sortLocalAlbums(
    albums: List<LocalAlbumSummary>,
    mode: LocalLibrarySortMode
): List<LocalAlbumSummary> {
    val (unknown, known) = albums.partition { it.isUnknown }
    val byTitle = compareBy<LocalAlbumSummary, String>(NaturalNameOrder) { it.title }
    val sorted = when (mode) {
        LocalLibrarySortMode.NAME -> known.sortedWith(byTitle)
        // 合辑没有单一歌手，排在有歌手的专辑后面
        LocalLibrarySortMode.ARTIST -> known.sortedWith(
            compareBy<LocalAlbumSummary> { it.artist.isEmpty() }
                .thenBy(NaturalNameOrder) { it.artist }
                .thenBy { it.year ?: Int.MAX_VALUE }
                .then(byTitle)
        )
        LocalLibrarySortMode.YEAR -> known.sortedWith(
            compareBy<LocalAlbumSummary> { it.year == null }.thenByDescending { it.year ?: 0 }.then(byTitle)
        )
        LocalLibrarySortMode.SONG_COUNT -> known.sortedWith(
            compareByDescending<LocalAlbumSummary> { it.songs.size }.then(byTitle)
        )
        LocalLibrarySortMode.RECENT_ADDED -> known.sortedWith(
            compareByDescending<LocalAlbumSummary> { it.addedAt }.then(byTitle)
        )
    }
    return sorted + unknown
}

/** 文件夹列表里的一行；[path] 同时是打开详情页用的标识 */
internal class LocalFolderEntry(
    val path: String,
    val name: String,
    val songCount: Int,
    val folderCount: Int,
    val addedAt: Long,
    val coverSongs: List<SongItem>,
    /** 搜索结果来自树的各个层级，需要把所在位置一起显示出来 */
    val showLocation: Boolean = false,
    /** 文件夹页最上面那一行：代表当前展示起点本身，显示它的完整位置 */
    val isLocation: Boolean = false
)

/**
 * 文件夹页第一屏要列的内容
 *
 * 不搜索时第一行是展示起点本身（点进去能播放全部，也能看到直接放在它下面的歌），
 * 接着是它下面的一层目录。搜索时把整棵树里名字匹配的目录平铺出来
 */
internal fun localFolderEntries(
    tree: LocalFolderTree,
    query: String,
    mode: LocalLibrarySortMode
): List<LocalFolderEntry> {
    val term = query.trim()
    val entries = ArrayList<LocalFolderEntry>()
    if (term.isNotEmpty()) {
        tree.folders
            .filter { it.name.contains(term, ignoreCase = true) }
            .mapTo(entries) { it.toEntry(showLocation = true) }
        return sortLocalFolderEntries(entries, mode)
    }
    val root = tree.root
    if (root != null) {
        entries += root.toEntry(isLocation = true)
        entries += sortLocalFolderEntries(root.children.map { it.toEntry() }, mode)
    }
    if (tree.unresolvedSongs.isNotEmpty()) {
        entries += LocalFolderEntry(
            path = LOCAL_FOLDER_OTHER_LOCATIONS,
            name = "",
            songCount = tree.unresolvedSongs.size,
            folderCount = 0,
            addedAt = 0L,
            coverSongs = tree.unresolvedSongs
        )
    }
    return entries
}

internal fun LocalFolderNode.toEntry(
    showLocation: Boolean = false,
    isLocation: Boolean = false
): LocalFolderEntry = LocalFolderEntry(
    path = path,
    name = name,
    songCount = totalSongCount,
    folderCount = children.size,
    addedAt = addedAt,
    coverSongs = firstSongs(),
    showLocation = showLocation,
    isLocation = isLocation
)

/** 只为取封面，不把整个子树的歌曲都收集一遍 */
private fun LocalFolderNode.firstSongs(): List<SongItem> {
    var node = this
    while (node.songs.isEmpty()) node = node.children.firstOrNull() ?: return emptyList()
    return node.songs
}

internal fun sortLocalFolderEntries(
    entries: List<LocalFolderEntry>,
    mode: LocalLibrarySortMode
): List<LocalFolderEntry> {
    val byName = compareBy<LocalFolderEntry, String>(NaturalNameOrder) { it.name }
    return when (mode) {
        LocalLibrarySortMode.SONG_COUNT ->
            entries.sortedWith(compareByDescending<LocalFolderEntry> { it.songCount }.then(byName))
        LocalLibrarySortMode.RECENT_ADDED ->
            entries.sortedWith(compareByDescending<LocalFolderEntry> { it.addedAt }.then(byName))
        else -> entries.sortedWith(byName)
    }
}
