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
 */

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.core.parser.AutoParser

private val NeteaseYrcLineRegex = Regex("""\[\d{1,19},\s*\d{1,19}]\(\d{1,19},""")
private val TtmlTagRegex = Regex("""<\s*tt(?:\s|>)""", RegexOption.IGNORE_CASE)
private val TtmlLayoutWhitespaceRegex = Regex("""[\r\n]\s*""")
private val EnhancedLrcLineTimestampRegex = Regex(
    """\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?]"""
)
private val EnhancedLrcWordTimestampRegex = Regex(
    """<(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?>"""
)
private val LrcCreditLineRegex = Regex(
    """^(?:作词|作曲|编曲|填词|演唱|歌手|混音|母带|制作|监制|录音|和声|配唱|吉他(?:solo)?|贝斯|鼓|键盘|弦乐|vo(?:/mix)?|mix|tune|inst|guitar|bass|drums?|vocal|lyrics|music|arrangement|produced)\s*[:：]""",
    RegexOption.IGNORE_CASE
)

/** 应用自己导出的 LRC 第一行这样开头，后面写着已经从所有时间里减掉的歌词偏移，单位毫秒 */
internal const val EXPORTED_LRC_SHIFT_TAG = "[nerishift:"

private data class LrcTimelineEntry(
    val startTimeMs: Long,
    val text: String,
    val words: List<EnhancedLrcWord>? = null,
    val explicitEndTimeMs: Long? = null,
    val sourceLineIndex: Int = 0,
    val timestampIndex: Int = 0
)

private data class EnhancedLrcWord(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long?
)

fun isNeteaseYrc(content: String): Boolean = content.contains(NeteaseYrcLineRegex)

fun isTtmlLyrics(content: String): Boolean = TtmlTagRegex.containsMatchIn(content)

fun parseNeteaseLyricsAuto(content: String): List<LyricEntry> {
    return when {
        isTtmlLyrics(content) -> parseTtmlLyrics(content)
        isNeteaseYrc(content) -> runCatching { parseNeteaseYrc(content) }.getOrDefault(emptyList())
        else -> parseNeteaseLrc(content)
    }
}

fun parseTtmlLyrics(content: String): List<LyricEntry> {
    return runCatching {
        AutoParser().parse(content).lines
            .mapNotNull(::toLyricEntry)
            .filter { it.text.isNotBlank() }
            .sortedBy { it.startTimeMs }
            .withoutLyricCredits()
    }.getOrDefault(emptyList())
}

private fun toLyricEntry(line: ISyncedLine): LyricEntry? {
    val startMs = line.start.toLong()
    val endMs = line.end.toLong().coerceAtLeast(startMs)
    return when (line) {
        is KaraokeLine -> {
            val syllables = line.syllables
                .map { syllable -> syllable to syllable.content.withoutTtmlLayoutWhitespace() }
                .filter { (_, content) -> content.isNotBlank() }
            val text = syllables.joinToString(separator = "") { (_, content) -> content }
            LyricEntry(
                text = text,
                startTimeMs = startMs,
                endTimeMs = endMs,
                words = syllables.map { (syllable, content) ->
                    WordTiming(
                        startTimeMs = syllable.start.toLong(),
                        endTimeMs = syllable.end.toLong().coerceAtLeast(syllable.start.toLong()),
                        charCount = content.length
                    )
                }.takeIf { it.isNotEmpty() },
                translation = line.translation
                    ?.withoutTtmlLayoutWhitespace()
                    ?.takeIf { it.isNotBlank() }
            )
        }
        is SyncedLine -> LyricEntry(
            text = line.content.withoutTtmlLayoutWhitespace(),
            startTimeMs = startMs,
            endTimeMs = endMs,
            translation = line.translation
                ?.withoutTtmlLayoutWhitespace()
                ?.takeIf { it.isNotBlank() }
        )
        else -> null
    }
}

private fun String.withoutTtmlLayoutWhitespace(): String {
    return replace(TtmlLayoutWhitespaceRegex, "")
}

/**
 * 根据当前时间计算该行的高亮进度 (0f..1f) , 基于字符数进行精确计算
 */
