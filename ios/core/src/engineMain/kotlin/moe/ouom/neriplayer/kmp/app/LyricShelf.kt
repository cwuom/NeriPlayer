package moe.ouom.neriplayer.kmp.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrary
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricSearch
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.lyrics.LyricIndexFile
import moe.ouom.neriplayer.kmp.lyrics.PlayedLyrics
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource
import moe.ouom.neriplayer.platform.search.lyrics.NeteaseLyricSongSource
import moe.ouom.neriplayer.platform.search.lyrics.QQMusicLyricSongSource

/** 按歌词找歌的两条路：先看本机存过的歌词，再请平台认歌名。几个页面共用一份索引 */
internal class LyricSearchEngine(val cached: CachedLyricSearch, val online: OnlineLyricSearch) {
    companion object {
        /** [anonymous] 是从不登录的网易云：输入的歌词不该和账号连在一起 */
        fun create(played: PlayedLyrics, index: LyricIndexFile, anonymous: NeteaseApi): LyricSearchEngine {
            val netease = NeteaseLyricSongSource { words, type, limit -> anonymous.searchReply(words, type, limit) }
            val qqMusic = QQMusicLyricSongSource(QQMusicSearchApi(TrafficCount.client(TrafficSource.CONTENT).build()))
            return LyricSearchEngine(played, index, listOf(netease, qqMusic))
        }
    }

    constructor(played: PlayedLyrics, index: LyricIndexFile, sources: List<LyricSongSource>) : this(
        // 平台歌单的内容在 iOS 上不留缓存，曲库以外没有别的歌可找
        cached = CachedLyricSearch(played, index::open, { emptyList() }, createDatabaseDispatcher()),
        online = OnlineLyricSearch(sources, { _, _ -> emptyList() })
    )
}

/** 整理好、可以拿去搜的歌。[songs] 按标识找回界面上用的歌，[spots] 找回它在哪 */
internal class LyricSongs(val library: LyricLibrary, val songs: Map<String, Song>, val spots: Map<LyricPlace, LyricSpot>)

/** 搜歌词时在哪些歌里找 */
internal sealed class LyricShelf(protected val context: LibraryContext, private val edits: SongEditStore) {
    /** 列着哪些歌。变了就要把同一句话再搜一遍 */
    protected abstract suspend fun members(): Any

    /** 变了就要重新整理。改过的歌名和歌词跟着整理好的走，所以曲库动过就不能再用旧的 */
    open fun version(): Any = context.revision.value

    /** 列着的歌或者改过的歌词变了，同一句话要再搜一遍 */
    suspend fun contents(): Any = members() to edits.lyricsDigest()

    abstract suspend fun read(): LyricSongs

    /** 一页里列着的那些歌 */
    class Listed(context: LibraryContext, edits: SongEditStore) : LyricShelf(context, edits) {
        private data class Shown(val songs: List<Song>, val isComplete: Boolean, val version: Int)

        @Volatile
        private var shown = Shown(emptyList(), isComplete = true, version = 0)

        fun show(songs: List<Song>, isComplete: Boolean) {
            if (shown.songs != songs || shown.isComplete != isComplete) shown = Shown(songs, isComplete, shown.version + 1)
        }

        override fun version(): Any = shown.version to super.version()

        override suspend fun members(): Any = shown.version

        override suspend fun read(): LyricSongs = shown.let { arrange(sequenceOf(null to it.songs), it.isComplete, onlyThese = true) }
    }

    /** 整个媒体库。先给出的歌单写在结果里，所以用户自己的歌单排在最前，播放历史排在最后 */
    class Everything(
        context: LibraryContext,
        private val library: LibraryStore,
        private val collections: CollectionStore,
        edits: SongEditStore
    ) : LyricShelf(context, edits) {
        override fun version(): Any = context.visits.value to super.version()

        /** 又放了一首歌、又下载了一首，列着的结果不用跟着闪 */
        override suspend fun members(): Any = library.playlistsDigest()

        override suspend fun read(): LyricSongs {
            val groups = ArrayList<Pair<LyricSpot?, List<Song>>>()
            library.playlists().forEach { groups += LyricSpot(LyricSpotKind.PLAYLIST, it.name, it.id) to library.playlistSongs(it.id) }
            collections.saved().forEach { groups += LyricSpot(LyricSpotKind.COLLECTION, it.title, collection = it) to collections.songs(it) }
            groups += LyricSpot(LyricSpotKind.DOWNLOADS) to library.downloads().map { it.song }
            val heard = library.recentlyPlayed(MAX_HISTORY).map { it.song }
            groups += LyricSpot(LyricSpotKind.HISTORY) to heard.take(HISTORY_PAGE)
            groups += null to heard.drop(HISTORY_PAGE)
            return arrange(groups.asSequence(), isComplete = true, onlyThese = false)
        }
    }

    protected suspend fun arrange(groups: Sequence<Pair<LyricSpot?, List<Song>>>, isComplete: Boolean, onlyThese: Boolean): LyricSongs {
        val songs = LinkedHashMap<String, Song>()
        val spots = HashMap<LyricPlace, LyricSpot>()
        val members = ArrayList<Pair<String, LyricPlace?>>()
        groups.forEach { (spot, listed) ->
            val place = spot?.toPlace()
            if (place != null) spots[place] = spot
            listed.filterNot { it.isBorrowed || it.isStation }.forEach { song ->
                if (song.key !in songs) songs[song.key] = song
                members += song.key to place
            }
        }
        currentCoroutineContext().ensureActive()
        val edited = edits.stored(songs.keys)
        val items = songs.mapValues { (key, song) -> song.toItem(edited[key]) }
        val library = LyricLibrary(members.asSequence().map { (key, place) -> LyricLibrarySong(items.getValue(key), place) }, isComplete, onlyThese)
        return LyricSongs(library, songs, spots)
    }

    /** 共用的规则按来源和编号认歌单，同一张只算一次 */
    private fun LyricSpot.toPlace(): LyricPlace = when (kind) {
        LyricSpotKind.PLAYLIST -> LyricPlace(name, LyricPlace.LOCAL, playlistId)
        LyricSpotKind.COLLECTION -> LyricPlace(name, collection?.key)
        LyricSpotKind.DOWNLOADS, LyricSpotKind.HISTORY -> LyricPlace(name, kind.name)
    }

    private companion object {
        const val MAX_HISTORY = 2_000

        /** “最近播放”那一页只列这么多，更早的搜得到，但没有地方可以翻过去看 */
        const val HISTORY_PAGE = 500
    }
}
