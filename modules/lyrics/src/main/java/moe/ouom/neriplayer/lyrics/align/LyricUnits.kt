package moe.ouom.neriplayer.lyrics.align

/**
 * 把一行歌词拆成逐个点亮的单位，返回每个单位在原文里的终点
 *
 * 中文和日文一个字一个单位，英文一个词一个单位；标点和空格跟着前面的字，左括号跟着后面的字，
 * 所有单位首尾相接，正好覆盖整行
 */
internal fun splitLyricUnits(text: String): IntArray {
    val starts = unitStarts(text)
    // 没有能唱的字时，整行是一个单位
    if (starts.isEmpty()) return if (text.isEmpty()) IntArray(0) else intArrayOf(text.length)
    return (starts.drop(1) + text.length).toIntArray()
}

private val SilentKinds = setOf(CharacterKind.OPENING, CharacterKind.TRAILING)
private val BracketRegex = Regex("""[(（][^()（）]*[)）]""")

/** 哪些单位在圆括号里：说唱和电子常把垫词、和声写在括号里，不一定唱得出来 */
internal fun bracketedUnits(text: String, unitEnds: IntArray): List<Boolean> {
    val brackets = BracketRegex.findAll(text).map { it.range }.toList()
    var start = 0
    return unitEnds.map { end ->
        val letter = (start until end).firstOrNull { characterKind(text[it]) !in SilentKinds } ?: -1
        start = end
        brackets.any { letter in it }
    }
}

private fun unitStarts(text: String): List<Int> {
    val starts = ArrayList<Int>()
    var previous: CharacterKind? = null
    var openingAt = -1
    text.forEachIndexed { index, character ->
        val kind = characterKind(character)
        if (kind == CharacterKind.OPENING && openingAt < 0) openingAt = index
        if (startsUnit(character, kind, previous)) {
            starts += if (openingAt >= 0) openingAt else index
        }
        if (kind != CharacterKind.OPENING) openingAt = -1
        previous = kind
    }
    return starts
}

private fun startsUnit(character: Char, kind: CharacterKind, previous: CharacterKind?): Boolean = when (kind) {
    CharacterKind.HAN, CharacterKind.OTHER_LETTER -> true
    CharacterKind.KANA -> !(isDependentKana(character) && isJapaneseLetter(previous))
    CharacterKind.WORD -> previous != CharacterKind.WORD
    CharacterKind.OPENING, CharacterKind.TRAILING -> false
}

private fun isJapaneseLetter(kind: CharacterKind?): Boolean = kind == CharacterKind.KANA || kind == CharacterKind.HAN

/** 一行里能唱出来的字，按文字种类数一数 */
internal class ScriptCount(text: String) {
    private val counts = IntArray(CharacterKind.entries.size)

    init {
        text.forEach { counts[characterKind(it).ordinal]++ }
    }

    val han: Int get() = counts[CharacterKind.HAN.ordinal]
    val kana: Int get() = counts[CharacterKind.KANA.ordinal]
    val word: Int get() = counts[CharacterKind.WORD.ordinal]
    val other: Int get() = counts[CharacterKind.OTHER_LETTER.ordinal]

    val letters: Int get() = han + kana + word + other

    /** 夹着一两个别的文字不要紧；多了就不能逐字点亮，读不出的字会全挤在一起 */
    val readable: Boolean get() = letters > 0 && other * MAX_UNREADABLE_RATIO <= letters
}

private const val MAX_UNREADABLE_RATIO = 5
private const val JAPANESE_LINE_SHARE = 0.2

/**
 * 逐行判断按哪种语言读；只有汉字的行要看整首歌里有没有足够多的假名
 *
 * 普通话和粤语的歌词写法一样，从文字分不出来，这里都先当成普通话
 */
internal fun lyricLanguages(lines: List<ScriptCount>): List<LyricAlignLanguage> {
    val eastAsian = lines.count { it.han + it.kana > 0 }
    val withKana = lines.count { it.kana > 0 }
    val hanLanguage = if (withKana > 0 && withKana >= eastAsian * JAPANESE_LINE_SHARE) {
        LyricAlignLanguage.JAPANESE
    } else {
        LyricAlignLanguage.MANDARIN
    }
    return lines.map { line ->
        when {
            line.kana > 0 -> LyricAlignLanguage.JAPANESE
            line.han > 0 -> hanLanguage
            else -> LyricAlignLanguage.ENGLISH
        }
    }
}
