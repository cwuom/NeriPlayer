package moe.ouom.neriplayer.data.model.library

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 只存在于音频文件标签里、[SongItem] 不保存的那部分信息
 *
 * 专辑内的曲目顺序、专辑艺术家和所在目录都靠它，按文件引用缓存，不进歌单也不参与同步
 */
data class LocalTrackTags(
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val albumArtist: String? = null,
    /** 只有 content:// 来源需要：这类引用本身不带路径，目录要向系统查询 */
    val directory: String? = null,
    /** 文件确实读到了但没有专辑标签；系统媒体库会拿文件夹名顶替专辑名，靠它识别出来 */
    val albumMissing: Boolean = false
)

data class LocalAlbumTrack(
    val song: SongItem,
    val discNumber: Int,
    val trackNumber: Int?
)

data class LocalAlbumSummary(
    val key: String,
    /** 空串表示歌曲没有专辑标签，由界面换成“未知专辑” */
    val title: String,
    /** 空串表示没有可用的艺术家，由界面换成“未知艺术家”或“群星” */
    val artist: String,
    val variousArtists: Boolean,
    val year: Int?,
    val tracks: List<LocalAlbumTrack>
) {
    val songs: List<SongItem> = tracks.map { it.song }

    val isUnknown: Boolean get() = title.isEmpty()

    val discCount: Int = tracks.mapTo(HashSet()) { it.discNumber }.size

    val durationMs: Long = songs.sumOf { it.durationMs.coerceAtLeast(0L) }

    /** 专辑里最晚加入的那首歌的时间，用来排“最近添加” */
    val addedAt: Long = songs.maxOfOrNull { it.addedAt } ?: 0L
}

class LocalFolderNode(
    /** 规范化后的绝对路径，同时是这个目录的稳定标识 */
    val path: String,
    val name: String,
    /** 直接放在这个目录下的歌曲，已按文件名自然顺序排好 */
    val songs: List<SongItem>,
    val children: List<LocalFolderNode>
) {
    val totalSongCount: Int = songs.size + children.sumOf { it.totalSongCount }

    val addedAt: Long = maxOf(
        songs.maxOfOrNull { it.addedAt } ?: 0L,
        children.maxOfOrNull { it.addedAt } ?: 0L
    )

    /** 先是本目录的歌曲，再按子目录顺序递归，和界面上从上到下看到的顺序一致 */
    fun allSongs(): List<SongItem> {
        if (children.isEmpty()) return songs
        return buildList(totalSongCount) { collectInto(this) }
    }

    private fun collectInto(target: MutableList<SongItem>) {
        target.addAll(songs)
        children.forEach { it.collectInto(target) }
    }
}

class LocalFolderTree(
    /** 展示用的起点：从存储根一路只有一个子目录、自己又没有歌的层级已经折叠掉 */
    val root: LocalFolderNode?,
    private val nodesByPath: Map<String, LocalFolderNode>,
    /** 既不在文件路径里、也查不到目录的歌曲 */
    val unresolvedSongs: List<SongItem>
) {
    val isEmpty: Boolean get() = root == null && unresolvedSongs.isEmpty()

    /** 树里所有真实目录，搜索文件夹时用；不含多个存储卷并列时的虚拟顶层 */
    val folders: Collection<LocalFolderNode>
        get() = nodesByPath.values.filter { it.path.isNotEmpty() }

    fun find(path: String): LocalFolderNode? = nodesByPath[path]

    /** 从展示起点到 [path] 的目录链，包含两端；[path] 不在树里时返回空 */
    fun pathFromRoot(path: String): List<LocalFolderNode> {
        val start = root ?: return emptyList()
        val target = nodesByPath[path] ?: return emptyList()
        if (target === start) return listOf(start)
        if (!path.startsWith(start.path.trimEnd('/') + "/")) return emptyList()
        val chain = ArrayList<LocalFolderNode>()
        var current: LocalFolderNode = start
        chain += current
        while (current !== target) {
            current = current.children.firstOrNull { child ->
                path == child.path || path.startsWith(child.path.trimEnd('/') + "/")
            } ?: return emptyList()
            chain += current
        }
        return chain
    }

    companion object {
        val Empty = LocalFolderTree(root = null, nodesByPath = emptyMap(), unresolvedSongs = emptyList())
    }
}

data class LocalTagIndexProgress(
    val indexed: Int = 0,
    val total: Int = 0
) {
    val running: Boolean get() = indexed < total
}

class LocalLibrarySnapshot(
    val songs: List<SongItem>,
    val albums: List<LocalAlbumSummary>,
    val folders: LocalFolderTree
) {
    private val albumsByKey: Map<String, LocalAlbumSummary> = albums.associateBy { it.key }

    fun findAlbum(key: String): LocalAlbumSummary? = albumsByKey[key]

    companion object {
        val Empty = LocalLibrarySnapshot(emptyList(), emptyList(), LocalFolderTree.Empty)
    }
}
