package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.playlistimport.enrich.normalizeImportLyricText

/** 补全歌曲信息要用到的外部查询 */
interface SongCompletionSources {
    /** 同时搜网易云和 QQ 音乐；一边搜不到不影响另一边 */
    suspend fun search(keyword: String): List<SongSearchInfo>

    suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch>
}

/** 曲库里的一首歌，用来替换视频的标题、UP 主和截图 */
data class CompletedTrack(
    val title: String,
    val artist: String,
    val coverUrl: String?,
    val durationMs: Long = 0L,
    val confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH
)

data class CompletedLyrics(
    val lyrics: String,
    val translatedLyrics: String?,
    val source: EditableLyricMatchSource,
    val sourceSongId: String,
    val title: String,
    val artist: String,
    val coverUrl: String?,
    val confidence: EditableLyricMatchConfidence,
    val hasWordTiming: Boolean,
    /** 时长和要播放的这份音频对得上；对不上时时间轴多半是错开的 */
    val timelineFits: Boolean,
    val romanizedLyrics: String? = null
)

/** 一首歌要补什么、照什么找 */
data class SongCompletionQuery(
    /** 视频标题或歌名 */
    val title: String,
    /** UP 主或歌手 */
    val artist: String,
    val durationMs: Long,
    /** 标题是视频标题，要先认出是哪首歌 */
    val isVideo: Boolean
)

/**
 * 照着视频标题找到歌曲本来的歌名、歌手、封面和歌词
 *
 * 曲库的结果必须连歌名带歌手都能在视频标题或 UP 主名里见到，才算有把握；
 * 只对上歌名、版本不一样、或者是翻唱的，也给出来，但要用户自己确认
 */
class SongCompletionFinder(private val sources: SongCompletionSources) {
    /** 按把握从大到小；第一个是推荐的 */
    suspend fun findTracks(query: SongCompletionQuery): List<CompletedTrack> {
        if (!query.isVideo) return listOf(CompletedTrack(query.title, query.artist, coverUrl = null, query.durationMs))
        return SongTrackSearch(sources, query).run()
    }

    /**
     * 先找时长和这份音频一样的歌词。视频常常多一段片头，这时再按 [track] 自己的时长找一遍，
     * 找到的歌词是对的，但时间轴要校准过才准
     */
    suspend fun findLyrics(query: SongCompletionQuery, track: CompletedTrack, preferWordTimed: Boolean): List<CompletedLyrics> {
        if (track.title.isBlank()) return emptyList()
        val fitting = matchLyrics(track, query.durationMs, preferWordTimed).map { it.toCompleted(timelineFits = true) }
        if (fitting.any { it.confidence != EditableLyricMatchConfidence.LOW } || !query.isVideo) return fitting
        if (track.durationMs <= 0L || track.durationMs == query.durationMs) return fitting
        val shifted = matchLyrics(track, track.durationMs, preferWordTimed).map { it.toCompleted(timelineFits = false) }
        return (shifted + fitting).distinctBy { it.lyrics }.take(MAX_LYRICS)
    }

    private suspend fun matchLyrics(track: CompletedTrack, durationMs: Long, preferWordTimed: Boolean): List<RankedEditableLyricMatch> {
        val request = EditableLyricMatchRequest(
            keyword = "${track.title} ${track.artist}".trim(),
            trackName = track.title,
            artistName = track.artist,
            durationMs = durationMs.coerceAtLeast(0L),
            preferWordTimed = preferWordTimed,
            sources = lyricSources
        )
        return sources.matchLyrics(request)
            .filter { it.candidate.lyrics.isNotBlank() && it.timelineFit != EditableLyricTimelineFit.OVERFLOWS }
            .distinctBy { it.candidate.lyrics.trim() }
            .take(MAX_LYRICS)
    }

    private fun RankedEditableLyricMatch.toCompleted(timelineFits: Boolean) = CompletedLyrics(
        lyrics = normalizeImportLyricText(candidate.lyrics),
        translatedLyrics = candidate.translatedLyrics?.takeIf(String::isNotBlank)?.let(::normalizeImportLyricText),
        source = candidate.source,
        sourceSongId = candidate.id,
        title = candidate.title,
        artist = candidate.artist,
        coverUrl = candidate.coverUrl?.takeIf(String::isNotBlank),
        confidence = confidence,
        hasWordTiming = hasWordTiming,
        timelineFits = timelineFits
    )
}

/** AMLL 体积大且慢，YouTube 的歌词没有时间，都留给单曲编辑器 */
private val lyricSources = setOf(
    EditableLyricMatchSource.CLOUD_MUSIC,
    EditableLyricMatchSource.QQ_MUSIC,
    EditableLyricMatchSource.KUGOU,
    EditableLyricMatchSource.LRCLIB
)
private const val MAX_LYRICS = 4
