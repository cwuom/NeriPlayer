package moe.ouom.neriplayer.kmp.lyrics

import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.kmp.netease.NeteaseRawLyrics
import moe.ouom.neriplayer.lyrics.parser.convertPlainLyricsToEntries
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.lyrics.parser.pairPlainPhonetic
import moe.ouom.neriplayer.lyrics.parser.parseEmbeddedPhoneticLyrics
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto

/** 歌词出自哪里；默认提前多少按来源区分 */
@Serializable
enum class LyricSource {
    NETEASE, KUGOU, QQ, LRCLIB, AMLL, SUBTITLE, SERVER, FILE,

    /** 局域网房间的房主传来的 */
    ROOM,

    /** 模组的歌自己带的 */
    MOD
}

@Serializable
data class LyricWord(val text: String, val startMs: Long, val endMs: Long)

@Serializable
data class LyricLine(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    /** 没有逐字时间时为空 */
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null,
    /** 日文、韩文、粤语的拉丁字母读音 */
    val romanized: String? = null
)

@Serializable
data class Lyrics(
    val lines: List<LyricLine> = emptyList(),
    /** false 表示只有文本没有时间，界面不做跟随滚动 */
    val isSynced: Boolean = false,
    val source: LyricSource? = null,
    /** 用户给这首歌单独调的提前量，正数提前 */
    val offsetMs: Long = 0,
    /** 用户改过或自己挑的 */
    val isEdited: Boolean = false
) {
    val hasTranslation: Boolean get() = lines.any { it.translation != null }
    val hasRomanized: Boolean get() = lines.any { it.romanized != null }
    val hasWordTiming: Boolean get() = lines.any { it.words.isNotEmpty() }

    /** 每一行、每个字都早 [ms] 毫秒 */
    internal fun earlier(ms: Long): Lyrics {
        if (ms == 0L) return this
        // 最后一行可能没有结束时间，那时是最大值
        fun moved(time: Long) = if (time == Long.MAX_VALUE) time else (time - ms).coerceAtLeast(0)
        return copy(lines = lines.map { line ->
            line.copy(
                startMs = moved(line.startMs), endMs = moved(line.endMs),
                words = line.words.map { it.copy(startMs = moved(it.startMs), endMs = moved(it.endMs)) }
            )
        })
    }

    companion object {
        val EMPTY = Lyrics()
    }
}

/** 解析与译文配对都用安卓端同一份实现，两端显示的歌词完全一致 */
internal object LyricsAssembler {
    private val timestamp = Regex("""\[\d{1,3}:\d{2}""")

    /** 逐字格式行首是 [开始,时长] */
    private val wordTimes = Regex("""(?m)^\s*\[\d+,\d+]""")

    fun fromNetease(raw: NeteaseRawLyrics): Lyrics {
        val words = raw.wordByWord?.let(::parseNeteaseLyricsAuto).orEmpty()
        val plain = raw.lrc?.let(::parseNeteaseLyricsAuto).orEmpty()
        val translation = raw.wordTranslation?.takeIf { words.isNotEmpty() } ?: raw.translation
        val lyrics = assemble(
            words.ifEmpty { plain }, translation?.let(::parseNeteaseLyricsAuto).orEmpty(), raw.romanized?.let(::parseNeteaseLyricsAuto).orEmpty()
        )
        if (words.isEmpty() || plain.isEmpty()) return lyrics
        val sentences = plain.associate { it.text.withoutSpaces() to it.text.trim() }
        return lyrics.copy(lines = lyrics.lines.map { it.withSpacesFrom(sentences) })
    }

    /** 平台的逐字数据常丢掉词间空格，how to 会变成 howto；用同一句的普通歌词补回来 */
    private fun LyricLine.withSpacesFrom(sentences: Map<String, String>): LyricLine {
        if (words.isEmpty()) return this
        val full = sentences[text.withoutSpaces()] ?: return this
        if (full.count(Char::isWhitespace) <= text.trim().count(Char::isWhitespace)) return this
        var at = 0
        val restored = words.map { word ->
            var left = word.text.count { !it.isWhitespace() }
            val part = buildString {
                while (at < full.length && (left > 0 || full[at].isWhitespace())) {
                    val char = full[at++]
                    if (char.isWhitespace()) append(' ') else { append(char); left-- }
                }
            }
            word.copy(text = part)
        }.filter { it.text.isNotEmpty() }
        return copy(text = restored.joinToString("") { it.text }, words = restored)
    }

    private fun String.withoutSpaces(): String = filterNot(Char::isWhitespace)

