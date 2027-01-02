package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalFolderNode
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.engine.library.LibraryRules
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 资料库里按歌手或专辑归成的一组歌 */
data class LibraryGroup(
    val kind: CollectionKind,
    /** 专辑没有名字时为空，由界面换成“未知专辑” */
    val name: String,
    /** 专辑的歌手，合辑和歌手分组为空 */
    val artist: String,
    val coverUrl: String?,
    val songCount: Int,
    /** 组里最后一首歌加进来的时间 */
    val addedAt: Long = 0,
    /** 专辑的发行年份，不知道时为 0 */
    val year: Int = 0,
    /** 认出是哪一张专辑，同名专辑也分得开；歌手分组为空 */
    val key: String = "",
    /** 搜索时连里面的歌名和译名一起找，一行一个 */
    val songTitles: String = ""
)

/** 文稿目录里的一个文件夹，[path] 是相对路径，根目录为空。歌曲数连更深的文件夹一起算 */
data class LibraryFolder(val path: String, val name: String, val coverUrl: String?, val songCount: Int, val folderCount: Int, val addedAt: Long)

/** [folderRoot] 是文件夹页展示的起点，一路只有一个子目录的层级已经跳过；没有本地歌曲时为空 */
data class LibraryIndex(
    val songs: List<Song> = emptyList(),
    val artists: List<LibraryGroup> = emptyList(),
    val albums: List<LibraryGroup> = emptyList(),
    val folders: List<LibraryFolder> = emptyList(),
    val folderRoot: String? = null
)

/** 打开一个文件夹看到的：下一层的文件夹、直接放在这里的歌，以及连子文件夹一起的全部歌曲 */
data class LibraryFolderPage(val folder: LibraryFolder, val folders: List<LibraryFolder>, val songs: List<Song>, val allSongs: List<Song>)

/** 专辑里的歌按碟和曲目号排好；[discs] 和 [songs] 一一对应，只有一张碟时为空 */
data class LibraryAlbumPage(val songs: List<Song>, val discs: List<Int>, val year: Int)

/** 一首歌加进来的时间，以及只写在文件标签里的内容 */
internal class ShelvedSong(val song: Song, val addedAt: Long, val albumArtist: String = "", val year: Int = 0)

/** 把一批歌归成歌手、专辑和文件夹，先后顺序就是列表的顺序 */
internal class LibraryShelves(private val entries: List<ShelvedSong>) {
    private val byKey = entries.associateBy { it.song.key }
    private val items = entries.map { it.toItem() }

    /** 同一张专辑既有导入的文件又有平台上的歌时合成一张，文件夹不同的两份文件仍然分开 */
    private val albums: Map<String, List<LocalAlbumSummary>> by lazy {
        val summaries = LibraryRules.albums(items.filter { byKey.getValue(it.mediaUri!!).song.canHaveAlbum }, ::tagsOf, ::directoryOf)
        // 有文件的带上文件夹，两份同名的先后换了位置时，打开着的页面不会变成另一张
        fun keyOf(album: LocalAlbumSummary) = "${nameOf(album)}\n${album.key}"
        fun hasFiles(album: LocalAlbumSummary) = album.songs.any { it.localFilePath != null }
        val twins = summaries.filter(::hasFiles).asReversed().associate { nameOf(it) to keyOf(it) }
        summaries.groupBy { if (hasFiles(it)) keyOf(it) else twins[nameOf(it)] ?: nameOf(it) }
    }

    private fun nameOf(album: LocalAlbumSummary) = "${normalized(album.title)}\n${normalized(album.artist)}"

    private val tree by lazy { LibraryRules.folders(items.filter { it.localFilePath != null }, ::directoryOf) }

    fun index() = LibraryIndex(
        songs = entries.map { it.song },
        artists = entries.flatMap { entry -> entry.song.shelfArtists().map { it to entry } }
            .groupBy { normalized(it.first) }
            .map { (_, group) ->
                LibraryGroup(
                    CollectionKind.ARTIST, group.first().first, "", group.firstNotNullOfOrNull { it.second.song.coverUrl }, group.size,
                    group.maxOf { it.second.addedAt }, songTitles = titles(group.map { it.second.song })
                )
            },
        albums = albums.map { (key, summaries) ->
            val songs = summaries.flatMap(::songsOf)
            LibraryGroup(
                CollectionKind.ALBUM, summaries.first().title, summaries.first().artist, songs.firstNotNullOfOrNull { it.coverUrl }, songs.size,
                summaries.maxOf { it.addedAt }, summaries.firstNotNullOfOrNull { it.year } ?: 0, key, titles(songs)
            )
        },
        folders = tree.folders.map(::folder),
        folderRoot = tree.root?.path?.let(::relative)
    )

