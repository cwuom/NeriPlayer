package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.findLyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey

/** [finished] 之前还在整理歌词，后面可能补上更多结果。[complete] 为 false 时有歌词没读出来，没搜到不代表没有 */
data class CachedLyricResult(val hits: List<LyricHit>, val finished: Boolean, val complete: Boolean = true)

/**
 * 在本机已有的歌词里搜，不联网
 *
 * 平时什么都不做：第一次搜索时才整理索引，之后只整理有变化的那几首。整理到一半被打断也不白做，
 * 下次接着来；内存里不留歌词
 */
class CachedLyricSearch(
    private val lyricsDirectory: File,
    private val cachedPlaylistSongs: suspend (List<Long>) -> List<LyricLibrarySong>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val cache = NeteaseLyricCache(lyricsDirectory)
    private val turn = Mutex()

    /** 上次整理完时的曲库和缓存目录。不能留住曲库，里面的歌曲换过一批后旧的就该回收 */
    private var indexedLibrary = WeakReference<LyricLibrary>(null)
    private var indexedRevision = 0L

    /** [key] 是 [lyricSearchKey] 归一过的搜索词 */
    fun search(library: LyricLibrary, key: String): Flow<CachedLyricResult> = flow {
        turn.withLock {
            val hits = Hits(library, key)
            val complete = try {
                LyricSearchIndex.open(File(lyricsDirectory, INDEX_DIRECTORY)).use { index -> search(index, library, key, hits) }
            } catch (error: SQLiteException) {
                NPLogger.w(TAG, "Lyric search stopped before every lyric was read", error)
                false
            }
            emit(CachedLyricResult(hits.shown(), finished = true, complete = complete && library.complete))
        }
    }.conflate().flowOn(dispatcher)

    /** 返回歌词是不是都读到了 */
    private suspend fun FlowCollector<CachedLyricResult>.search(
        index: LyricSearchIndex,
        library: LyricLibrary,
        key: String,
        hits: Hits
    ): Boolean {
        hits.add(index.find(key))
        // 先取时间再读文件：整理期间写入的歌词，下次还会再看一遍
        val revision = cache.revision()
        if (!index.isNew && indexedLibrary.get() === library && indexedRevision == revision) return true
        emit(CachedLyricResult(hits.shown(), finished = false))
        val everyLyric = refresh(index, library) { rows ->
            if (hits.add(rows.filter { key in it.body }.map { it.key })) emit(CachedLyricResult(hits.shown(), finished = false))
        }
        indexedLibrary = WeakReference(library.takeIf { everyLyric })
        indexedRevision = revision
        return everyLyric
    }

    private suspend fun refresh(
        index: LyricSearchIndex,
        library: LyricLibrary,
        onRows: suspend (List<LyricIndexRow>) -> Unit
    ): Boolean {
        val files = cache.files()
        var everyLyric = files != null
        val stored = index.stamps()
        val sources = library.storedLyrics() + files.orEmpty().map(::cachedFile)
        sources.filter { stored[it.key] != it.stamp }.sortedByDescending { it.stamp }.chunked(BATCH_SIZE).forEach { batch ->
            val rows = batch.mapNotNull { source ->
                currentCoroutineContext().ensureActive()
                source.toRow()
            }
            // 没读出来的不写进索引，下次搜索时再读
            if (rows.size < batch.size) everyLyric = false
            index.put(rows)
            onRows(rows)
        }
        val live = sources.mapTo(HashSet()) { it.key }
        val gone = stored.keys.filterNot(live::contains)
        // 临时看不见的歌单会让一些歌词暂时没有主人，删了又要重算；多到占地方时才清
        if (files != null && !library.onlyThese && gone.size > maxOf(MIN_ROWS_TO_PRUNE, live.size)) index.remove(gone)
        return everyLyric
    }

    private class Source(val key: String, val stamp: Long, val read: () -> List<List<String>>) {
        fun toRow(): LyricIndexRow? = try {
            LyricIndexRow(key, stamp, read().joinToString("\n") { lyricSearchKey(it.joinToString("\n")) })
        } catch (error: IOException) {
            NPLogger.w(TAG, "A cached lyric file could not be read", error)
            null
        }
    }

    private fun LyricLibrary.storedLyrics(): List<Source> = entries
        .flatMap { entry -> entry.lyrics.entries.filter { neteaseIdOfKey(it.key) == null } }
        .distinctBy { it.key }
        .map { (key, song) -> Source(key, Long.MAX_VALUE, song::storedLyricTracks) }

    private fun cachedFile(file: File): Source = Source(cache.keyOf(file), file.lastModified()) { cache.tracks(file) }

    /** 已经找到的歌。要显示的那句现读原来的歌词，读不到或对不上的就不要 */
    private inner class Hits(private val library: LyricLibrary, private val key: String) {
        /** 曲库里有的歌按曲库的来：用户换过或清空了歌词的，不能又从缓存的歌单里带着旧歌词回来 */
        private val owned by lazy { library.entries.mapNotNullTo(HashSet()) { it.song.neteaseLyricId() } }
        private var hits = emptyList<LyricHit>()

        /** 结果里的歌各有哪些网易云编号。看起来一样的几首合成了一条，每首的编号都要记着 */
        private val songIds = HashMap<Pair<String, String>, MutableSet<Long>>()
        private val cachedPlaces = HashMap<Long, List<LyricPlace>>()

        fun shown(): List<LyricHit> = hits

        suspend fun add(lyricKeys: Collection<String>): Boolean {
            if (lyricKeys.isEmpty()) return false
            val before = hits
            val wanted = lyricKeys.toHashSet()
            add(library, wanted)
            if (library.onlyThese) return hits.size > before.size
            addCachedPlaces()
            // 常见的词会对上几千首，分批查，够显示了就停
            for (songIds in wanted.mapNotNull(::neteaseIdOfKey).filterNot(owned::contains).chunked(LOOKUP_SIZE)) {
                if (hits.size >= MAX_HITS) break
                add(LyricLibrary(cachedPlaylistSongs(songIds).asSequence()), wanted)
            }
            return hits.size > before.size
        }

        /** 曲库里的歌也可能在缓存的歌单里，比如只播放过、没收藏的。只补上在哪个歌单，歌词不从那里拿 */
        private suspend fun addCachedPlaces() {
            val unasked = unaskedIds()
            if (unasked.isNotEmpty()) cachedPlaces += placesOf(unasked)
            hits = hits.map(::withCachedPlaces)
        }

        private fun unaskedIds(): List<Long> = songIds.values.flatten().distinct().filter { it in owned && it !in cachedPlaces }

        private fun withCachedPlaces(hit: LyricHit): LyricHit =
            hit.alsoIn(songIds[hit.song.shownAs()].orEmpty().flatMap { cachedPlaces[it].orEmpty() })

        private suspend fun placesOf(ids: List<Long>): Map<Long, List<LyricPlace>> {
            val found = try {
                cachedPlaylistSongs(ids).groupBy { it.song.neteaseLyricId() }
            } catch (error: SQLiteException) {
                NPLogger.w(TAG, "Cached playlists could not be searched", error)
                emptyMap()
            }
            return ids.associateWith { id -> found[id].orEmpty().mapNotNull { it.place } }
        }

        private suspend fun add(songs: LyricLibrary, wanted: Set<String>) {
            for (entry in songs.entries) {
                currentCoroutineContext().ensureActive()
                if (!hasRoomFor(entry.song)) continue
                val excerpt = entry.lyrics.firstNotNullOfOrNull { (lyricKey, song) ->
                    if (lyricKey in wanted) excerptOf(lyricKey, song) else null
                } ?: continue
                hits = (hits + entry.toHit(excerpt)).withoutRepeats(library.onlyThese)
                songIds.getOrPut(entry.song.shownAs()) { LinkedHashSet() } += listOfNotNull(entry.song.neteaseLyricId())
            }
        }

        /** 够显示了以后不再加新的歌，只补上已有的歌还在哪些歌单，其余的不用再读歌词 */
        private fun hasRoomFor(song: SongItem): Boolean =
            hits.size < MAX_HITS || !library.onlyThese && song.shownAs() in songIds

        private fun excerptOf(lyricKey: String, song: SongItem): LyricExcerpt? {
            val tracks = neteaseIdOfKey(lyricKey)?.let { cache.tracksFor(song, it) } ?: song.storedLyricTracks()
            return tracks.firstNotNullOfOrNull { findLyricExcerpt(it, key) }
        }
    }

    private companion object {
        const val TAG = "CachedLyricSearch"
        const val INDEX_DIRECTORY = "search"
        const val BATCH_SIZE = 64
        const val LOOKUP_SIZE = 200
        const val MIN_ROWS_TO_PRUNE = 200
        const val MAX_HITS = 50
    }
}
