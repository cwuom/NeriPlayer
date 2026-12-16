package moe.ouom.neriplayer.platform.playlistimport.text

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading

/** 一行文本拆开后的中间结果，歌名歌手的先后要等看完全部行才能定 */
internal data class PlainPlaylistLine(
    val parts: List<String>,
    val kind: Kind,
    val durationMs: Long = 0L,
    /** 整行本身也可能就是歌名（「Stand by Me」「晴天-现场版」）时的备选读法 */
    val wholeLine: String? = null,
    val raw: String = ""
) {
    enum class Kind {
        /** parts 已经是 歌名、歌手、专辑 的顺序 */
        ORDERED,

        /**
         * 用制表符或宽空格分开的几列。各家导出都是 歌名、歌手、专辑 的顺序，默认照这个读；
         * 但它终究没有表头，用户明确选了「歌手在前」就听用户的
         */
        COLUMNS,

        /** 用分隔符拆开的两段以上，先后未知 */
        SPLIT,

        /** 整行当歌名 */
        TITLE_ONLY
    }
}

private val punctuatedMarkerRegex = Regex(
    """^\s*(?:[-*•·●▪◦►▶➤]+\s+|[(（\[【]\s*\d{1,4}\s*[)）\]】]\s*|\d{1,4}\s*[.、)）]\s*(?!\d))"""
)
private val bareNumberMarkerRegex = Regex("""^\s*(\d{1,4})\s+(?=\S)""")
private val trailingDurationRegex = Regex(
    """(?:\s+|\s*[\[(（【])(\d{1,3}):([0-5]\d)(?::([0-5]\d))?[\])）】]?\s*$"""
)
private val audioExtensionRegex = Regex(
    """\.(?:mp3|flac|wav|m4a|ogg|ape|aac|wma|opus|dsf|dff|alac|aiff?)$""",
    RegexOption.IGNORE_CASE
)
private const val MAX_PLAIN_WHITESPACE_RUN = 2
private val sharePlatformNames = setOf("网易云音乐", "QQ音乐", "酷狗音乐", "酷我音乐", "汽水音乐", "哔哩哔哩")
private val shareSuffixLeads = listOf("分享自", "来自")
private val labelledLineRegex = Regex(
    """^(?:歌名|歌曲名?|曲名|标题|title|song|track)\s*[:：]\s*(.+?)\s*[,，;；\s]\s*""" +
        """(?:歌手|艺人|艺术家|演唱者?|artist|singer)\s*[:：]\s*(.+)$""",
    RegexOption.IGNORE_CASE
)
private val bookTitleRegex = Regex("""《([^《》]+)》""")
private val wideGapRegex = Regex("""\t+| {2,}""")
private val spacedSeparatorRegex = Regex("""\s+[-–—−~]+\s+|\s*——\s*|\s+[|｜]\s+|\s*｜\s*|\s+·\s+""")
private val bySeparatorRegex = Regex("""\s+by\s+""", RegexOption.IGNORE_CASE)
private val tightDashRegex = Regex("""[-–—]""")
private val cjkRegex = Regex("""[぀-ヿ㐀-鿿가-힯]""")
private val wordCharacterRegex = Regex("""[\p{L}\p{N}]""")
private val edgeSeparatorRegex = Regex("""^[\s\-–—:：,，|｜·]+|[\s\-–—:：,，|｜·]+$""")
private val whitespaceRegex = Regex("""\s+""")
private val quotePairs = listOf('"' to '"', '“' to '”', '「' to '」', '『' to '』', '\'' to '\'')

/**
 * 把三个以上连在一起的空白压短，读法不变：原本算「宽间隔」分隔符的（带制表符，或有两个连着的半角空格）
 * 压成一个制表符或两个空格；原本不算的（比如一串全角空格）压成一个空格，不能凭空多出一个分隔符。
 * 后面那些正则遇到成百上千个连续空格会成平方地回溯，在这里先把它们变短。
 */
