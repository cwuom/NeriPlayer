package moe.ouom.neriplayer.platform.recognition.search

import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.playlistimport.enrich.applyImportEnrichment
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_MIN_CANDIDATE_SCORE
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportMatcher
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportSearchSources
import moe.ouom.neriplayer.platform.recognition.RecognitionBusyException
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack

/** 把只有歌名歌手的识别结果换成能播的歌 */
fun interface RecognizedSongFinder {
    /** 搜索没得到答复、一首也没找到时抛异常 */
    suspend fun find(track: RecognizedTrack): FoundVersions
}

/** 找到的版本，按匹配程度排好；[limited] 表示有一家嫌搜得太频繁，这些是别家给的，先别再搜了 */
class FoundVersions(val matches: List<ImportMatchCandidate> = emptyList(), val limited: Boolean = false)

private const val MAX_VERSIONS = 3

/** 只搜一两次，比导入整张歌单时停得短 */
private const val PACING_MS = 40L

/** 找歌和补封面分开限时：歌已经找到了，不能因为封面来得慢就一起丢掉 */
private val searchTimeout = 8.seconds
private val metadataTimeout = 3.seconds

/** 一次 [SearchRecognizedSongFinder.find] 最多要这么久。它在外面先开始计时，多留一秒，不能赶在封面的时限前面 */
internal val songLookupTimeout = searchTimeout + metadataTimeout + 1.seconds

/** 先搜网易云，不够像再搜 B 站，然后补上规范的歌名、歌手和封面；规则与歌单导入相同 */
class SearchRecognizedSongFinder(
    private val sources: PlaylistImportSearchSources,
    private val enricher: PlaylistImportEnricher
) : RecognizedSongFinder {

    override suspend fun find(track: RecognizedTrack): FoundVersions {
        val entry = PlaylistImportEntry(
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            coverUrl = track.coverUrl
        )
        // 匹配器连续失败几次后就不再问网易云，每次识别用新的，免得一次断网影响以后
        val search = PoliteSearch(sources)
        val result = withTimeoutOrNull(searchTimeout) { PlaylistImportMatcher(search, PACING_MS).matchEntry(entry) }
        val matches = result?.candidates.orEmpty().filter { it.score >= IMPORT_MIN_CANDIDATE_SCORE }.take(MAX_VERSIONS)
        if (matches.isEmpty()) {
            search.throttled?.let { throw RecognitionBusyException(it) }
            if (result == null || result.neteaseUnavailable || result.biliUnavailable) throw IOException("Search gave no answer")
        }
        return FoundVersions(withMetadata(entry, matches), limited = search.throttled != null)
    }

    /** 来不及补的版本保持搜到时的样子，照样能放 */
    private suspend fun withMetadata(entry: PlaylistImportEntry, matches: List<ImportMatchCandidate>): List<ImportMatchCandidate> {
        val versions = matches.toMutableList()
        withTimeoutOrNull(metadataTimeout) {
            var known = entry
            matches.forEachIndexed { index, match ->
                val metadata = enricher.findMetadata(known, match)
                // 查到过封面就记下来，其余版本不用再查一遍
                metadata?.coverUrl?.let { known = known.copy(coverUrl = it) }
                versions[index] = match.copy(song = applyImportEnrichment(match.song, metadata, lyrics = null))
            }
        }
        return versions
    }
}

/** 匹配器搜不成会再搜一次；被限流以后不能再去打扰对方，直接当作搜不成 */
private class PoliteSearch(private val sources: PlaylistImportSearchSources) : PlaylistImportSearchSources by sources {
    var throttled: NeteaseThrottledException? = null
        private set

    override suspend fun searchNetease(keyword: String): List<SongItem> {
        throttled?.let { throw it }
        return try {
            sources.searchNetease(keyword)
        } catch (limited: NeteaseThrottledException) {
            throttled = limited
            throw limited
        }
    }
}
