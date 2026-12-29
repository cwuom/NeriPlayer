package moe.ouom.neriplayer.platform.recognition.netease

import kotlin.math.abs
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAudioMatch
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack

/** 录音里从 [offsetMs] 开始的一段认出了哪些歌 */
internal class WindowMatches(val offsetMs: Long, val matches: List<NeteaseAudioMatch>)

/*
 * 下面的分值来自 17 首歌的实测：安静环境、加了混响和噪声、以及倒放（曲库里不可能有）三种情况。
 * 倒放的歌偶尔也会蒙中一首，但两半都对不上；认对的歌几乎总有至少一半能对上。
 */
private const val BASE_SCORE = 60

/** 这一半也听出了这首歌，并且落在同一个位置 */
private const val SAME_POSITION_BONUS = 15

/** 听出了这首歌但位置不同，多半是副歌重复，只算半个旁证 */
private const val OTHER_POSITION_BONUS = 5
private const val POSITION_TOLERANCE_MS = 800L

/** 同一首歌的几个版本一起出现，说明不是碰巧撞上某一首 */
private const val SIBLING_BONUS = 6

/** 伴奏、翻唱常和原曲用同一份伴奏，指纹分不开，听的人多的那个更可能是要找的 */
private const val POPULARITY_BONUS = 4
private const val RANK_PENALTY = 1
private const val MAX_SCORE = 98

internal fun rankNeteaseMatches(
    matches: List<NeteaseAudioMatch>,
    halves: List<WindowMatches>
): List<RecognizedTrack> {
    val titles = matches.groupingBy { importTitleCore(it.song.name) }.eachCount()
    return matches.mapIndexed { rank, match ->
        val siblings = titles.getValue(importTitleCore(match.song.name)) - 1
        val score = BASE_SCORE +
            halves.sumOf { it.supportFor(match) } +
            (if (siblings > 0) SIBLING_BONUS else 0) +
            match.popularity * POPULARITY_BONUS / 100 -
            rank * RANK_PENALTY
        match.toTrack(score.coerceIn(0, MAX_SCORE))
    }.sortedByDescending(RecognizedTrack::confidence)
}

private fun WindowMatches.supportFor(match: NeteaseAudioMatch): Int {
    val again = matches.firstOrNull { it.song.id == match.song.id } ?: return 0
    val expected = match.startTimeMs?.plus(offsetMs) ?: return OTHER_POSITION_BONUS
    val actual = again.startTimeMs ?: return OTHER_POSITION_BONUS
    return if (abs(actual - expected) <= POSITION_TOLERANCE_MS) SAME_POSITION_BONUS else OTHER_POSITION_BONUS
}

private fun NeteaseAudioMatch.toTrack(confidence: Int) = RecognizedTrack(
    title = song.name,
    artist = song.artist,
    album = song.album,
    durationMs = song.durationMs,
    coverUrl = song.coverUrl,
    confidence = confidence,
    neteaseSong = song
)