fun calculateLineProgress(line: LyricEntry, currentTimeMs: Long): Float {
    val start = line.startTimeMs
    val end = line.endTimeMs

    if (currentTimeMs <= start) return 0f
    if (currentTimeMs >= end) return 1f

    val words = line.words
    val totalChars = line.text.length
    if (words.isNullOrEmpty() || totalChars == 0) {
        val lineDur = (end - start).coerceAtLeast(1)
        return ((currentTimeMs - start).toFloat() / lineDur).coerceIn(0f, 1f)
    }

    var completedChars = 0
    for (word in words) {
        val ws = word.startTimeMs
        val we = word.endTimeMs

        if (currentTimeMs < ws) {
            return completedChars.toFloat() / totalChars
        }

        if (currentTimeMs < we) {
            val wordDur = (we - ws).coerceAtLeast(1)
            val timeInWord = currentTimeMs - ws
            val partialProgress = timeInWord.toFloat() / wordDur
            val partialChars = partialProgress * word.charCount
            return ((completedChars + partialChars) / totalChars).coerceIn(0f, 1f)
        }

        completedChars += word.charCount
    }

    return 1f
}
/** 找到当前时间所在的行索引 */
fun findCurrentLineIndex(lines: List<LyricEntry>, currentTimeMs: Long): Int {
    if (lines.isEmpty()) return -1
    var low = 0
    var high = lines.lastIndex
    var result = 0
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].startTimeMs <= currentTimeMs) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}

private val YrcHeaderPattern = Regex("""\[(\d{1,19}),\s*(\d{1,19})]""")
private val YrcWordPattern = Regex("""\((\d{1,19}),\s*(\d{1,19}),\s*[-\d]{1,20}\)""")

fun parseNeteaseYrc(yrc: String): List<LyricEntry> {
    val out = mutableListOf<LyricEntry>()
    for (raw in yrc.lineSequence()) {
        val line = raw.trim()
        if (!line.startsWith("[")) continue
        val header = YrcHeaderPattern.find(line) ?: continue
        val start = header.groupValues[1].toLongOrNull() ?: continue
        val duration = header.groupValues[2].toLongOrNull() ?: continue
        val end = start.saturatingAdd(duration)
        val textStart = header.range.last + 1
        var marker = YrcWordPattern.find(line, textStart)
        if (marker == null) {
            out.add(LyricEntry(line.substring(textStart).trim(), start, end))
            continue
        }

        // 下一枚时间标记才是正文边界，普通括号保留在歌词里，不用存下整行的匹配结果
        val words = mutableListOf<WordTiming>()
        val text = StringBuilder()
        while (marker != null) {
            val wordStart = marker.groupValues[1].toLongOrNull()
            val wordDuration = marker.groupValues[2].toLongOrNull()
            val from = marker.range.last + 1
            marker = YrcWordPattern.find(line, from)
            if (wordStart != null && wordDuration != null) {
                val to = marker?.range?.first ?: line.length
                text.append(line, from, to)
                words.add(WordTiming(wordStart, wordStart.saturatingAdd(wordDuration), charCount = to - from))
            }
        }
        out.add(LyricEntry(text.toString(), start, end, words))
    }
    return out.sortedBy { it.startTimeMs }.withoutLyricCredits()
}

private fun Long.saturatingAdd(other: Long): Long {
    return if (other > 0L && this > Long.MAX_VALUE - other) {
        Long.MAX_VALUE
    } else {
        this + other
    }
}

private fun parseEnhancedLrcWords(
    content: String,
    startTimeMs: Long,
    keepWhitespacePrefix: Boolean = false
): List<EnhancedLrcWord>? {
    val wordTimestamps = EnhancedLrcWordTimestampRegex.findAll(content).toList()
    if (wordTimestamps.isEmpty()) {
        return null
    }

    val words = buildList {
        val prefix = content.substring(0, wordTimestamps.first().range.first)
        if (prefix.isNotEmpty() && (keepWhitespacePrefix || prefix.any { !it.isWhitespace() })) {
            add(
                EnhancedLrcWord(
                    text = prefix,
                    startTimeMs = startTimeMs,
                    endTimeMs = parseLrcTimestampMs(wordTimestamps.first())
                )
            )
        }
        wordTimestamps.forEachIndexed { index, timestamp ->
            val textStart = timestamp.range.last + 1
            val textEnd = wordTimestamps.getOrNull(index + 1)?.range?.first ?: content.length
            val text = content.substring(textStart, textEnd)
            if (text.isNotEmpty()) {
                add(
                    EnhancedLrcWord(
                        text = text,
                        startTimeMs = parseLrcTimestampMs(timestamp) ?: return@forEachIndexed,
                        endTimeMs = wordTimestamps.getOrNull(index + 1)
                            ?.let(::parseLrcTimestampMs)
                    )
                )
            }
        }
    }
    return words.takeIf { it.isNotEmpty() }
}