    /** [key] 为空时按名字和歌手找；合辑没有统一的歌手，里面有这位歌手的歌就算 */
    fun album(key: String, name: String, artist: String): LibraryAlbumPage {
        val named = "${normalized(name)}\n${normalized(artist)}"
        val found = albums[key] ?: albums.values.firstOrNull { nameOf(it.first()) == named } ?: albums.values.firstOrNull { summaries ->
            normalized(summaries.first().title) == normalized(name) &&
                summaries.flatMap(::songsOf).any { song -> song.shelfArtists().any { normalized(it) == normalized(artist) } }
        }.orEmpty()
        val tracks = found.flatMap { it.tracks }.sortedWith(compareBy({ it.discNumber }, { it.trackNumber ?: Int.MAX_VALUE }))
        return LibraryAlbumPage(
            songs = tracks.map { byKey.getValue(it.song.mediaUri!!).song },
            discs = tracks.map { it.discNumber }.takeIf { it.distinct().size > 1 }.orEmpty(),
            year = found.firstNotNullOfOrNull { it.year } ?: 0
        )
    }

    fun songsBy(artist: String): List<Song> =
        entries.map { it.song }.filter { song -> song.shelfArtists().any { normalized(it) == normalized(artist) } }

    /** 文件夹已经空了或者删了时返回空 */
    fun folderPage(path: String): LibraryFolderPage? {
        val node = tree.find(absolute(path)) ?: return null
        return LibraryFolderPage(folder(node), node.children.map(::folder), node.songs.map(::original), node.allSongs().map(::original))
    }

    private fun folder(node: LocalFolderNode) = LibraryFolder(
        relative(node.path), if (node.path == BASE) "" else node.name, node.allSongs().firstNotNullOfOrNull { original(it).coverUrl },
        node.totalSongCount, node.children.size, node.addedAt
    )

    private fun original(item: SongItem): Song = byKey.getValue(item.mediaUri!!).song
    private fun songsOf(album: LocalAlbumSummary): List<Song> = album.songs.map(::original)
    private fun titles(songs: List<Song>) = songs.flatMap { listOfNotNull(it.title, it.subtitle) }.joinToString("\n")

    private fun tagsOf(item: SongItem): LocalTrackTags = byKey.getValue(item.mediaUri!!).let { entry ->
        val position = entry.song.albumPosition
        LocalTrackTags(
            trackNumber = (position % 1000).takeIf { it > 0 }, discNumber = (position / 1000).takeIf { it > 0 },
            year = entry.year.takeIf { it > 0 }, albumArtist = entry.albumArtist.ifBlank { null }
        )
    }

    private fun directoryOf(item: SongItem): String? = item.localFilePath?.substringBeforeLast('/')

    private fun ShelvedSong.toItem() = SongItem(
        id = 0, name = song.title, artist = if (song.platform == Platform.LOCAL) song.artist else song.artistNames().firstOrNull().orEmpty(),
        album = song.album, albumId = 0, durationMs = song.durationMs, coverUrl = null, mediaUri = song.key,
        localFilePath = song.relativePath?.let(::absolute), localFileName = song.relativePath?.substringAfterLast('/'), addedAt = addedAt
    )

    private companion object {
        /** 归类时把文稿目录当成一个存储卷，直接放在里面的歌才有地方归 */
        const val BASE = "/storage/NeriPlayer"
        fun absolute(path: String): String = if (path.isEmpty()) BASE else "$BASE/$path"
        fun relative(path: String): String = path.removePrefix(BASE).trimStart('/')
        fun normalized(text: String): String = text.trim().lowercase()
    }
}

private fun Song.shelfArtists(): List<String> = if (platform == Platform.LOCAL && artists.isEmpty()) LibraryRules.artists(artist) else artistNames()

/** B 站的 album 是视频标题，不算专辑；导入的文件没写专辑时归到“未知专辑” */
private val Song.canHaveAlbum: Boolean get() = platform == Platform.LOCAL || hasAlbum

/** 这组歌在平台上对应的歌手或专辑主页；只有网易云和自建服务器的歌带着标识 */
internal fun List<Song>.platformPage(kind: CollectionKind, name: String): CollectionRef? = firstNotNullOfOrNull { song ->
    val id = when {
        song.platform != Platform.NETEASE && song.platform != Platform.SUBSONIC -> null
        kind == CollectionKind.ARTIST -> song.artists.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }?.id
        else -> song.albumId
    }
    id?.takeIf { it.isNotEmpty() && it != "0" }?.let {
        CollectionRef(song.platform, kind, it, name, coverUrl = if (kind == CollectionKind.ALBUM) song.coverUrl else null)
    }
}
