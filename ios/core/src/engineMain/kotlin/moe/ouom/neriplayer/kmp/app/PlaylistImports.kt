package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.sync.engine.BiliVideoIds
import moe.ouom.neriplayer.engine.imports.ImportCatalog
import moe.ouom.neriplayer.engine.imports.ImportLineOrder
import moe.ouom.neriplayer.engine.imports.ImportMatch
import moe.ouom.neriplayer.engine.imports.ImportOption
import moe.ouom.neriplayer.engine.imports.ImportPlan
import moe.ouom.neriplayer.engine.imports.ImportTrack
import moe.ouom.neriplayer.engine.imports.ImportTrackList
import moe.ouom.neriplayer.engine.imports.PlaylistImporter
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.Subscription

/** 每一行里歌名和歌手谁在前 */
enum class ImportOrder { AUTO, TITLE_FIRST, ARTIST_FIRST }

data class ImportLine(val title: String, val artist: String)

/** 边输入边显示的识别结果，链接里的歌还没读 */
data class ImportPreview(
    val name: String,
    val lines: List<ImportLine>,
    val linkCount: Int,
    val duplicates: Int,
    /** 超出上限、不会导入的 */
    val truncated: Int,
    val isTitleFirst: Boolean,
    /** 第一行像是歌单名时就是它，否则为空 */
    val leadingTitle: String
)

data class ImportChoice(val song: Song, val isCertain: Boolean, val isDoubtful: Boolean, internal val option: ImportOption)

/** 一行文本的匹配结果，[choices] 里把握最大的在最前 */
data class ImportItem(
    val index: Int,
    val title: String,
    val artist: String,
    val original: String,
    val choices: List<ImportChoice>,
    val isSelectedByDefault: Boolean,
    internal val match: ImportMatch
)

/** 链接都已展开，等着逐首匹配 */
class ImportSession internal constructor(internal val plan: ImportPlan) {
    val name: String get() = plan.name.orEmpty()
    val total: Int get() = plan.size
    val truncated: Int get() = plan.truncated
    val failedLinks: Int get() = plan.failedLinks
}

data class ImportPick(val item: ImportItem, val choice: ImportChoice)

data class ImportResult(val playlistId: Long, val added: Int)

