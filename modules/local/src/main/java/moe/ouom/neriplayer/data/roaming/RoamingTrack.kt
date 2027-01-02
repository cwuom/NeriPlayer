package moe.ouom.neriplayer.data.roaming

import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.lyrics.parser.isOnlyLyricCredits

/** 认得出情绪或曲风，才算分析过 */
val TrackMood.isConclusive: Boolean get() = moods.isNotEmpty() || tags.isNotEmpty()

/** 归类时要看的文字；[titles] 里有改过的名字和原来的名字 */
data class RoamingWords(val titles: List<String>, val artist: String, val lyric: String? = null)

/**
 * 一首分析过的歌，连同归类要用的结论。[Song] 是各端自己的歌曲类型。
 *
 * @property words 归类时看的文字，没变就不用再归一次
 */
class RoamingTrack<out Song> private constructor(
    val key: String,
    val song: Song,
    val mood: TrackMood,
    private val words: RoamingWords,
    val instrumental: Boolean,
    val language: RoamingLanguage?,
    val genres: Set<String>
) {
    private val scenes = RoamingScene.namedIn(mood.tags)

    /** 平台写明了适合 [scene] */
    internal fun isNamedFor(scene: RoamingScene): Boolean = scenes shr scene.ordinal and 1 == 1

    /** 没有人唱的歌不按语种归类：歌名是什么文字和听到的无关 */
    fun isOf(kind: RoamingKind): Boolean = when (kind) {
        RoamingKind.Instrumental -> instrumental
        is RoamingKind.Language -> !instrumental && language == kind.language
        is RoamingKind.Genre -> kind.name in genres
    }

    /** 一种都没选就是不限 */
    fun isOfAny(kinds: Set<RoamingKind>): Boolean = kinds.isEmpty() || kinds.any { isOf(it) }

    /** 和上次归类时比，歌和结论都没变 */
    internal fun isSame(song: Any?, mood: TrackMood, words: RoamingWords): Boolean = this.song == song && this.mood == mood && this.words == words

    companion object {
        fun <Song> of(key: String, song: Song, mood: TrackMood, words: RoamingWords): RoamingTrack<Song> {
            val lyric = words.lyric?.takeIf(String::isNotBlank)
            val lines = lyric?.let(::lyricTexts).orEmpty()
            val title = words.titles.joinToString("\n")
            return RoamingTrack(
                key = key,
                song = song,
                mood = mood,
                words = words,
                instrumental = isInstrumental(title, mood.tags, lines, lyric),
                language = languageOf(lines.joinToString("\n").ifBlank { "$title\n${words.artist}" }),
                genres = mood.tags.filterNot { RoamingScene.names(it) || namesInstrumental(it) }.map(::genreFamily).filter(String::isNotEmpty).toSet()
            )
        }
    }
}

/** 平台把曲风写成“流行-华语流行”，只取大类，小类太碎凑不成歌单 */
private fun genreFamily(tag: String): String = tag.substringBefore('-').trim()

private val InstrumentalTags = listOf("纯音乐", "純音樂", "轻音乐", "輕音樂", "器乐", "器樂", "钢琴曲", "鋼琴曲", "instrumental")
private val InstrumentalWords = listOf("纯音乐", "純音樂", "伴奏")
private val InstrumentalTitle = Regex("""\b(?:instrumental|inst|off\s*vocal)\b""", RegexOption.IGNORE_CASE)

/** 正则慢，绝大多数歌名里根本没有这几个字母 */
private fun saysInstrumental(title: String): Boolean = InstrumentalWords.any { it in title } ||
    (title.contains("inst", ignoreCase = true) || title.contains("vocal", ignoreCase = true)) && InstrumentalTitle.containsMatchIn(title)

/** 纯音乐单独算一类，不再当成曲风，不然会有两个一样的歌单 */
private fun namesInstrumental(tag: String): Boolean = InstrumentalTags.any { tag.contains(it, ignoreCase = true) }

/** 声明“纯音乐，请欣赏”的歌词只有几行，长歌词不用逐行看 */
private const val MAX_NOTICE_CHARS = 1_500
private const val MAX_LANGUAGE_CHARS = 1_500

private fun lyricTexts(lyric: String): List<String> =
    lyric.take(MAX_LANGUAGE_CHARS).lineSequence().map { withoutTiming(it).trim() }.filter(String::isNotEmpty).toList()

/**
 * 去掉“[时间]”“<时间>”和逐字歌词的“(开始,时长)”。
 *
 * 整个曲库的歌词都要走一遍，用正则在手机上要慢好几倍
 */
internal fun withoutTiming(line: String): String {
    if (line.none { it == '[' || it == '<' || it == '(' }) return line
    return buildString(line.length) {
        var at = 0
        while (at < line.length) {
            val end = timingEnd(line, at)
            if (end > at) at = end else append(line[at++])
        }
    }
}

/** [start] 处是一段时间时，给出它后面的位置，不是就给 [start] */
private fun timingEnd(line: String, start: Int): Int = when (line[start]) {
    '[' -> line.indexOf(']', start) + 1
    '<' -> line.indexOf('>', start) + 1
    '(' -> numbersEnd(line, start)
    else -> start
}

/** 括号里是两个或三个用逗号隔开的数字才算 */
private fun numbersEnd(line: String, start: Int): Int {
    var at = start + 1
    for (count in 1..MAX_TIMING_NUMBERS) {
        val digits = at
        while (at < line.length && line[at] in '0'..'9') at++
        if (at == digits || at >= line.length) return start
        if (line[at] == ')' && count > 1) return at + 1
        if (line[at++] != ',') return start
    }
    return start
}

private const val MAX_TIMING_NUMBERS = 3

private fun isInstrumental(title: String, tags: List<String>, lines: List<String>, lyric: String?): Boolean = when {
    tags.any(::namesInstrumental) -> true
    saysInstrumental(title) -> true
    else -> lyric != null && lyric.length <= MAX_NOTICE_CHARS && lines.isNotEmpty() && lines.isOnlyLyricCredits()
}

/** 日文里也有大量汉字，所以先看假名；英文歌的中文制作名单不多，按多少来比 */
internal fun languageOf(text: String): RoamingLanguage? {
    var kana = 0
    var hangul = 0
    var han = 0
    var latin = 0
    for (char in text) {
        when (char.code) {
            in 0x3041..0x3096, in 0x30A1..0x30FA -> kana++
            in 0xAC00..0xD7A3, in 0x1100..0x11FF -> hangul++
            in 0x4E00..0x9FFF, in 0x3400..0x4DBF -> han++
            in 0x41..0x5A, in 0x61..0x7A, in 0xC0..0x24F -> latin++
        }
    }
    // 一个汉字约等于一个词，字母要折算以后才能比
    val words = latin / LETTERS_PER_WORD
    return when {
        kana > 0 && kana * KANA_SHARE >= han -> RoamingLanguage.JAPANESE
        hangul > 0 && hangul >= han -> RoamingLanguage.KOREAN
        han > 0 && han >= words -> RoamingLanguage.CHINESE
        latin > 0 -> RoamingLanguage.WESTERN
        else -> null
    }
}

private const val LETTERS_PER_WORD = 4
private const val KANA_SHARE = 8
