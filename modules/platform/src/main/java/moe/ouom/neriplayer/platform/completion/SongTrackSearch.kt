package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.music.SongSearchInfo

/** 一次搜索要请求两个曲库，标题再乱也不能没完没了地试 */
private const val MAX_SEARCHES = 6
private const val MAX_TRACKS = 4
private const val MAX_SINGERS = 2
private const val SHARED_BONUS = 6

private const val LIVE = "现场"
private const val BACKING = "伴奏"
private val liveVideo = Regex("""现场|演唱会|音乐节|(?<![a-z])live(?![a-z])""", RegexOption.IGNORE_CASE)
private val backingVideo = Regex("""伴奏|karaoke|instrumental|off vocal""", RegexOption.IGNORE_CASE)

/** 一种读法找不到，就换一种再搜，直到认准或者次数用完 */
internal class SongTrackSearch(private val sources: SongCompletionSources, private val query: SongCompletionQuery) {
    private val reading = readVideoTitle(query.title, query.artist)
    private val matcher = SongVideoMatcher(query, reading)
    private val found = LinkedHashMap<String, FoundSong>()
    private val asked = HashSet<String>()

    private class FoundSong(val info: SongSearchInfo, var position: Int)

    /** 按把握从大到小 */
    suspend fun run(): List<CompletedTrack> {
        var matches = emptyList<SongVideoMatch>()
        while (asked.size < MAX_SEARCHES && matches.firstOrNull()?.confidence != EditableLyricMatchConfidence.HIGH) {
            val keyword = nextKeyword(matches.firstOrNull()) ?: break
            asked += keyword.lowercase()
            sources.search(keyword).groupBy { it.source }.values.forEach(::remember)
            matches = rank()
        }
        return matches.toTracks()
    }

    private fun remember(results: List<SongSearchInfo>) = results.forEachIndexed { position, info ->
        val song = found.getOrPut("${info.source}:${info.id}") { FoundSong(info, position) }
        song.position = minOf(song.position, position)
    }

    private fun nextKeyword(best: SongVideoMatch?): String? {
        val options = if (best?.identified == true && !best.otherVersion) {
            sameSongOtherVersion(best)
        } else {
            reading.precise.asSequence() + singersSeen().asSequence().flatMap(reading::withSinger) + reading.loose
        }
        return options.firstOrNull { it.lowercase() !in asked }
    }

    /** 歌已经认准了，只差现场或伴奏的那一版 */
    private fun sameSongOtherVersion(best: SongVideoMatch): Sequence<String> {
        val version = when {
            backingVideo.containsMatchIn(reading.text) -> BACKING
            liveVideo.containsMatchIn(reading.text) -> LIVE
            else -> return emptySequence()
        }
        val info = best.track.info
        return sequenceOf("${info.songName.substringBefore('(').trim()} ${info.singer.substringBefore('/')} $version")
    }

    /** 搜回来的歌手里，哪些名字就写在标题上 */
    private fun singersSeen(): List<String> = found.values.flatMap { matcher.singersIn(it.info) }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(MAX_SINGERS)

    private fun rank(): List<SongVideoMatch> {
        val matches = found.values.mapNotNull { matcher.match(it.info, it.position) }
        // 有的歌就叫「周杰伦」；标题里的周杰伦已经是别的歌的歌手，这首就不是要找的
        val people = matches.filter { it.identified }.flatMapTo(HashSet()) { it.singers }
        // 两个曲库都有的比只有一边有的可信
        val shared = matches.groupBy { it.track.identity }.filterValues { same -> same.distinctBy { it.track.info.source }.size > 1 }.keys
        return matches.sortedWith(
            compareByDescending<SongVideoMatch> { it.confidence.rank }
                .thenBy { it.track.name in people }
                .thenByDescending { it.score + if (it.track.identity in shared) SHARED_BONUS else 0 }
        )
    }

    private fun List<SongVideoMatch>.toTracks(): List<CompletedTrack> {
        val performer = (reading.performer ?: query.artist).takeIf { isCoverVideo(reading.text) }
        return groupBy { it.track.identity }.values.take(MAX_TRACKS).map { it.toTrack(performer) }
    }
}

/** 这些是同一首歌；翻唱视频的歌手换成 [performer] */
private fun List<SongVideoMatch>.toTrack(performer: String?): CompletedTrack {
    val best = first()
    val info = best.track.info
    return CompletedTrack(
        title = info.songName.trim(),
        artist = performer?.takeUnless { isCoverVideo(info.songName) } ?: info.singer.trim(),
        // 两边是同一首时，一边没给封面就用另一边的
        coverUrl = firstNotNullOfOrNull { it.track.coverUrl },
        durationMs = best.track.durationMs,
        confidence = best.confidence
    )
}