private fun squeezeWhitespaceRuns(line: String): String {
    val squeezed = StringBuilder(line.length)
    var index = 0
    while (index < line.length) {
        if (!line[index].isWhitespace()) {
            squeezed.append(line[index++])
            continue
        }
        val start = index
        var hasTab = false
        var hasDoubleSpace = false
        while (index < line.length && line[index].isWhitespace()) {
            hasTab = hasTab || line[index] == '\t'
            hasDoubleSpace = hasDoubleSpace || (line[index] == ' ' && index > start && line[index - 1] == ' ')
            index++
        }
        when {
            index - start <= MAX_PLAIN_WHITESPACE_RUN -> squeezed.append(line, start, index)
            hasTab -> squeezed.append('\t')
            hasDoubleSpace -> squeezed.append("  ")
            else -> squeezed.append(' ')
        }
    }
    return squeezed.toString()
}

/**
 * 去掉行尾的「(来自@网易云音乐)」。先找到 @ 再往两边看，不用正则：
 * 一串可有可无的空白连在一起，遇到中间有几百个空格的行会回溯到卡住。
 */
private fun stripShareSuffix(line: String): String {
    val at = line.lastIndexOf('@')
    if (at < 0) return line
    val platform = line.substring(at + 1).trim().trimEnd(')', '）').trim()
    if (platform !in sharePlatformNames) return line
    var head = line.substring(0, at).trimEnd()
    shareSuffixLeads.firstOrNull { head.endsWith(it) }?.let { head = head.removeSuffix(it).trimEnd() }
    return head.trimEnd('(', '（').trimEnd()
}

