package moe.ouom.neriplayer.platform.playlistimport.enrich

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.importFallbackQuery
import moe.ouom.neriplayer.platform.playlistimport.match.normalizeImportText
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists
import moe.ouom.neriplayer.platform.playlistimport.text.parseFlexibleDurationMs

/** 补齐要用到的外部查询，抽成接口方便测试 */
interface PlaylistImportEnrichSources {
    suspend fun searchQQ(keyword: String): List<SongSearchInfo>

    /** 只返回高置信度的歌词候选 */
    suspend fun matchLyrics(
        request: EditableLyricMatchRequest,
        source: EditableLyricMatchSource
    ): List<RankedEditableLyricMatch>
}

private const val TAG = "PlaylistImportEnricher"

/** QQ 音乐的结果要和用户写的歌名歌手对得上这么多分，才拿它的封面和歌名 */
internal const val IMPORT_QQ_ACCEPT_SCORE = 78

/** 歌词先找酷狗，酷狗没有再找 QQ 音乐 */
private val lyricSourceOrder = listOf(EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.QQ_MUSIC)

/**
 * 给匹配到的歌补封面、规范歌名和歌词。
 *
 * 只处理搜索匹配出来的 B 站音源，以及缺封面的网易云歌曲；
 * 用户直接贴的 B 站视频和收藏夹保持原样，那是他们自己挑的内容。
 */
class PlaylistImportEnricher(
    private val sources: PlaylistImportEnrichSources,
    private val pacingMs: Long = 120L
) {
    suspend fun findMetadata(entry: PlaylistImportEntry, candidate: ImportMatchCandidate): ImportTrackMetadata? {
        if (!candidate.needsMetadata()) return null
        entry.coverUrl?.takeIf { it.isNotBlank() && entry.title.isNotBlank() }?.let { cover ->
            return ImportTrackMetadata(title = entry.title, artist = entry.artist, coverUrl = cover)
        }
        val results = searchQQ(entry.query).ifEmpty { importFallbackQuery(entry)?.let { searchQQ(it) }.orEmpty() }
        return pickImportQQMetadata(entry, candidate, results)
    }

    suspend fun findLyrics(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate,
        metadata: ImportTrackMetadata?,
        preferWordTimed: Boolean = true
    ): ImportTrackLyrics? {
        if (candidate.source != ImportMatchSource.BILIBILI || candidate.direct) return null
        val readings = importLyricReadings(entry, candidate, metadata)
        for (source in lyricSourceOrder) {
            for (reading in readings) {
                val request = EditableLyricMatchRequest(
                    keyword = "${reading.title} ${reading.artist}",
                    trackName = reading.title,
                    artistName = reading.artist,
                    albumName = entry.album.takeIf { it.isNotBlank() },
                    // 以实际要播放的视频时长为准，时间轴对不上的歌词宁可不要
                    durationMs = candidate.song.durationMs.coerceAtLeast(0L),
                    preferWordTimed = preferWordTimed,
                    sources = setOf(source)
                )
                val match = guarded("lyrics $source") { sources.matchLyrics(request, source) }
                    ?.firstOrNull(::isUsableImportLyricMatch)
                delay(pacingMs)
                if (match != null) return match.toImportLyrics()
            }
        }
        return null
    }

    private suspend fun searchQQ(keyword: String): List<SongSearchInfo> {
        if (keyword.isBlank()) return emptyList()
        val results = guarded("qq search") { sources.searchQQ(keyword) }.orEmpty()
        delay(pacingMs)
        return results
    }

    private suspend fun <T> guarded(label: String, block: suspend () -> T): T? {
        return try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "$label failed: ${error.javaClass.simpleName} ${error.message}")
            null
        }
    }
}

/**
 * 找歌词用的歌名歌手。QQ 音乐核对过的最可信；没有就先用匹配命中的读法，
 * 「周杰伦 - 晴天」这种分不清先后的行再把另一种读法也试一遍，对不上的歌词匹配自己会拒掉。
 * 没有歌手只凭歌名找歌词，很容易拿到同名歌的词，所以缺歌手的读法不用。
 */
internal fun importLyricReadings(
    entry: PlaylistImportEntry,
    candidate: ImportMatchCandidate,
    metadata: ImportTrackMetadata?
): List<PlaylistImportReading> {
    val title = metadata?.title?.takeIf { it.isNotBlank() }
    val artist = metadata?.artist?.takeIf { it.isNotBlank() }
    val readings = if (title != null || artist != null) {
        listOf(PlaylistImportReading(title ?: entry.title, artist ?: entry.artist))
    } else {
        entry.readings.sortedByDescending { it == candidate.reading }
    }
    return readings.filter { it.title.isNotBlank() && it.artist.isNotBlank() }
}

private fun ImportMatchCandidate.needsMetadata(): Boolean {
    return when (source) {
        ImportMatchSource.BILIBILI -> !direct
        ImportMatchSource.NETEASE -> song.coverUrl.isNullOrBlank()
    }
}

/**
 * 从 QQ 音乐的搜索结果里挑出用户想要的那首。
 * 用户只写了歌名时，同名歌很多，必须在 B 站视频的标题或 UP 主里见到这位歌手才算数。
 */
internal fun pickImportQQMetadata(
    entry: PlaylistImportEntry,
    candidate: ImportMatchCandidate,
    results: List<SongSearchInfo>
): ImportTrackMetadata? {
    val videoText = normalizeImportText("${candidate.song.name} ${candidate.song.artist}")
    return results.asSequence()
        .map { info ->
            val track = ImportTrackCandidate(
                title = info.songName,
                artist = info.singer,
                album = info.albumName.orEmpty(),
                durationMs = parseFlexibleDurationMs(info.duration)
            )
            info to scoreImportTrack(entry, track).score
        }
        .filter { (info, score) ->
            score >= IMPORT_QQ_ACCEPT_SCORE && (entry.artist.isNotBlank() || info.artistAppearsIn(videoText))
        }
        .maxByOrNull { it.second }
        ?.first
        ?.let { info ->
            ImportTrackMetadata(
                title = info.songName,
                artist = info.singer,
                coverUrl = info.coverUrl?.takeIf { it.isNotBlank() },
                qqSongMid = info.id
            )
        }
}

private fun SongSearchInfo.artistAppearsIn(normalizedText: String): Boolean {
    return splitImportArtists(singer).any { artist ->
        val normalized = normalizeImportText(artist)
        normalized.isNotBlank() && normalizedText.contains(normalized)
    }
}

internal fun isUsableImportLyricMatch(match: RankedEditableLyricMatch): Boolean {
    return match.candidate.lyrics.isNotBlank() && match.timelineFit != EditableLyricTimelineFit.OVERFLOWS
}

private fun RankedEditableLyricMatch.toImportLyrics(): ImportTrackLyrics {
    return ImportTrackLyrics(
        lyric = normalizeImportLyricText(candidate.lyrics),
        translatedLyric = candidate.translatedLyrics?.takeIf { it.isNotBlank() }?.let(::normalizeImportLyricText),
        source = candidate.source,
        sourceSongId = candidate.id
    )
}

/** 统一成播放器存歌词用的 LRC / 逐字格式；解析不了的原样保留 */
internal fun normalizeImportLyricText(raw: String): String {
    return runCatching { parseNeteaseLyricsAuto(raw).toEditableLyricsText() }
        .getOrDefault("")
        .ifBlank { raw.trim() }
}