/**
 * 增强行正文按 inline 行时间戳([mm:ss.xx])切段, 每段再用 <> 词时间戳解析。
 * 混合格式里 inline 标记只表示分句, 不能留在歌词文本里。
 */
private fun parseEnhancedLrcWordsWithInlineTimestamps(
    line: String,
    contentStartIndex: Int,
    contentStartTimeMs: Long,
    inlineTimestamps: List<MatchResult>
): List<EnhancedLrcWord> {
    val words = mutableListOf<EnhancedLrcWord>()
    var segmentStartIndex = contentStartIndex
    var segmentStartTimeMs = contentStartTimeMs
    inlineTimestamps.forEach { timestamp ->
        val segmentEndTimeMs = parseLrcTimestampMs(timestamp)
        words += parseEnhancedLrcSegment(
            text = line.substring(segmentStartIndex, timestamp.range.first),
            startTimeMs = segmentStartTimeMs,
            endTimeMs = segmentEndTimeMs,
            isLineStart = segmentStartIndex == contentStartIndex
        )
        segmentStartIndex = timestamp.range.last + 1
        segmentStartTimeMs = segmentEndTimeMs ?: segmentStartTimeMs
    }
    words += parseEnhancedLrcSegment(
        text = line.substring(segmentStartIndex),
        startTimeMs = segmentStartTimeMs,
        endTimeMs = null,
        isLineStart = segmentStartIndex == contentStartIndex
    )
    return words
}

private fun parseEnhancedLrcSegment(
    text: String,
    startTimeMs: Long,
    endTimeMs: Long?,
    isLineStart: Boolean
): List<EnhancedLrcWord> {
    if (text.isEmpty()) return emptyList()
    // 只有行首缩进可以丢; 段内的空白前缀是被 [mm:ss] 隔开的真实词间分隔
    val parsed = parseEnhancedLrcWords(text, startTimeMs, keepWhitespacePrefix = !isLineStart)
    if (parsed == null) {
        // 有 <> 词时间戳却没有正文的分段只是标记, 不能把标记本身当歌词显示
        if (EnhancedLrcWordTimestampRegex.containsMatchIn(text)) return emptyList()
        return listOf(
            EnhancedLrcWord(text = text, startTimeMs = startTimeMs, endTimeMs = endTimeMs)
        )
    }
    val last = parsed.last()
    if (last.endTimeMs != null || endTimeMs == null) return parsed
    // 段尾没有后续 <> 时用段边界收口, 不要退回到下一行的时间
    return parsed.dropLast(1) + last.copy(endTimeMs = endTimeMs)
}

private fun parseLrcTimestampMs(timestamp: MatchResult): Long? {
    val minutes = timestamp.groupValues[1].toLongOrNull() ?: return null
    val seconds = timestamp.groupValues[2].toLongOrNull() ?: return null
    val fraction = timestamp.groupValues[3]
    val milliseconds = when (fraction.length) {
        0 -> 0L
        1 -> fraction.toLongOrNull()?.times(100L)
        2 -> fraction.toLongOrNull()?.times(10L)
        else -> fraction.toLongOrNull()
    } ?: return null
    return minutes * 60_000L + seconds * 1_000L + milliseconds
}