/** 「1 歌名」这种不带标点的序号只有在整段连续编号时才当序号去掉，否则会误伤「7 rings」 */
internal fun hasSequentialBareNumbering(lines: List<String>): Boolean {
    if (lines.size < 3) return false
    val numbers = lines.map { bareNumberMarkerRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    val numbered = numbers.count { it != null }
    if (numbered * 5 < lines.size * 4) return false
    val consecutive = numbers.zipWithNext().count { (previous, next) ->
        previous != null && next != null && next == previous + 1
    }
    return consecutive * 5 >= (lines.size - 1) * 4
}

internal fun parsePlainPlaylistLine(
    rawLine: String,
    stripBareNumbers: Boolean = false
): PlainPlaylistLine? {
    var text = stripShareSuffix(squeezeWhitespaceRuns(rawLine))
    text = punctuatedMarkerRegex.replaceFirst(text, "")
    if (stripBareNumbers) text = bareNumberMarkerRegex.replaceFirst(text, "")
    val (withoutDuration, durationMs) = splitTrailingDuration(text)
    text = withoutDuration.trim().replace(audioExtensionRegex, "").trim()
    if (!wordCharacterRegex.containsMatchIn(text)) return null
    val line = splitPlainPlaylistText(text) ?: return null
    return line.copy(durationMs = durationMs, raw = rawLine.trim())
}

private fun splitTrailingDuration(text: String): Pair<String, Long> {
    val match = trailingDurationRegex.find(text) ?: return text to 0L
    val head = text.substring(0, match.range.first)
    if (!wordCharacterRegex.containsMatchIn(head)) return text to 0L
    val (first, second, third) = match.destructured
    val seconds = if (third.isEmpty()) {
        first.toLong() * 60L + second.toLong()
    } else {
        first.toLong() * 3_600L + second.toLong() * 60L + third.toLong()
    }
    return head to seconds * 1_000L
}

private fun splitPlainPlaylistText(text: String): PlainPlaylistLine? {
    labelledLineRegex.find(text)?.let { match ->
        return orderedLine(match.groupValues[1], match.groupValues[2])
    }
    splitBookTitle(text)?.let { return it }
    val wideParts = text.split(wideGapRegex).cleanParts()
    // 「晴天  -  周杰伦」这样两边多敲了空格的，拆出来中间会夹着一个孤零零的破折号
    val wideWords = wideParts.filter(wordCharacterRegex::containsMatchIn)
    if (wideWords.size >= 2) {
        val kind = if (wideWords.size == wideParts.size) PlainPlaylistLine.Kind.COLUMNS else PlainPlaylistLine.Kind.SPLIT
        return PlainPlaylistLine(wideWords, kind)
    }
    val spacedParts = text.split(spacedSeparatorRegex).cleanParts()
    if (spacedParts.size >= 2) return PlainPlaylistLine(spacedParts, PlainPlaylistLine.Kind.SPLIT)
    val byParts = text.split(bySeparatorRegex, limit = 2).cleanParts()
    if (byParts.size == 2) {
        return PlainPlaylistLine(byParts, PlainPlaylistLine.Kind.ORDERED, wholeLine = text.cleanPart())
    }
    splitTightDash(text)?.let { return it }
    val title = text.cleanPart()
    return title.takeIf { it.isNotEmpty() }
        ?.let { PlainPlaylistLine(listOf(it), PlainPlaylistLine.Kind.TITLE_ONLY) }
}

private fun orderedLine(title: String, artist: String): PlainPlaylistLine? {
    val cleanTitle = title.cleanPart()
    if (cleanTitle.isEmpty()) return null
    return PlainPlaylistLine(listOf(cleanTitle, artist.cleanPart()), PlainPlaylistLine.Kind.ORDERED)
}

/** 「《歌名》歌手」与「歌手《歌名》」：书名号里一定是歌名 */
private fun splitBookTitle(text: String): PlainPlaylistLine? {
    val matches = bookTitleRegex.findAll(text).toList()
    if (matches.size != 1) return null
    val match = matches.single()
    val rest = text.removeRange(match.range).replace(edgeSeparatorRegex, "")
    return orderedLine(match.groupValues[1], rest)
}

private fun splitTightDash(text: String): PlainPlaylistLine? {
    if (!cjkRegex.containsMatchIn(text)) return null
    val dashes = tightDashRegex.findAll(text).toList()
    if (dashes.size != 1) return null
    val index = dashes.single().range.first
    val parts = listOf(text.substring(0, index), text.substring(index + 1)).cleanParts()
    if (parts.size != 2) return null
    return PlainPlaylistLine(parts, PlainPlaylistLine.Kind.SPLIT, wholeLine = text.cleanPart())
}

private fun List<String>.cleanParts(): List<String> = map { it.cleanPart() }.filter { it.isNotEmpty() }

private fun String.cleanPart(): String {
    var value = trim().replace(whitespaceRegex, " ")
    for ((open, close) in quotePairs) {
        if (value.length >= 2 && value.first() == open && value.last() == close) {
            value = value.substring(1, value.length - 1).trim()
        }
    }
    return value
}

/**
 * 按最终判定的顺序把中间结果落成条目；[orderCertain] 为 false 时保留对调读法。
 * [orderExplicit] 表示顺序是用户亲手选的，不是从文本里猜的。
 */
internal fun PlainPlaylistLine.toEntry(
    order: PlaylistImportOrder,
    orderCertain: Boolean,
    orderExplicit: Boolean = false
): PlaylistImportEntry {
    val reorderable = kind == PlainPlaylistLine.Kind.SPLIT || (kind == PlainPlaylistLine.Kind.COLUMNS && orderExplicit)
    val artistFirst = reorderable && order == PlaylistImportOrder.ARTIST_FIRST
    val title = if (artistFirst) parts[1] else parts[0]
    val artist = if (artistFirst) parts[0] else parts.getOrElse(1) { "" }
    // 只有两列又没人指定顺序时，同样分不清先后
    val guessedColumns = kind == PlainPlaylistLine.Kind.COLUMNS && parts.size == 2 && !orderExplicit
    val alternatives = buildList {
        if ((kind == PlainPlaylistLine.Kind.SPLIT && !orderCertain) || guessedColumns) {
            add(PlaylistImportReading(title = artist, artist = title))
        }
        wholeLine?.let { add(PlaylistImportReading(it)) }
    }
    return PlaylistImportEntry(
        title = title,
        artist = artist,
        album = parts.drop(2).joinToString(" "),
        durationMs = durationMs,
        alternatives = alternatives,
        raw = raw
    )
}
