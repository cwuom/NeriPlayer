package moe.ouom.neriplayer.platform.playlistimport.match

import kotlin.math.abs
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading

private const val BILI_TITLE_HIT = 52
private const val BILI_ARTIST_HIT = 26
private const val BILI_UNKNOWN_ARTIST = 8
private const val BILI_VERSION_PENALTY = 9
private const val BILI_NOISE_PENALTY = 10
private const val BILI_MAX_PENALTY = 22

/** 视频标题里出现这些词多半不是单曲本体 */
private val biliNoiseMarkers = listOf(
    "合集", "串烧", "歌单", "小时", "循环", "教学", "教程", "reaction", "助眠", "直播", "翻跳", "舞蹈",
    "手势舞", "练习室", "混剪", "盘点", "排行", "试音", "测评", "解说", "乐评"
)
private val biliQualityRegex = Regex("""官方|official|mv|无损|hi ?res|完整版|高音质|flac""")

/**
 * 给 B 站视频打 0..100 分。视频标题不规整，只能看歌名和歌手有没有出现在标题或 UP 主名里，
 * 再用时长和「合集 / 教学 / 翻唱」这类标记排除不是单曲的视频。
 */
fun scoreImportBiliVideo(entry: PlaylistImportEntry, video: SearchVideoItem): ImportMatchScore {
    val title = normalizeImportText(video.titlePlain)
    val shared = durationScore(entry.durationMs, video.durationSec) +
        (if (biliQualityRegex.containsMatchIn(title)) 4 else 0) +
        playCountScore(video.play)
    return entry.readings.mapIndexed { index, reading ->
        val base = scoreBiliReading(reading, title, normalizeImportText(video.author))
        // 歌名都没对上时，时长和播放量不该把分数抬过门槛
        val score = if (base.titleHit) base.score + shared + (if (index == 0) 2 else 0) else base.score
        // 要现场版视频却没提，或者要原曲视频却标着伴奏、翻唱：时长再像也只能待确认。
        // 写了歌手而视频里哪儿都找不到这个人也一样，同名的歌太多了
        val mismatch = hasBiliVersionMismatch(reading, video.titlePlain, title)
        val unconfirmed = ImportMatchScore(0, reading, mismatch, artistUnconfirmed = base.artistMissing)
        unconfirmed.copy(score = score.coerceIn(0, unconfirmed.ceiling))
    }.maxBy { it.score }
}

private class BiliReadingScore(val score: Int, val titleHit: Boolean, val artistMissing: Boolean)

private fun scoreBiliReading(reading: PlaylistImportReading, videoTitle: String, author: String): BiliReadingScore {
    val compactTitle = videoTitle.compact()
    val songTitle = importTitleCore(reading.title).compact()
    val artists = splitImportArtists(reading.artist).map { it.compact() }.filter { it.length >= 2 }
    val artistHit = artists.any { compactTitle.contains(it) || author.compact().contains(it) }
    // 「光」这样的单字歌名随便哪个标题里都可能出现：要它在标题里自成一词，并且歌手也对得上才算
    val singleCharacterHit = songTitle.length == 1 && artistHit && videoTitle.split(' ').contains(songTitle)
    val titleHit = singleCharacterHit || (songTitle.length >= 2 && compactTitle.contains(songTitle))
    var score = if (titleHit) BILI_TITLE_HIT else tokenOverlapScore(reading.title, videoTitle)
    score += when {
        reading.artist.isBlank() -> BILI_UNKNOWN_ARTIST
        artistHit -> BILI_ARTIST_HIT
        else -> 0
    }
    score -= biliPenalty(reading, videoTitle)
    return BiliReadingScore(score, titleHit, artistMissing = reading.artist.isNotBlank() && !artistHit)
}

private fun tokenOverlapScore(songTitle: String, videoTitle: String): Int {
    val tokens = importTitleCore(songTitle).split(' ').filter { it.length >= 2 }
    if (tokens.isEmpty()) return 0
    val hits = tokens.count { videoTitle.contains(it) }
    return when {
        hits == tokens.size -> 34
        hits * 2 >= tokens.size -> 18
        else -> 0
    }
}

private fun biliPenalty(reading: PlaylistImportReading, videoTitle: String): Int {
    val wanted = normalizeImportText("${reading.title} ${reading.artist}")
    val wantedVersions = importWantedVersionMarkers(reading.title, reading.artist)
    val extraVersions = (importVersionMarkers(videoTitle.withoutArtistNames(reading)) - wantedVersions).size
    val noise = biliNoiseMarkers.count { videoTitle.contains(it) && !wanted.contains(it) }
    return (extraVersions * BILI_VERSION_PENALTY + noise * BILI_NOISE_PENALTY).coerceAtMost(BILI_MAX_PENALTY)
}

/**
 * 视频多出来的标记只认归一化标题里那几类明确的词（伴奏、翻唱、现场…）：
 * 「【4K修复版】」这种括号里的版本说明在 B 站太常见，不能当成另一个版本。
 */
private fun hasBiliVersionMismatch(reading: PlaylistImportReading, rawTitle: String, normalizedTitle: String): Boolean {
    val wanted = importWantedVersionMarkers(reading.title, reading.artist)
    val lacksWanted = !importVersionMarkers(rawTitle).containsAll(wanted)
    return lacksWanted || !wanted.containsAll(importVersionMarkers(normalizedTitle.withoutArtistNames(reading)))
}

/** 标题里写着的歌手名先拿掉再找版本标记：「DJ Snake - Lean On」里的 DJ 是人名，不是 DJ 版 */
private fun String.withoutArtistNames(reading: PlaylistImportReading): String {
    return splitImportArtists(reading.artist).filter { it.length >= 2 }.fold(this) { title, artist ->
        title.replace(artist, " ")
    }
}

private fun durationScore(expectedMs: Long, durationSec: Int): Int {
    if (durationSec <= 0) return 0
    val candidateMs = durationSec * 1_000L
    if (expectedMs <= 0L) {
        return when {
            durationSec > 15 * 60 -> -25
            durationSec < 45 -> -15
            durationSec in 60..480 -> 8
            else -> 0
        }
    }
    val deltaMs = abs(expectedMs - candidateMs)
    return when {
        deltaMs <= 8_000L -> 18
        deltaMs <= 20_000L -> 12
        deltaMs <= 45_000L -> 5
        candidateMs > expectedMs * 2 -> -18
        else -> 0
    }
}

private fun playCountScore(play: Long?): Int = when {
    play == null -> 0
    play >= 1_000_000L -> 4
    play >= 100_000L -> 2
    else -> 0
}
