package moe.ouom.neriplayer.kmp.library

import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingWords
import moe.ouom.neriplayer.data.roaming.isConclusive
import moe.ouom.neriplayer.data.roaming.roamingRest
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.runCatchingApi

/**
 * 可以拿来漫游的一个歌单，分析到哪了。
 *
 * @property key 存盘用的编号
 * @property playlistId 本地歌单的编号，收藏的平台歌单是 0
 * @property remaining 还没分析的歌
 */
data class RoamingSource(
    val key: String, val playlistId: Long, val name: String, val coverUrl: String?, val analyzed: Int, val total: Int, val remaining: List<Song>
)

/** 把曲库里的歌和分析结果对上，给出某个范围里能漫游的歌。两边有变化都会再给一次 */
internal class RoamingLibrary(
    scope: CoroutineScope,
    private val context: LibraryContext,
    private val library: LibraryStore,
    private val collections: CollectionStore,
    private val listening: ListeningStore,
    private val edits: SongEditStore,
    private val insights: SongInsights,
    /** 关掉的平台不算 */
    private val isAllowed: (Song) -> Boolean
) {
    private data class Source(val key: String, val playlistId: Long, val name: String, val coverUrl: String?, val songs: List<Song>)

    /** @property known 上次归好类的歌，没变的直接拿来用 */
    private class Contents(
        val sources: List<Source>, val played: List<Song>, val moods: Map<String, TrackMood>, val words: Map<String, RoamingWords>,
        val known: MutableStateFlow<RoamingCatalog<Song>?>
    )

    /** 读不出来时为空。没人看也没在补歌时就不留着，几千首歌要占好几兆 */
    private val contents: Flow<Contents?> = flow {
        val reader = Reader()
        combine(context.revision, insights.revision) { library, _ -> library }.conflate().collect { revision ->
            val started = TimeSource.Monotonic.markNow()
            emit(runCatchingApi { reader.read(revision) })
            // 预处理时每算完一首都会写一次，曲库越大歇得越久
            delay(roamingRest(started.elapsedNow()))
        }
    }.flowOn(Dispatchers.Default).shareIn(scope, SharingStarted.WhileSubscribed(LINGER_MS, replayExpirationMillis = 0), replay = 1)

    /** [chosen] 为空是所有歌，连同听过的；选过的歌单都删掉了也当作没选。读不出来时为空。歌单和封面也都算好了 */
    fun catalog(chosen: Set<String>): Flow<RoamingCatalog<Song>?> = flow {
        var shown: RoamingCatalog<Song>? = null
        contents.conflate().collect { all ->
            if (all == null) return@collect emit(null)
            val started = TimeSource.Monotonic.markNow()
            val catalog = all.catalog(chosen)
            // 记录库改的多半是别的歌，歌单不用重算，界面也不用重画
            if (shown?.hasSameSongs(catalog) != true) {
                catalog.prepare()
                shown = catalog
                emit(catalog)
            }
            delay(roamingRest(started.elapsedNow()))
        }
    }.flowOn(Dispatchers.Default)

    /** 只读一次，不算歌单：补歌和打开一个自动歌单时用。读不出来时为空 */
    suspend fun current(chosen: Set<String>): RoamingCatalog<Song>? = withContext(Dispatchers.Default) { contents.first()?.catalog(chosen) }

    private fun Contents.catalog(chosen: Set<String>): RoamingCatalog<Song> {
        val picked = sources.filter { it.key in chosen }
        val songs = if (picked.isEmpty()) sources.flatMap { it.songs } + played else picked.flatMap { it.songs }
        return RoamingCatalog.from(
            songs.asSequence().map { it.key to it }, moods, { words[it.key] ?: RoamingWords(listOf(it.title), it.artist) }, Song::coverUrl, known.value
        ).also { known.value = it }
    }

    /** 每个歌单分析过几首 */
    val coverage: Flow<List<RoamingSource>?> = flow {
        contents.conflate().collect { all ->
            val started = TimeSource.Monotonic.markNow()
            emit(all?.sources?.map { source ->
                val songs = source.songs.distinctBy { it.key }
                val remaining = songs.filterNot { all.moods[it.key]?.isConclusive == true }
                RoamingSource(source.key, source.playlistId, source.name, source.coverUrl, songs.size - remaining.size, songs.size, remaining)
            })
            delay(roamingRest(started.elapsedNow()))
        }
    }.flowOn(Dispatchers.Default)

    /** 只在读的这段时间里记着：收藏的歌单和歌词又大又很少变，没变就不再解一遍 */
    private inner class Reader {
        private var kept: List<SavedCollection>? = null
        private var saved = emptyList<Source>()
        private val lyrics = HashMap<String, String>()
        private val known = MutableStateFlow<RoamingCatalog<Song>?>(null)
        private var ownRevision: Long? = null
        private var own = emptyList<Source>()

        suspend fun read(revision: Long): Contents {
            // 预处理只动分析结果，歌单没变就不用把几千首歌再解一遍
            if (revision != ownRevision) {
                val songs = library.songsByPlaylist()
                own = library.playlists().map { Source("local:${it.id}", it.id, it.name, it.coverUrl, songs[it.id].orEmpty()) }
                ownRevision = revision
            }
            // 关掉平台不算曲库有变化，所以留着全部，每次再挑
            val sources = (own + savedSources()).map { it.copy(songs = usable(it.songs)) }.filter { it.songs.isNotEmpty() }
            val played = usable(listening.heardWithMood())
            val moods = insights.moods()
            val wanted = HashMap<String, Song>()
            for (song in sources.asSequence().flatMap { it.songs } + played) if (moods[song.key]?.isConclusive == true) wanted[song.key] = song
            return Contents(sources, played, moods, words(wanted), known)
        }

        private suspend fun savedSources(): List<Source> {
            val now = collections.kept()
            // 收藏没变时给的是同一份
            if (now !== kept) {
                saved = now.map { item -> Source("saved:${item.ref.key}", 0L, item.ref.title, item.ref.coverUrl, edits.decorate(collections.songs(item.ref))) }
                kept = now
            }
            return saved
        }

        private fun usable(songs: List<Song>) = songs.filter { !it.isStation && !it.isBorrowed && isAllowed(it) }

        /** 改过的歌词最准，其次是存下来的。没有歌词的下次再看，可能刚取到 */
        private suspend fun words(songs: Map<String, Song>): Map<String, RoamingWords> {
            val missing = songs.keys - lyrics.keys
            val edited = context.database.readAside {
                // 换过来源或偏好的歌存着好几份，新的在前
                val stored = query("SELECT song_key FROM lyrics_cache ORDER BY saved_at DESC") { it.getText(0) }
                    .mapNotNull { key -> LyricsRepository.songKeysOf(key).firstOrNull { it in missing }?.let { key to it } }
                for (batch in stored.chunked(KEYS_PER_QUERY)) {
                    val texts = query(LYRIC_TEXT + batch.joinToString(",", "(", ")") { "?" }, *batch.map { it.first }.toTypedArray()) { row ->
                        row.getText(0) to if (row.isNull(1)) "" else row.getText(1)
                    }.toMap()
                    for ((key, song) in batch) texts[key]?.takeIf(String::isNotBlank)?.let { if (song !in lyrics) lyrics[song] = it }
                }
                query(EDITS) { row -> row.getText(0) to ((if (row.isNull(1)) null else row.getText(1)) to if (row.isNull(2)) null else row.getText(2)) }.toMap()
            }.value
            return songs.mapValues { (key, song) ->
                val (title, lyric) = edited[key] ?: (null to null)
                RoamingWords(listOfNotNull(song.title, title).distinct(), song.artist, lyric?.takeIf(String::isNotBlank) ?: lyrics[key])
            }
        }
    }

    private companion object {
        const val LINGER_MS = 5_000L
        const val KEYS_PER_QUERY = 500

        /** 认语种和纯音乐只看开头几十行，带着逐字时间的整首歌词有几十 KB */
        const val LYRIC_TEXT = "SELECT song_key, (SELECT group_concat(line, char(10)) FROM (" +
            "SELECT json_extract(value, '$.text') AS line FROM json_each(payload, '$.lines') LIMIT 60)) FROM lyrics_cache WHERE json_valid(payload) AND song_key IN "
        const val EDITS = "SELECT song_key, json_extract(payload, '$.title'), json_extract(payload, '$.edit.lyric') FROM song_edits WHERE json_valid(payload)"
    }
}
