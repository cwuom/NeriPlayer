package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText

/** 交给订阅了歌词的模组改写；没有订阅者时原样返回，不做任何转换 */
internal suspend fun List<LyricEntry>.changedByMods(
    mods: ModAudioProvider?,
    song: SongItem,
    kind: ModLyricKind
): List<LyricEntry> {
    if (mods == null || !mods.changesLyrics) return this
    val text = toOneFormatText()
    val changed = mods.changeLyrics(song, kind, text)
    return if (changed == null || changed == text) this else parseNeteaseLyricsAuto(changed)
}

/**
 * 没有原文时模组补上的歌词不是 CC 字幕，翻译和默认偏移不能再跟着 CC 走。
 * [cacheGeneration] 是开始读原文时的缓存代次，模组可能很久才回答，那时来源也许已经换过
 */
internal suspend fun List<LyricEntry>.originalChangedByMods(
    mods: ModAudioProvider?,
    song: SongItem,
    cacheGeneration: Long
): List<LyricEntry> {
    val changed = changedByMods(mods, song, ModLyricKind.Original)
    if (isEmpty() && changed.isNotEmpty()) {
        PlayerLyricsProvider.publishBiliOriginalSource(song, cacheGeneration, subtitles = null, lyrics = changed)
    }
    return changed
}

/** 解析器只要看到一行逐字歌词就按逐字格式读，普通时间标签的行会被丢掉，所以整首写成同一种格式 */
private fun List<LyricEntry>.toOneFormatText(): String {
    if (none { !it.words.isNullOrEmpty() }) return toEditableLyricsText()
    return joinToString("\n") { line ->
        if (line.words.isNullOrEmpty()) "[${line.startTimeMs},${(line.endTimeMs - line.startTimeMs).coerceAtLeast(0L)}]${line.text}"
        else listOf(line).toEditableLyricsText()
    }
}
