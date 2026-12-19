package moe.ouom.neriplayer.lyrics.parser

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.lyrics.parser/PlainLyrics
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import kotlin.math.abs

/** 没有时间戳的歌词按行数均分整首歌的时长；[hasRealLineTimes] 靠这个规律认出它们 */
fun convertPlainLyricsToEntries(text: String, durationMs: Long): List<LyricEntry> {
    val lines = text.lines().filter { it.isNotBlank() }
    if (lines.isEmpty()) {
        return emptyList()
    }

    val totalMs = durationMs.coerceAtLeast(1L)
    val intervalMs = totalMs / lines.size.coerceAtLeast(1)
    return lines.mapIndexed { index, line ->
        val startMs = index * intervalMs
        val endMs = if (index < lines.lastIndex) {
            (index + 1) * intervalMs
        } else {
            totalMs
        }
        LyricEntry(
            text = line.trim(),
            startTimeMs = startMs,
            endTimeMs = endMs
        )
    }
}

private const val MIN_LINES_TO_JUDGE = 4
private const val MIN_SPREAD_INTERVAL_MS = 500L

/** LRC 的时间戳只到百分之一秒，一个间隔最多差这么多 */
private const val TIMESTAMP_STEP_MS = 10L

/**
 * 行时间是真的，还是按行数均分出来的
 *
 * 均分之后可能又去掉了几行制作信息，所以每个间隔都是最小间隔的整数倍就算均分；真实的歌词不会这样
 */
fun List<LyricEntry>.hasRealLineTimes(): Boolean {
    val gaps = zipWithNext { line, next -> next.startTimeMs - line.startTimeMs }
    return when {
        gaps.all { it == 0L } -> false
        size < MIN_LINES_TO_JUDGE || hasWordTimes() -> true
        else -> !evenlySpread(gaps)
    }
}

private fun List<LyricEntry>.hasWordTimes(): Boolean = any { !it.words.isNullOrEmpty() }

private fun evenlySpread(gaps: List<Long>): Boolean {
    val interval = gaps.min()
    if (interval < MIN_SPREAD_INTERVAL_MS) return false
    return gaps.all { gap ->
        val count = (gap + interval / 2) / interval
        abs(gap - count * interval) <= (count + 1) * TIMESTAMP_STEP_MS
    }
}
