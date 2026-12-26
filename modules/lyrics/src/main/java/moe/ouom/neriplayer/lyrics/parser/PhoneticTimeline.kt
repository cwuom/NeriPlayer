package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 带着时间标记却没解析出来的内容是别的格式，不能把标记当成音译显示 */
private val TimingMarkRegex = Regex("""(?m)^\s*[\[<(]\d+[:,]\d|-->|^\s*Dialogue:""")
private val LrcTagLineRegex = Regex("""\[[A-Za-z]+:.*]""")

/** 解析音译；网上的罗马音常常只有文字，这时借用 [original] 的时间 */
fun parsePhoneticTimeline(text: String, original: List<LyricEntry>): List<LyricEntry> =
    parsePlaybackLyricTimeline(text).ifEmpty { timePlainPhonetic(text, original) }

/**
 * 只有文字的音译和 [original] 一行配一行，借用原文的时间
 *
 * 带着时间标记的内容和没有原文可以借时返回空列表
 */
fun timePlainPhonetic(text: String, original: List<LyricEntry>): List<LyricEntry> {
    val sung = original.filter { it.text.isNotBlank() }.withoutLyricCredits()
    val lines = untimedLines(text)
    return pairPhoneticLines(sung.map { it.text }, lines).map { (at, line) ->
        LyricEntry(lines[line], sung[at].startTimeMs, sung[at].endTimeMs)
    }
}

private fun untimedLines(text: String): List<String> {
    if (isTtmlLyrics(text) || TimingMarkRegex.containsMatchIn(text)) return emptyList()
    return text.removePrefix("\uFEFF").lines().map(String::trim)
        .filterNot { it.isEmpty() || LrcTagLineRegex.matches(it) }
        .withoutLyricCredits { it }
}
