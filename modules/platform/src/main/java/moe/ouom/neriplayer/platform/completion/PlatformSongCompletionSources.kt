package moe.ouom.neriplayer.platform.completion

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.search.api.SearchApi

class PlatformSongCompletionSources(
    private val searchApis: List<SearchApi>,
    private val lyrics: EditableLyricsMatcher
) : SongCompletionSources {
    override suspend fun search(keyword: String): List<SongSearchInfo> = coroutineScope {
        searchApis.map { api -> async { api.searchOrEmpty(keyword) } }.awaitAll().flatten()
    }

    private suspend fun SearchApi.searchOrEmpty(keyword: String): List<SongSearchInfo> =
        runCatchingNonCancellation { search(keyword, page = 1).take(MAX_RESULTS) }
            .onFailure { NPLogger.w(TAG, "track search failed: ${it.javaClass.simpleName}") }
            .getOrDefault(emptyList())

    override suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> = lyrics.matchLyrics(request)

    private companion object {
        const val TAG = "SongCompletion"
        const val MAX_RESULTS = 10
    }
}
