package moe.ouom.neriplayer.engine.lyrics

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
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
import okhttp3.OkHttpClient

/** 按歌名、歌手和时长到各家找歌词，挑选规则就是安卓那一份 */
class LyricFinder(netease: SearchApi, client: OkHttpClient = TrafficCount.client(TrafficSource.CONTENT).build()) {
    private val failed = AtomicInteger()

    /** 到现在为止有几个请求没有答复。匹配器把失败也当成没找到，前后数一次才知道这一趟找全了没有 */
    val failures: Int get() = failed.get()

    private val http = client.newBuilder().callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).addInterceptor { chain ->
        val response = try {
            chain.proceed(chain.request())
        } catch (error: IOException) {
            failed.incrementAndGet()
            throw error
        }
        response.also { if (it.code == TOO_MANY_REQUESTS || it.code >= SERVER_ERROR) failed.incrementAndGet() }
    }.build()
    private val cloudMusic = object : SearchApi {
        override suspend fun search(keyword: String, page: Int) = counted { netease.search(keyword, page) }
        override suspend fun getSongInfo(id: String) = counted { netease.getSongInfo(id) }
    }
    private val amll = AmllLyricsRepository(AmllTtmlClient(http))
    private val qqMusic = QQMusicSearchApi(http)
    private val matcher = EditableLyricsMatcher(
        cloudMusicSearchApi = cloudMusic,
        qqMusicSearchApi = qqMusic,
        kugouLyricsClient = KugouLyricsRepository(KugouLyricsClient(http)),
        lrcLibClient = LrcLibLyricsRepository(LrcLibClient(http)),
        amllTtmlClient = amll,
        youtubeMusicClient = YouTubeMusicClient()
    )

    /** 批量补全歌曲信息时找歌和歌词的地方：网易云和 QQ 音乐的曲库，加上各家歌词 */
    val songs: SongCompletionSources = PlatformSongCompletionSources(listOf(cloudMusic, qqMusic), matcher)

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

    private suspend fun <T> counted(ask: suspend () -> T): T = try {
        ask()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        failed.incrementAndGet()
        throw error
    }

    companion object {
        private const val CALL_TIMEOUT_S = 12L
        private const val TOO_MANY_REQUESTS = 429
        private const val SERVER_ERROR = 500

        /** 安卓给 YouTube 和自建服务器自动配词时的先后顺序 */
        val AUTOMATIC_ORDER = listOf(
            EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.CLOUD_MUSIC,
            EditableLyricMatchSource.QQ_MUSIC, EditableLyricMatchSource.LRCLIB
        )
    }
}
