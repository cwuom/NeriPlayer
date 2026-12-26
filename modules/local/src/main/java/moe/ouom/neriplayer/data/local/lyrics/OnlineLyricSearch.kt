package moe.ouom.neriplayer.data.local.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongMatcher
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource

/** [hits] 为空时，[elsewhere] 是平台搜到但曲库里没有的那首歌；[failed] 表示一个平台都没问到 */
data class OnlineLyricResult(
    val hits: List<LyricHit>,
    val elsewhere: LyricSongCandidate? = null,
    val failed: Boolean = false
)

/** 请平台按歌词找出歌名，再看曲库里有没有这些歌。前一个平台的结果都不在曲库里时，才问后一个 */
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
        var elsewhere: LyricSongCandidate? = null
        var answered = false
        for (index in sources.indices) {
            val matcher = LyricSongMatcher(ask(index, words) ?: continue, key)
            answered = true
            val hits = matcher.hitsIn(library)
            if (hits.isNotEmpty()) return@withContext OnlineLyricResult(hits)
            elsewhere = elsewhere ?: matcher.best
        }
        OnlineLyricResult(emptyList(), elsewhere, failed = !answered)
    }

    private suspend fun ask(index: Int, words: String): List<LyricSongCandidate>? {
        val question = index to words
        synchronized(answers) { answers[question] }?.let { return it }
        return try {
            sources[index].search(words).also { answer -> synchronized(answers) { answers[question] = answer } }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Lyric search source $index did not answer", error)
            null
        }
    }

    private suspend fun LyricSongMatcher.hitsIn(library: LyricLibrary): List<LyricHit> {
        if (best == null) return emptyList()
        val cached = LyricLibrary(cachedPlaylistSongs(neteaseIds, titles).asSequence())
        val found = (library.entries.asSequence() + cached.entries)
            .mapNotNull { entry -> match(entry.item.song)?.let { entry.toHit(it.excerpt, it.sameSong) } }
            .distinctBy { it.song.displayName() to it.song.displayArtist() }
            .toList()
        // 只有歌名一样的多半是别的歌，有确定的就不拿出来
        return found.filter { it.sameSong }.ifEmpty { found }.take(MAX_HITS)
    }

    private companion object {
        const val TAG = "OnlineLyricSearch"
        const val MAX_ANSWERS = 8
        const val MAX_HITS = 50
    }
}
