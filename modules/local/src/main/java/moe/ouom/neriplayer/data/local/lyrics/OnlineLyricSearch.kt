package moe.ouom.neriplayer.data.local.lyrics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongMatch
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongMatcher
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource

/** 联网按译名或歌词搜到的歌。[elsewhere] 是平台认出来、但曲库里没有的那首歌；[failed] 表示一个平台都没问到 */
data class OnlineLyricResult(
    val hits: List<LyricHit>,
    val elsewhere: LyricSongCandidate? = null,
    val failed: Boolean = false
)

/** 请平台按歌词找出歌名，再看曲库里有没有这些歌。前一个平台用歌词证明过的歌曲库里没有，才问后一个 */
class OnlineLyricSearch(
    sources: List<LyricSongSource>,
    cachedPlaylistSongs: suspend (ids: Collection<Long>, titles: Collection<String>) -> List<LyricLibrarySong>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val platforms = PlatformAnswers("OnlineLyricSearch", sources.map { it::search })
    private val cachedPlaylists = CachedPlaylists(cachedPlaylistSongs)

    suspend fun search(library: LyricLibrary, words: String, key: String): OnlineLyricResult = withContext(dispatcher) {
        var matcher: LyricSongMatcher? = null
        val unsure = ArrayList<LyricHit>()
        for (index in platforms.indices) {
            matcher = LyricSongMatcher(platforms.ask(index, words) ?: continue, key, earlier = matcher)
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

    private suspend fun LyricSongMatcher.songsIn(library: LyricLibrary): List<Found> {
        if (isEmpty) return emptyList()
        return cachedPlaylists.entriesWith(library, neteaseIds, titles)
            .mapNotNull { entry -> match(entry.song, entry.song.neteaseLyricId())?.let { Found(entry, it) } }
    }

    private class Found(val entry: LyricLibraryEntry, val match: LyricSongMatch)

    /** 确定的排在前面，看起来一样的几首里也就留下最确定的 */
    private fun List<Found>.toHits(everyVersion: Boolean): List<LyricHit> =
        map { it.entry.toHit(it.match.excerpt, it.match.sameSong) }.sortedWith(surestFirst).withoutRepeats(everyVersion)

    private companion object {
        const val MAX_HITS = 50

        val surestFirst = compareByDescending(LyricHit::isCertain).thenByDescending(LyricHit::sameSong)
    }
}