/** 从一段文字或歌单链接导入歌单。认文本、打分、挑音源都是安卓那一份规则 */
class PlaylistImports internal constructor(
    private val scope: CoroutineScope,
    netease: NeteaseApi,
    bili: BiliApi,
    private val library: LibraryStore,
    private val edits: SongEditStore
) {
    private val importer = PlaylistImporter(Catalog(netease, bili, library))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun preview(text: String, order: ImportOrder, firstLineIsSong: Boolean): ImportPreview = guarded {
        withContext(Dispatchers.Default) {
            val draft = importer.read(text, ImportLineOrder.valueOf(order.name), firstLineIsSong)
            ImportPreview(
                name = draft.name.orEmpty(), lines = draft.titles.map { ImportLine(it.first, it.second) }, linkCount = draft.links,
                duplicates = draft.duplicates, truncated = draft.truncated, isTitleFirst = draft.isTitleFirst, leadingTitle = draft.leadingTitle.orEmpty()
            )
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun open(text: String, order: ImportOrder, firstLineIsSong: Boolean): ImportSession = guarded {
        withContext(Dispatchers.Default) { ImportSession(importer.open(importer.read(text, ImportLineOrder.valueOf(order.name), firstLineIsSong))) }
    }

    /** 逐首匹配，次序不定。取消返回的订阅就停在当前进度，[onEnd] 只在全部匹配完时调用 */
    fun match(session: ImportSession, onItem: (ImportItem) -> Unit, onEnd: () -> Unit): Subscription = Subscription(scope.launch {
        withContext(Dispatchers.Default) {
            importer.match(session.plan) { index, match ->
                val item = ImportItem(
                    index, match.title, match.artist, match.raw,
                    match.options.map { ImportChoice(it.payload as Song, it.isCertain, it.isDoubtful, it) }, match.selectedByDefault, match
                )
                scope.launch { onItem(item) }
            }
        }
        onEnd()
    })

    /**
     * 同名歌单会接着往里加。视频标题和截图换成正经的歌名、歌手和封面，查不到的保持原样。
     * [onProgress] 返回 false 就是不要了，这时什么都还没写进歌单
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun save(name: String, picks: List<ImportPick>, onProgress: (Int) -> Boolean): ImportResult = guarded {
        // 从 Swift 调进来的挂起函数没有固定线程，进度要回到界面那条线程上报
        withContext(scope.coroutineContext.minusKey(Job)) { saveAll(name, picks, onProgress) }
    }

    private suspend fun saveAll(name: String, picks: List<ImportPick>, onProgress: (Int) -> Boolean): ImportResult {
        val gate = Semaphore(PARALLEL)
        var finished = 0
        val renamed = coroutineScope {
            picks.map { pick ->
                async {
                    val names = if (pick.choice.song.platform != Platform.BILIBILI || edits.edit(pick.choice.song.key) != null) null
                    else gate.withPermit { withContext(Dispatchers.Default) { runCatchingApi { importer.names(pick.item.match, pick.choice.option) } } }
                    finished++
                    if (!onProgress(finished)) throw CancellationException("the import was given up")
                    names?.let { pick.choice.song to it }
                }
            }.awaitAll().filterNotNull()
        }
        // 歌名补齐到动手写之间也可能放弃
        if (!onProgress(finished)) throw CancellationException("the import was given up")
        val (id, added) = library.importInto(name, picks.map { it.choice.song })
        renamed.forEach { (song, names) ->
            edits.save(song, SongEdit(title = names.title.ifBlank { null }, artist = names.artist.ifBlank { null }, coverUrl = names.coverUrl))
        }
        return ImportResult(id, added)
    }

    private class Catalog(private val netease: NeteaseApi, private val bili: BiliApi, private val library: LibraryStore) : ImportCatalog {
        override suspend fun searchNetease(keyword: String): List<ImportTrack> =
            netease.search(keyword, SearchKind.SONGS, page = 0).songs.mapNotNull { it.toTrack() }

        override suspend fun neteaseSongs(ids: List<Long>): List<ImportTrack> = netease.songDetails(ids).mapNotNull { it.toTrack() }

        override suspend fun neteasePlaylist(id: Long): ImportTrackList = netease.playlist(ref(Platform.NETEASE, CollectionKind.PLAYLIST, id)).toList()

        override suspend fun neteaseAlbum(id: Long): ImportTrackList = netease.album(ref(Platform.NETEASE, CollectionKind.ALBUM, id)).toList()

        /** 先找十分钟以内的，长视频多半是合集；一条都没有时才放宽 */
        override suspend fun searchBili(keyword: String): List<ImportTrack> =
            bili.searchVideos(keyword, page = 0, duration = 1).first.ifEmpty { bili.searchVideos(keyword, page = 0).first }.mapNotNull { (song, plays) -> song.toTrack(plays) }

        override suspend fun biliVideo(bvid: String, page: Int?): ImportTrack? =
            bili.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, bvid, title = ""), library).songs.let { it.getOrNull((page ?: 1) - 1) ?: it.firstOrNull() }?.toTrack()

        override suspend fun biliFavorite(id: Long): ImportTrackList = bili.favoriteFolder(ref(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, id)).toList()

        private fun ref(platform: Platform, kind: CollectionKind, id: Long) = CollectionRef(platform, kind, id.toString(), title = "")

        private fun CollectionDetail.toList() = ImportTrackList(ref.title, songs.mapNotNull { it.toTrack() }, ref.trackCount)

        private fun Song.toTrack(plays: Long? = null): ImportTrack? {
            val isVideo = platform == Platform.BILIBILI
            return ImportTrack(
                id = (if (isVideo) BiliVideoIds.toAid(id) else id.toLongOrNull()) ?: return null,
                bvid = id.takeIf { isVideo }, part = partId.takeIf { it > 0 }, title = title, artist = artist, album = album,
                durationMs = durationMs, coverUrl = coverUrl, plays = plays, payload = this
            )
        }
    }

    private companion object {
        const val PARALLEL = 4
    }
}
