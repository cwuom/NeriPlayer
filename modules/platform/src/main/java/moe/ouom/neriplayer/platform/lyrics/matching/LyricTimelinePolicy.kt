package moe.ouom.neriplayer.platform.lyrics.matching

private const val MIN_LINES_FOR_COLLAPSED_TIMELINE = 3

internal val lrcTimestampRegex = Regex(
    """\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]"""
)

internal fun isUsableTimedLyricTimeline(rawLyric: String): Boolean {
    return matchesTimedLyricTimeline(rawLyric, expectCollapsed = false)
}

fun hasCollapsedTimedLyricTimeline(rawLyric: String): Boolean {
    return matchesTimedLyricTimeline(rawLyric, expectCollapsed = true)
}

fun extractPlainLyricsFromCollapsedTimedLyrics(rawLyric: String): String? {
    if (!hasCollapsedTimedLyricTimeline(rawLyric)) {
        return null
    }
    return rawLyric.lineSequence()
        .map { lrcTimestampRegex.replace(it, "").trim() }
        .filter { it.isNotBlank() }
        .joinToString("\n")
        .takeIf { it.isNotBlank() }
}

fun hasLrcTimestamp(rawLyric: String): Boolean {
    return lrcTimestampRegex.containsMatchIn(rawLyric)
}

private fun matchesTimedLyricTimeline(rawLyric: String, expectCollapsed: Boolean): Boolean {
    if (':' !in rawLyric) return false
    var firstTime: Long? = null
    var lineCount = 0
    for (line in rawLyric.lineSequence()) {
        val first = lrcTimestampRegex.find(line) ?: continue
        if (lrcTimestampRegex.replace(line, "").isBlank()) continue

        // 两个不同的有效时间就能排除时间轴坍缩，多时间戳的同一行只计一次
        var match: MatchResult? = first
        var hasValidTime = false
        while (match != null) {
            val time = parseLrcTimestampMs(match)
            if (time != null) {
                if (firstTime != null && time != firstTime) return !expectCollapsed
                firstTime = time
                hasValidTime = true
            }
            match = match.next()
        }
        if (hasValidTime) lineCount++
    }
    if (lineCount == 0) return false
    val collapsed = lineCount >= MIN_LINES_FOR_COLLAPSED_TIMELINE
    return collapsed == expectCollapsed
}

/** [allowSecondsOverflow] 与播放解析器一致，把 `[01:99.9]` 这类秒数超过 59 的时间戳计入总时长 */
internal fun parseLrcTimestampMs(match: MatchResult, allowSecondsOverflow: Boolean = false): Long? {
    val minutes = match.groupValues[1].toLongOrNull() ?: return null
    val seconds = match.groupValues[2].toLongOrNull() ?: return null
    if (!allowSecondsOverflow && seconds !in 0L..59L) return null
    val fraction = match.groupValues[3]
    val milliseconds = when (fraction.length) {
        0 -> 0L
        1 -> fraction.toLongOrNull()?.times(100L)
        2 -> fraction.toLongOrNull()?.times(10L)
        else -> fraction.toLongOrNull()
    } ?: return null
    return (minutes * 60_000L) + (seconds * 1_000L) + milliseconds
}