private fun parseLrcTimelineEntries(
    rawLine: String,
    sourceLineIndex: Int
): List<LrcTimelineEntry> {
    val line = rawLine.trim()
    val timestamps = EnhancedLrcLineTimestampRegex.findAll(line).toList()
    if (timestamps.isEmpty() || timestamps.first().range.first != 0) {
        return emptyList()
    }

    var leadingTimestampCount = 1
    var nextExpectedStart = timestamps.first().range.last + 1
    while (
        leadingTimestampCount < timestamps.size &&
        timestamps[leadingTimestampCount].range.first == nextExpectedStart
    ) {
        nextExpectedStart = timestamps[leadingTimestampCount].range.last + 1
        leadingTimestampCount++
    }

    val leadingTimestamps = timestamps.take(leadingTimestampCount)
    val firstStartTimeMs = parseLrcTimestampMs(leadingTimestamps.first()) ?: return emptyList()
    val content = line.substring(nextExpectedStart)
    val enhancedWords = parseEnhancedLrcWords(content, firstStartTimeMs)
    if (enhancedWords != null) {
        // 增强行里也可能夹着 inline 行时间戳; 先按 inline 标记把正文切开再逐段解析,
        // 否则标记本身会被当成歌词正文显示出来, 词时间也会算错
        val words = parseEnhancedLrcWordsWithInlineTimestamps(
            line = line,
            contentStartIndex = nextExpectedStart,
            contentStartTimeMs = firstStartTimeMs,
            inlineTimestamps = timestamps.drop(leadingTimestampCount)
        )
        val text = words.joinToString(separator = "") { it.text }
        return leadingTimestamps.mapIndexedNotNull { timestampIndex, timestamp ->
            val startTimeMs = parseLrcTimestampMs(timestamp) ?: return@mapIndexedNotNull null
            val shiftMs = startTimeMs - firstStartTimeMs
            LrcTimelineEntry(
                startTimeMs = startTimeMs,
                text = text,
                words = words.map { word ->
                    word.copy(
                        startTimeMs = (word.startTimeMs + shiftMs).coerceAtLeast(0L),
                        endTimeMs = word.endTimeMs?.let { (it + shiftMs).coerceAtLeast(0L) }
                    )
                },
                sourceLineIndex = sourceLineIndex,
                timestampIndex = timestampIndex
            )
        }
    }

    val primaryTimestampIndex = leadingTimestampCount - 1
    val primaryTimestamp = timestamps[primaryTimestampIndex]
    val primaryStartTimeMs = parseLrcTimestampMs(primaryTimestamp) ?: return emptyList()
    val inlineTimestamps = timestamps.drop(leadingTimestampCount)
    val fragments = buildList {
        val firstTextEnd = inlineTimestamps.firstOrNull()?.range?.first ?: line.length
        add(
            EnhancedLrcWord(
                text = line.substring(primaryTimestamp.range.last + 1, firstTextEnd),
                startTimeMs = primaryStartTimeMs,
                endTimeMs = inlineTimestamps.firstOrNull()?.let(::parseLrcTimestampMs)
            )
        )
        inlineTimestamps.forEachIndexed { index, timestamp ->
            val textStart = timestamp.range.last + 1
            val textEnd = inlineTimestamps.getOrNull(index + 1)?.range?.first ?: line.length
            add(
                EnhancedLrcWord(
                    text = line.substring(textStart, textEnd),
                    startTimeMs = parseLrcTimestampMs(timestamp) ?: return@forEachIndexed,
                    endTimeMs = inlineTimestamps.getOrNull(index + 1)
                        ?.let(::parseLrcTimestampMs)
                )
            )
        }
    }
    val visibleFragments = fragments.filterIndexed { index, fragment ->
        fragment.text.isNotEmpty() &&
            (index != 0 || fragment.text.any { !it.isWhitespace() })
    }

    if (visibleFragments.size >= 2) {
        return listOf(
            LrcTimelineEntry(
                startTimeMs = primaryStartTimeMs,
                text = visibleFragments.joinToString(separator = "") { it.text },
                words = visibleFragments,
                sourceLineIndex = sourceLineIndex,
                timestampIndex = primaryTimestampIndex
            )
        )
    }

    val text = visibleFragments.singleOrNull()?.text?.trim().orEmpty()
    val explicitEndTimeMs = visibleFragments.singleOrNull()?.endTimeMs
    return timestamps.take(leadingTimestampCount).mapIndexedNotNull { timestampIndex, timestamp ->
        val startTimeMs = parseLrcTimestampMs(timestamp) ?: return@mapIndexedNotNull null
        LrcTimelineEntry(
            startTimeMs = startTimeMs,
            text = text,
            explicitEndTimeMs = explicitEndTimeMs.takeIf { leadingTimestampCount == 1 },
            sourceLineIndex = sourceLineIndex,
            timestampIndex = timestampIndex
        )
    }
}

private fun foldAdjacentLrcTranslations(
    entries: List<LyricEntry>
): List<LyricEntry> {
    val foldedEntries = mutableListOf<LyricEntry>()
    var index = 0
    while (index < entries.size) {
        val entry = entries[index]
        val followingEntry = entries.getOrNull(index + 1)
        val followingText = followingEntry?.text.orEmpty()
        val isAdjacentTranslation =
            !entry.words.isNullOrEmpty() &&
                followingEntry?.words.isNullOrEmpty() &&
                followingEntry?.startTimeMs == entry.startTimeMs &&
                followingText.isNotBlank() &&
                !LrcCreditLineRegex.containsMatchIn(followingText) &&
                !isLyricCreditMetadataLine(followingText)
        if (isAdjacentTranslation) {
            foldedEntries += entry.copy(translation = followingText)
            index += 2
        } else {
            foldedEntries += entry
            index++
        }
    }
    return foldedEntries
}

/** 应用导出的 LRC 里，所有时间已经减掉了多少毫秒；不是应用导出的为 0 */
fun exportedLrcShiftMs(lrc: String): Long =
    lrc.substringAfter(EXPORTED_LRC_SHIFT_TAG, "").substringBefore(']').toLongOrNull() ?: 0L

