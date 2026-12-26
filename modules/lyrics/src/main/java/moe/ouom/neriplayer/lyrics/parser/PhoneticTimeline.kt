package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 逐字时间、时间戳、SRT 和 ASS 的时间、带属性的 XML 标签；(1,2,3,4) 这样的数拍不算 */
private val TimingMarkRegex = Regex(
    """[\[<(](?=[\d\s,]*(?:\d{3}\s*,|,\s*\d{3}))[\d\s,]+[\]>)]|[\[<]\s*\d{1,3}:\d|\d\s*-->|^Dialogue:|<[A-Za-z][^<>]*=\s*["']"""
)

/** 整行都在方括号里的是标签或段落名，比如 [ti:歌名] 和 [Verse 1] */
private val LabelLineRegex = Regex("""\[[^\[\]]*]""")

/** 解析音译；网上的罗马音常常只有文字，这时借用 [original] 的时间 */
fun parsePhoneticTimeline(text: String, original: List<LyricEntry>): List<LyricEntry> =
    parsePlaybackLyricTimeline(text).ifEmpty { timePlainPhonetic(text, original) }

/**
 * 只有文字的音译和 [original] 一行配一行，借用原文的时间
 *
 * 带着时间标记却没解析出来的内容是别的格式，不能把标记当成音译显示；这样的内容和没有原文可以借时返回空列表
 */
fun timePlainPhonetic(text: String, original: List<LyricEntry>): List<LyricEntry> {
    val lines = untimedLines(text)
    if (lines.isEmpty()) return emptyList()
    val sung = original.filter { it.text.isNotBlank() }.withoutLyricCredits().withoutTranslationLines()
    return pairPhoneticLines(sung.map { it.text }, lines).map { (at, line) ->
        LyricEntry(lines[line], sung[at].startTimeMs, sung[at].endTimeMs)
    }
}

private fun untimedLines(text: String): List<String> {
    val lines = text.removePrefix("\uFEFF").lines().map(String::trim)
    if (isTtmlLyrics(text) || lines.any(TimingMarkRegex::containsMatchIn)) return emptyList()
    return lines.filterNot { it.isEmpty() || LabelLineRegex.matches(it) }.withoutLyricCredits { it }
}

/**
 * 双语歌词把原文和译文写成同一时间的两行，音译只跟着原文
 *
 * 大多数时间都有好几行才算双语；对唱偶尔两个人同时唱，那几行都要留着
 */
private fun List<LyricEntry>.withoutTranslationLines(): List<LyricEntry> {
    val groups = groupBy { it.startTimeMs }.values
    if (groups.count { it.size > 1 } * 2 < groups.size) return this
    return groups.map { group -> group.firstOrNull { hasSpelledSounds(it.text) } ?: group.first() }
}
