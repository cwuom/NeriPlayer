package moe.ouom.neriplayer.platform.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_MIN_CANDIDATE_SCORE
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_SCORE_MEDIUM
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.importFallbackQuery
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import moe.ouom.neriplayer.platform.playlistimport.text.parsePlainPlaylistLine

/** 与导入歌单用同一套打分，[sure] 表示不用再让用户挑 */
class AccountSongMatch(val song: SongItem, val score: Int) {
    val sure: Boolean get() = score >= IMPORT_SCORE_MEDIUM
}

/** 候选里的第 [index] 首最像 */
class ClosestSong(val index: Int, val score: Int) {
    val sure: Boolean get() = score >= IMPORT_SCORE_MEDIUM
}

fun closestSong(wanted: ImportTrackCandidate, candidates: List<ImportTrackCandidate>): ClosestSong? {
    val entry = wanted.asEntry()
    return candidates.mapIndexed { index, candidate -> ClosestSong(index, scoreImportTrack(entry, candidate).score) }
        .maxByOrNull(ClosestSong::score)?.takeIf { it.score >= IMPORT_MIN_CANDIDATE_SCORE }
}

/** 先按歌名和歌手搜，没有把握时去掉括号和多余的歌手再搜一次 */
internal suspend fun <T> bestMatch(
    wanted: ImportTrackCandidate,
    search: suspend (String) -> List<T>,
    score: (PlaylistImportEntry, T) -> Int,
    song: (T) -> SongItem
): AccountSongMatch? {
    val entry = wanted.asEntry()
    suspend fun best(query: String) = search(query).map { it to score(entry, it) }.maxByOrNull { it.second }
    val first = best(entry.query)
    val again = importFallbackQuery(entry)?.takeIf { first == null || first.second < IMPORT_SCORE_MEDIUM }?.let { best(it) }
    val (found, points) = listOfNotNull(first, again).maxByOrNull { it.second } ?: return null
    return AccountSongMatch(song(found), points).takeIf { points >= IMPORT_MIN_CANDIDATE_SCORE }
}

internal fun SongItem.asCandidate() = ImportTrackCandidate(name, artist, album, durationMs)

/** 视频的标题常常写成“歌手 - 歌名”，作者又是搬运的人，所以拆开的两种读法也一起试 */
private fun ImportTrackCandidate.asEntry(): PlaylistImportEntry {
    val parts = parsePlainPlaylistLine(title)?.parts?.takeIf { it.size == 2 }
    return PlaylistImportEntry(
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        alternatives = parts?.let { (one, other) ->
            listOf(PlaylistImportReading(one, other), PlaylistImportReading(other, one))
        }.orEmpty()
    )
}