/**
 * 导出的文件按音频的时间写，别的播放器才能直接用。读回来时要加回减掉的那一段，
 * 不然播放时又提前一次，旁边的译文文件也对不上。
 * 播放时不会再提前的地方，要自己按 [exportedLrcShiftMs] 减回去
 */
private fun List<LyricEntry>.withoutExportedShift(lrc: String): List<LyricEntry> {
    val shiftMs = exportedLrcShiftMs(lrc)
    if (shiftMs == 0L) return this
    fun restore(timeMs: Long) = timeMs.saturatingAdd(shiftMs).coerceAtLeast(0L)
    return map { entry ->
        entry.copy(
            startTimeMs = restore(entry.startTimeMs),
            endTimeMs = restore(entry.endTimeMs),
            words = entry.words?.map { it.copy(startTimeMs = restore(it.startTimeMs), endTimeMs = restore(it.endTimeMs)) }
        )
    }
}

fun parseNeteaseLrc(lrc: String): List<LyricEntry> {
//    NPLogger.d("parseLyc-N", lrc)
    val normalizedLrc = normalizeLegacyLrcTimestamps(lrc)
    val timeline = mutableListOf<LrcTimelineEntry>()

    normalizedLrc.lineSequence().forEachIndexed { sourceLineIndex, raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEachIndexed
        if (line.startsWith("{") || line.startsWith("}")) return@forEachIndexed // 过滤 JSON 段

        timeline += parseLrcTimelineEntries(
            rawLine = line,
            sourceLineIndex = sourceLineIndex
        )
    }

    timeline.sortWith(
        compareBy<LrcTimelineEntry> { it.startTimeMs }
            .thenBy { it.sourceLineIndex }
            .thenBy { it.timestampIndex }
    )
    val suffixContainsOnlyCredits = BooleanArray(timeline.size + 1)
    suffixContainsOnlyCredits[timeline.size] = true
    for (index in timeline.lastIndex downTo 0) {
        val text = timeline[index].text
        suffixContainsOnlyCredits[index] = text.isNotBlank() &&
            LrcCreditLineRegex.containsMatchIn(text) &&
            suffixContainsOnlyCredits[index + 1]
    }
    var seenNonBlankLine = false
    var terminalMarkerIndex: Int? = null
    for (index in timeline.indices) {
        val entry = timeline[index]
        if (entry.text.isBlank() && seenNonBlankLine && suffixContainsOnlyCredits[index + 1]) {
            terminalMarkerIndex = index
            break
        }
        if (entry.text.isNotBlank()) {
            seenNonBlankLine = true
        }
    }
    val effectiveTimeline = terminalMarkerIndex?.let { markerIndex ->
        timeline.take(markerIndex + 1)
    } ?: timeline
    val out = mutableListOf<LyricEntry>()
    var nextTimestampMs: Long? = null
    var nextDistinctTimestampMs: Long? = null
    for (index in effectiveTimeline.lastIndex downTo 0) {
        val entry = effectiveTimeline[index]
        if (nextTimestampMs != null && nextTimestampMs > entry.startTimeMs) {
            nextDistinctTimestampMs = nextTimestampMs
        }
        if (entry.text.isNotBlank()) {
            val words = entry.words?.let { sourceWords ->
                sourceWords.mapIndexed { wordIndex, word ->
                    val fallbackEndTimeMs = sourceWords.getOrNull(wordIndex + 1)?.startTimeMs
                        ?: nextDistinctTimestampMs
                        ?: entry.startTimeMs.saturatingAdd(5_000L)
                    WordTiming(
                        startTimeMs = word.startTimeMs,
                        endTimeMs = (word.endTimeMs ?: fallbackEndTimeMs)
                            .coerceAtLeast(word.startTimeMs),
                        charCount = word.text.length
                    )
                }
            }
            val endTimeMs = words?.maxOfOrNull { it.endTimeMs }
                ?: entry.explicitEndTimeMs
                ?: nextTimestampMs
                ?: entry.startTimeMs.saturatingAdd(5_000L)
            out.add(
                LyricEntry(
                    text = entry.text,
                    startTimeMs = entry.startTimeMs,
                    endTimeMs = endTimeMs.coerceAtLeast(entry.startTimeMs),
                    words = words
                )
            )
        }
        nextTimestampMs = entry.startTimeMs
    }
    out.reverse()
    return foldAdjacentLrcTranslations(out).withoutLyricCredits().withoutExportedShift(lrc)
}
