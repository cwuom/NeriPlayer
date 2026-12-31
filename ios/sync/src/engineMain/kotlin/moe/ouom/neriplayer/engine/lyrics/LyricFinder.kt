package moe.ouom.neriplayer.engine.lyrics

import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.platform.completion.PlatformSongCompletionSources
import moe.ouom.neriplayer.platform.completion.SongCompletionSources
import moe.ouom.neriplayer.platform.lyrics.api.client.AmllTtmlClient
import moe.ouom.neriplayer.platform.lyrics.api.client.KugouLyricsClient
import moe.ouom.neriplayer.platform.lyrics.api.client.LrcLibClient
import moe.ouom.neriplayer.platform.lyrics.matching.isExternalLyricDurationCompatible
import moe.ouom.neriplayer.platform.lyrics.matching.isReliableLyricMatchIdentity
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsResolver
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.search.api.SearchApi
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient

/** 按歌名、歌手和时长到各家找歌词，挑选规则就是安卓那一份 */
class LyricFinder(netease: SearchApi) {
    private val http = TrafficCount.client(TrafficSource.CONTENT).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build()
    private val amll = AmllLyricsRepository(AmllTtmlClient(http))
    private val qqMusic = QQMusicSearchApi(http)
    private val matcher = EditableLyricsMatcher(
        cloudMusicSearchApi = netease,
        qqMusicSearchApi = qqMusic,
        kugouLyricsClient = KugouLyricsRepository(KugouLyricsClient(http)),
        lrcLibClient = LrcLibLyricsRepository(LrcLibClient(http)),
        amllTtmlClient = amll,
        youtubeMusicClient = YouTubeMusicClient()
    )

    /** 批量补全歌曲信息时找歌和歌词的地方：网易云和 QQ 音乐的曲库，加上各家歌词 */
    val songs: SongCompletionSources = PlatformSongCompletionSources(listOf(netease, qqMusic), matcher)

    /** 给用户自己挑的完整列表，把握大的排前面 */
    suspend fun search(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> = matcher.matchLyrics(request)

    /** 自动选用：歌名、歌手、时长都要对得上，宁可没有也不能错。按 [sources] 的顺序逐家找，找到就停 */
    suspend fun best(request: EditableLyricMatchRequest, sources: List<EditableLyricMatchSource>): RankedEditableLyricMatch? {
        if (request.durationMs <= 0L || request.trackName.isBlank() || request.artistName.isBlank()) return null
        val wanted = request.copy(sources = sources.toSet())
        return sources.firstNotNullOfOrNull { source ->
            matcher.matchHighConfidenceLyricsForSource(wanted, source).firstOrNull { match ->
                val candidate = match.candidate
                match.confidence == EditableLyricMatchConfidence.HIGH && candidate.durationMs > 0L &&
                    isExternalLyricDurationCompatible(request.durationMs, candidate.durationMs) &&
                    isReliableLyricMatchIdentity(request.trackName, request.artistName, candidate.title, candidate.artist)
            }
        }
    }

    /** AMLL 收录的都是人工逐字歌词 */
    suspend fun wordTimed(title: String, artist: String, durationMs: Long): String? =
        AmllLyricsResolver.loadRawByMetadata(title, artist, durationMs, amll, requireDurationMatch = false)?.rawLyrics

    companion object {
        private const val CALL_TIMEOUT_S = 12L

        /** 安卓给 YouTube 和自建服务器自动配词时的先后顺序 */
        val AUTOMATIC_ORDER = listOf(
            EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.CLOUD_MUSIC,
            EditableLyricMatchSource.QQ_MUSIC, EditableLyricMatchSource.LRCLIB
        )
    }
}
