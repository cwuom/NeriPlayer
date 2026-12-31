package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongMatch
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongMatcher
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource

/** [elsewhere] 是平台认出来、但曲库里没有的那首歌；[failed] 表示一个平台都没问到 */
data class OnlineLyricResult(
    val hits: List<LyricHit>,
    val elsewhere: LyricSongCandidate? = null,
    val failed: Boolean = false
)

/** 请平台按歌词找出歌名，再看曲库里有没有这些歌。前一个平台用歌词证明过的歌曲库里没有，才问后一个 */
class OnlineLyricSearch(
    private val sources: List<LyricSongSource>,
    private val cachedPlaylistSongs: suspend (ids: Collection<Long>, titles: Collection<String>) -> List<LyricLibrarySong>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    /** 曲库刷新时同一句话会再搜一遍，记住最近几次的回答就不用再问平台 */
    private val answers = object : LinkedHashMap<Pair<Int, String>, List<LyricSongCandidate>>() {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<Int, String>, List<LyricSongCandidate>>): Boolean = size > MAX_ANSWERS
    }

    suspend fun search(library: LyricLibrary, words: String, key: String): OnlineLyricResult = withContext(dispatcher) {
        var matcher: LyricSongMatcher? = null
        val unsure = ArrayList<LyricHit>()
        for (index in sources.indices) {
            matcher = LyricSongMatcher(ask(index, words) ?: continue, key, earlier = matcher)
            val found = matcher.songsIn(library)
            val proven = found.filter { it.match.proven }
            if (proven.isNotEmpty()) return@withContext OnlineLyricResult(proven.toHits(library.onlyThese).take(MAX_HITS))
            unsure += found.toHits(library.onlyThese)
        }
        OnlineLyricResult(bestOf(unsure, library.onlyThese), elsewhere = matcher?.proven, failed = matcher == null)
    }

    /** 只有歌名一样的多半是别的歌，有歌手也对得上的就不拿出来 */
    private fun bestOf(unsure: List<LyricHit>, everyVersion: Boolean): List<LyricHit> =
        unsure.filter { it.sameSong }.ifEmpty { unsure }.withoutRepeats(everyVersion).take(MAX_HITS)

    private suspend fun ask(index: Int, words: String): List<LyricSongCandidate>? {
        val question = index to words
        synchronized(answers) { answers[question] }?.let { return it }
        return try {
            val answer = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { sources[index].search(words) }
            if (answer == null) NPLogger.w(TAG, "Lyric search source $index took too long")
            answer?.also { synchronized(answers) { answers[question] = it } }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Lyric search source $index did not answer", error)
            null
        }
    }

    private suspend fun LyricSongMatcher.songsIn(library: LyricLibrary): List<Found> = when {
        isEmpty -> emptyList()
        library.onlyThese -> matchesIn(library.entries)
        else -> matchesIn(library.entries + cachedLibrary().entries)
    }

    private fun LyricSongMatcher.matchesIn(entries: List<LyricLibraryEntry>): List<Found> =
        entries.mapNotNull { entry -> match(entry.song, entry.song.neteaseLyricId())?.let { Found(entry, it) } }

    private class Found(val entry: LyricLibraryEntry, val match: LyricSongMatch)

    /** 确定的排在前面，看起来一样的几首里也就留下最确定的 */
    private fun List<Found>.toHits(everyVersion: Boolean): List<LyricHit> =
        map { it.entry.toHit(it.match.excerpt, it.match.sameSong) }.sortedWith(surestFirst).withoutRepeats(everyVersion)

    /** 缓存的歌单读不出来时，内存里的歌单还能照常找 */
    private suspend fun LyricSongMatcher.cachedLibrary(): LyricLibrary = try {
        LyricLibrary(cachedPlaylistSongs(neteaseIds, titles).asSequence())
    } catch (error: SQLiteException) {
        NPLogger.w(TAG, "Cached playlists could not be searched", error)
        LyricLibrary(emptySequence())
    }

    private companion object {
        const val TAG = "OnlineLyricSearch"
        const val MAX_ANSWERS = 8

        /** 底层会反复重试，网络很差时能拖两分钟，这里到点就当作没问到 */
        const val ANSWER_TIMEOUT_MS = 15_000L
        const val MAX_HITS = 50

        val surestFirst = compareByDescending(LyricHit::isCertain).thenByDescending(LyricHit::sameSong)
    }
}