    /** 网易云把作词作曲写成一行行 JSON。带时间的歌词由解析器跳过，纯音乐往往只有这几行 */
    private fun String.withoutJsonCredits(): String = lineSequence().filterNot { it.trimStart().startsWith("{\"t\":") }.joinToString("\n")

    /** 译文和音译都可以没有 */
    fun fromText(text: String, durationMs: Long, translation: String? = null, romanized: String? = null): Lyrics {
        val reading = romanized?.takeIf(String::isNotBlank)
        if (timestamp.containsMatchIn(text) || text.contains("<tt") || wordTimes.containsMatchIn(text)) {
            val source = parseNeteaseLyricsAuto(text)
            return assemble(
                source, translation?.takeIf(String::isNotBlank)?.let { translationsOf(it, source, durationMs) }.orEmpty(),
                reading?.let { readingsOf(it, source) } ?: pairedByTime(parseEmbeddedPhoneticLyrics(text), source)
            )
        }
        val lines = convertPlainLyricsToEntries(text.withoutJsonCredits(), durationMs)
        // 原文也没有时间，用行号代替。均分出来的时间不能用，不知道歌有多长时它们全是零
        val numbered = lines.mapIndexed { index, line -> line.copy(startTimeMs = index.toLong(), endTimeMs = index + 1L) }
        val readings = reading?.let { pairPlainPhonetic(it, numbered) }.orEmpty().toMap()
        // 译文也只能一行对一行，行数对不上就不知道是哪一句的
        val translations = translation?.takeIf(String::isNotBlank)?.let { text -> parseNeteaseLyricsAuto(text).ifEmpty { convertPlainLyricsToEntries(text, durationMs) } }?.takeIf { it.size == lines.size }.orEmpty()
        return Lyrics(lines.mapIndexed { index, line -> line.toLine(translations.getOrNull(index)?.text, readings[index]) }, isSynced = false)
    }

    /** 译文没写时间的话只能一行对一行，行数对不上就不知道是哪一句的 */
    private fun translationsOf(text: String, source: List<LyricEntry>, durationMs: Long): Map<Int, String> {
        val timed = parseNeteaseLyricsAuto(text)
        if (timed.isNotEmpty()) return pairedByTime(timed, source)
        return convertPlainLyricsToEntries(text, durationMs).takeIf { it.size == source.size }.orEmpty().withIndex().associate { (index, line) -> index to line.text }
    }

    /** 网上的罗马音常常只有文字，和安卓一样按元音找到原文的那一行 */
    private fun readingsOf(text: String, source: List<LyricEntry>): Map<Int, String> =
        parseNeteaseLyricsAuto(text).takeIf { it.isNotEmpty() }?.let { pairedByTime(it, source) } ?: pairPlainPhonetic(text, source).toMap()

    /** 译文和带着时间的音译按时间找到原文的那一行，键是行号 */
    fun pairedByTime(texts: List<LyricEntry>, source: List<LyricEntry>): Map<Int, String> =
        matchTranslationsToLineIndices(source, texts).mapValues { it.value.text }

    fun assemble(source: List<LyricEntry>, translations: List<LyricEntry>, romanized: List<LyricEntry> = emptyList()): Lyrics =
        assemble(source, pairedByTime(translations, source), pairedByTime(romanized, source))

    /** 译文和音译已经知道各是哪一行的，键是行号 */
    fun assemble(source: List<LyricEntry>, translations: Map<Int, String>, readings: Map<Int, String>): Lyrics {
        if (source.isEmpty()) return Lyrics.EMPTY
        val lines = source.mapIndexed { index, entry -> entry.toLine(translations[index] ?: entry.translation, readings[index]) }
        return Lyrics(lines, isSynced = true)
    }

    fun LyricEntry.toLine(translation: String?, romanized: String?): LyricLine {
        var offset = 0
        val split = words.orEmpty().mapNotNull { word ->
            val end = (offset + word.charCount).coerceAtMost(text.length)
            val part = text.substring(offset, end)
            offset = end
            part.takeIf { it.isNotEmpty() }?.let { LyricWord(it, word.startTimeMs, word.endTimeMs) }
        }
        // 逐字时间没有覆盖整行时宁可按整行显示，也不能丢字
        val complete = split.isNotEmpty() && offset == text.length
        return LyricLine(
            text = text,
            startMs = startTimeMs,
            endMs = endTimeMs,
            words = if (complete) split else emptyList(),
            translation = translation.beside(text),
            romanized = romanized.beside(text)
        )
    }

    private fun String?.beside(text: String): String? = this?.trim()?.takeIf { it.isNotEmpty() && it != "//" && it != text }
}
