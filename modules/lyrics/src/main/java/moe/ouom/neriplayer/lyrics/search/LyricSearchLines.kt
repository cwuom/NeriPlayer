package moe.ouom.neriplayer.lyrics.search

import moe.ouom.neriplayer.lyrics.parser.isOnlyLyricCredits
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.withoutLyricCredits

/**
 * 从存下来的歌词里取出能搜的句子，原文和译文各是一份
 *
 * 作词、作曲这些制作信息不算歌词：否则搜一个作曲人的名字，会搜出他写的每一首歌。
 * 纯音乐常常只有制作信息，播放页会照样显示，这里要整份去掉
 */
fun lyricSearchTracks(vararg contents: String?): List<List<String>> =
    contents.filterNot { it.isNullOrBlank() }.flatMap { tracksOf(it.orEmpty()) }.filterNot { it.isOnlyLyricCredits() }

private fun tracksOf(content: String): List<List<String>> {
    val entries = parseNeteaseLyricsAuto(content)
    if (entries.isEmpty()) return listOf(untimedLines(content))
    return listOf(
        entries.map { it.text }.filter { it.isNotBlank() },
        entries.mapNotNull { it.translation }.filter { it.isNotBlank() }
    )
}

/** 没有时间的歌词一行就是一句；方括号和花括号开头的是 LRC 标签和接口带的说明 */
private fun untimedLines(content: String): List<String> =
    content.lines().map { it.trim() }.filter { it.isNotEmpty() && it[0] !in "[{<" }.withoutLyricCredits { it }
