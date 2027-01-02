package moe.ouom.neriplayer.data.local.lyrics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.search.names.OtherNameMatcher
import moe.ouom.neriplayer.platform.search.names.OtherNameSource

/** 请平台按译名找出原名，再看曲库里有没有这些歌。前一个平台找到的歌曲库里没有，才问后一个 */
class OnlineNameSearch(
    sources: List<OtherNameSource>,
    cachedPlaylistSongs: suspend (ids: Collection<Long>, titles: Collection<String>) -> List<LyricLibrarySong>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val platforms = PlatformAnswers("OnlineNameSearch", sources.map { it::search })
    private val cachedPlaylists = CachedPlaylists(cachedPlaylistSongs)

    suspend fun search(library: LyricLibrary, words: String): OnlineLyricResult = withContext(dispatcher) {
        var failed = true
        for (index in platforms.indices) {
            val candidates = platforms.ask(index, words) ?: continue
            failed = false
            val hits = OtherNameMatcher(candidates, words).hitsIn(library)
            if (hits.isNotEmpty()) return@withContext OnlineLyricResult(hits)
        }
        OnlineLyricResult(emptyList(), failed = failed)
    }

    private suspend fun OtherNameMatcher.hitsIn(library: LyricLibrary): List<LyricHit> {
        if (isEmpty) return emptyList()
        return cachedPlaylists.entriesWith(library, neteaseIds, titles)
            .mapNotNull { entry -> match(entry.song, entry.song.neteaseSourceId())?.let { entry.toHit(it.name, it.sameSinger) } }
            .sortedByDescending { it.sameSong }
            .withoutRepeats(library.onlyThese)
            .take(MAX_HITS)
    }

    private fun SongItem.neteaseSourceId(): Long? = remoteNeteaseSongIdOrNull() ?: neteaseSongIdOfLocalCopyOrNull()

    private companion object {
        const val MAX_HITS = 50
    }
}
