package moe.ouom.neriplayer.kmp.mod

import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.core.player.metadata.changedByMods
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.kmp.lyrics.LyricLine
import moe.ouom.neriplayer.kmp.lyrics.LyricWord
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.lyrics.parser.isUntranslatedPlaceholderText
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.store.ModAnswerer

/** 模组改写显示出来的歌词。存下来的、编辑器里的和分析情绪用的都还是原来的 */
internal class ModLyricEdits(private val manager: ModManager, private val audio: ModAudio, private val songs: SongBridge) {
    private class Answer(val key: String, val original: Lyrics, val mods: List<ModAnswerer>, val changed: Lyrics)

    /** 界面和局域网房间会先后问同一首，模组可能要联网，不问第二遍 */
    @Volatile
    private var last: Answer? = null

    suspend fun changed(song: Song, lyrics: Lyrics): Lyrics {
        if (!audio.changesLyrics) return lyrics
        val mods = manager.answering(ModHook.LoadLyrics)
        last?.takeIf { it.key == song.key && it.mods == mods && it.original == lyrics }?.let { return it.changed }
        val item = songs.item(song)
        val lines = lyrics.entries { it.text to null }
        val translations = lyrics.entries { line -> line.translation?.let { it to null } }
        val readings = lyrics.entries(borrowsTime = true) { line -> line.romanized?.let { it to null } }
        val newLines = lines.changedByMods(audio, item, ModLyricKind.Original)
        val newTranslations = translations.changedByMods(audio, item, ModLyricKind.Translation)
        val changedReadings = readings.changedByMods(audio, item, ModLyricKind.Romanization)
        // 只改了文字的音译，时间还是借来的
        val newReadings = if (changedReadings.keepsTimesOf(readings)) readings.zip(changedReadings) { line, changed -> line.copy(text = changed.text) } else changedReadings
        val sameLines = newLines.keepsTimesOf(lines)
        // 都只改了文字时留在原来那一行：几行同时唱时，按时间重新找会放错
        fun paired(given: List<LyricEntry>, answer: List<LyricEntry>, part: (LyricLine) -> String?): Map<Int, String> =
            if (sameLines && answer.keepsTimesOf(given)) lyrics.replaced(answer, part) else LyricsAssembler.pairedByTime(answer, newLines)
        val changed = if (newLines === lines && newTranslations === translations && newReadings == readings) lyrics
        else LyricsAssembler.assemble(
            newLines, paired(translations, newTranslations) { it.translation }, paired(readings, newReadings) { it.romanized }
        ).copy(source = lyrics.source, offsetMs = lyrics.offsetMs, isSynced = lyrics.isSynced || newLines.hasNewTimes(lines), isEdited = lyrics.isEdited)
        last = Answer(song.key, lyrics, mods, changed)
        return changed
    }
}

/** 模组没有增减行，也没有改时间。它拿到的时间只写到 10 毫秒 */
private fun List<LyricEntry>.keepsTimesOf(given: List<LyricEntry>): Boolean = map { it.startTimeMs / 10 } == given.map { it.startTimeMs / 10 }

/** 模组给没有时间的歌词配了时间：写了逐字时间、用了原来没有的时间，或者把一行挪到了别的行的时间。只改文字和删行都不算 */
private fun List<LyricEntry>.hasNewTimes(given: List<LyricEntry>): Boolean {
    val left = given.mapTo(mutableListOf()) { it.startTimeMs / 10 }
    return any { it.words != null || !left.remove(it.startTimeMs / 10) }
}

/** 有 [part] 的那几行依次换成 [changed] 里的，键是行号 */
private fun Lyrics.replaced(changed: List<LyricEntry>, part: (LyricLine) -> String?): Map<Int, String> =
    lines.indices.filter { part(lines[it]) != null }.zip(changed) { line, new -> line to new.text }.filterNot { isUntranslatedPlaceholderText(it.second) }.toMap()

/**
 * 换成安卓那边的一行。[content] 给出这一行的文字和译文，给不出的行跳过。逐字时间只属于原文。
 *
 * [borrowsTime] 用在音译上：它们已经跟着某一行了，重新配对时不能挪到还没唱完的上一行
 */
internal fun Lyrics.entries(borrowsTime: Boolean = false, content: (LyricLine) -> Pair<String, String?>?): List<LyricEntry> = lines.mapNotNull { line ->
    val (text, translation) = content(line) ?: return@mapNotNull null
    val words = if (text == line.text) line.words.map(LyricWord::timing).ifEmpty { null } else null
    LyricEntry(text, line.startMs, line.endMs, words, translation, borrowsTime)
}

private fun LyricWord.timing() = WordTiming(startMs, endMs, text.length)
