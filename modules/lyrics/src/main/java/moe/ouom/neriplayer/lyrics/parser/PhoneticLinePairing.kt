package moe.ouom.neriplayer.lyrics.parser

import kotlin.math.abs

/** 从 ぁ 到 ゖ 每个假名的元音；っ 和 ん 没有 */
private const val KANA_VOWELS =
    "aaiiuueeooaaiiuueeooaaiiuueeooaaii-uueeooaiueoaaaiiiuuueeeoooaiueoaauuooaiueoaaieo-uae"
private const val KATAKANA_SHIFT = 'ァ' - 'ぁ'

/** 和前一个假名合成一个音，元音听后面这个 */
private const val SMALL_KANA = "ぁぃぅぇぉゃゅょゎ"

/** 片假名的长音，元音和前一个相同 */
private const val KANA_LONG_MARK = 'ー'

/** 每组第一个是基本字母，后面是带长音或声调符号的写法 */
private val LatinVowels = listOf("aāáǎàâäă", "eēéěèêëĕ", "iīíǐìîïĭ", "oōóǒòôöŏ", "uūúǔùûüŭǖǘǚǜ")

/** 罗马音里一个字母写两个音，比如 mō 就是 もう */
private const val LONG_VOWELS = "āīūēōâîûêô"
private const val CYRILLIC_VOWELS = "аеёиоуыэюяіїє"

/** 有音，但光看字不知道元音是什么 */
private const val UNKNOWN = '*'

/** 这个字没有元音，它两边的元音不会合成一个音 */
private const val SILENT = '-'

/** 不配一行的代价；有一半元音对不上的两行，宁可都不配 */
private const val SKIP_COST = 0.25

/** 比猜对的元音差一点，所以汉字歌名不会抢走假名那一行的音译 */
private const val UNKNOWN_COST = 0.1

/** 除了行数本来就差的那几行，两边最多再错开这么多行；整首都比太慢 */
private const val MAX_DRIFT = 10
private const val MAX_COMPARED_LINES = 1_000_000L
private const val MAX_COMPARED_SOUNDS = 20_000_000L

/** 不同语言里一个字对应几个音，连着的元音字母怎么算 */
private enum class Reading(val mostSounds: Int, sounds: String) {
    /** 一个汉字常读一到三个音，每个元音字母都是一个音 */
    JAPANESE(3, "[aeiou*]"),
    KOREAN(1, "ae|eo|eu|oe|ui|[aeiou*]"),
    CHINESE(1, "iao|uai|ai|ei|ao|ou|ia|ie|iu|ua|uo|ui|ue|[aeiou*]");

    val sounds = Regex(sounds)
}

/**
 * 给每行音译找到原文里的那一行，返回原文的下标 to 音译的下标
 *
 * 音译常常少抄一句、多一行和声，原文常常多一行歌名，所以按元音找出对应的行；
 * shi 和 si、wo 和 o 这些写法不同的罗马音，元音是一样的。
 * 两边都有没配上的行时，在已经配好的行之间按顺序配，配好的不动
 */
internal fun pairPhoneticLines(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    val matched = pairByVowels(original, phonetic)
    // 行数相同却有不少行对不上，说明这些文字不是照着原文注的音，按顺序配
    val unsure = original.size == phonetic.size && original.size - matched.size > maxOf(1, original.size / 8)
    var nextOriginal = 0
    var nextPhonetic = 0
    return ((if (unsure) emptyList() else matched) + (original.size to phonetic.size)).flatMap { (at, line) ->
        val between = (nextOriginal until at).zip(nextPhonetic until line)
        nextOriginal = at + 1
        nextPhonetic = line + 1
        between + (at to line)
    }.dropLast(1)
}

/** 有假名或韩文，念什么是写明的 */
internal fun hasSpelledSounds(text: String): Boolean = text.any { plainKana(it) != null || isHangul(it) }

/** 歌词长得离谱时不比，返回空列表 */
private fun pairByVowels(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    val reading = readingOf(original)
    val sung = original.map { soundsOf(it, reading) }
    val read = phonetic.map { soundsOf(it, reading) }
    if (original.size.toLong() * phonetic.size > MAX_COMPARED_LINES) return emptyList()
    if (mostCompared(sung, read) > MAX_COMPARED_SOUNDS) return emptyList()
    return LinePairing(sung, read, reading.mostSounds).pairs()
}

private fun mostCompared(sung: List<String>, read: List<String>): Long {
    val width = minOf(read.size, abs(sung.size - read.size) + 2 * MAX_DRIFT + 1)
    val longest = read.fold(0) { most, line -> maxOf(most, line.length) }
    return sung.sumOf { it.length + 1L } * (longest + 1L) * width
}

private fun readingOf(lines: List<String>): Reading = when {
    lines.any { line -> line.any { plainKana(it) != null } } -> Reading.JAPANESE
    lines.any { it.any(::isHangul) } -> Reading.KOREAN
    else -> Reading.CHINESE
}

/** 一行里依次唱到的元音 */
private fun soundsOf(line: String, reading: Reading): String {
    val letters = buildString { line.forEach { appendSound(it, reading) } }
    return buildString { for (sound in reading.sounds.findAll(letters)) append(sound.value.first()) }
}

private fun StringBuilder.appendSound(character: Char, reading: Reading) {
    val kana = plainKana(character)
    val vowel = latinVowel(character)
    when {
        kana != null -> appendKana(kana)
        vowel != null -> append(vowel)
        character == KANA_LONG_MARK && isNotEmpty() -> append(last())
        else -> append(if (isUnknownSound(character)) UNKNOWN else SILENT)
    }
    if (reading == Reading.JAPANESE && character.lowercaseChar() in LONG_VOWELS) append(UNKNOWN)
}

private fun StringBuilder.appendKana(kana: Char) {
    val vowel = KANA_VOWELS[kana - 'ぁ']
    if (kana in SMALL_KANA && isNotEmpty() && last().isLetter()) set(lastIndex, vowel) else append(vowel)
}

/** 片假名换成平假名 */
private fun plainKana(character: Char): Char? = when (character) {
    in 'ぁ'..'ゖ' -> character
    in 'ァ'..'ヶ' -> character - KATAKANA_SHIFT
    else -> null
}

private fun latinVowel(character: Char): Char? =
    LatinVowels.firstOrNull { character.lowercaseChar() in it }?.first()

private fun isUnknownSound(character: Char): Boolean =
    isHan(character) || isHangul(character) || character.lowercaseChar() in CYRILLIC_VOWELS

private fun isHan(character: Char): Boolean = character in '㐀'..'鿿' || character == '々'

private fun isHangul(character: Char): Boolean = character in '가'..'힣'

/** 总代价最小的配法 */
private class LinePairing(
    private val sung: List<String>,
    private val read: List<String>,
    private val mostSounds: Int
) {
    private val extraSung = maxOf(0, sung.size - read.size) + MAX_DRIFT
    private val extraRead = maxOf(0, read.size - sung.size) + MAX_DRIFT

    /** 比两行时轮流用的两行表格 */
    private var above = DoubleArray(read.fold(0) { most, line -> maxOf(most, line.length) } + 1)
    private var row = DoubleArray(above.size)

    /** costs[i][j]：原文从 i 起、音译从 j 起，配完剩下的行最少要多少代价；错开太多的不算 */
    private val costs = Array(sung.size + 1) { i ->
        DoubleArray(read.size + 1) { j -> if (i == sung.size || j == read.size) leftOver(i, j) else Double.MAX_VALUE }
    }

    init {
        for (i in sung.indices.reversed()) {
            for (j in minOf(read.size - 1, i + extraRead) downTo maxOf(0, i - extraSung)) {
                costs[i][j] = minOf(paired(i, j), costs[i + 1][j] + SKIP_COST, costs[i][j + 1] + SKIP_COST)
            }
        }
    }

    private fun leftOver(i: Int, j: Int): Double = (sung.size - i + read.size - j) * SKIP_COST

    private fun paired(i: Int, j: Int): Double = costs[i + 1][j + 1] + difference(sung[i], read[j])

    fun pairs(): List<Pair<Int, Int>> = buildList {
        var i = 0
        var j = 0
        while (i < sung.size && j < read.size) {
            when (costs[i][j]) {
                paired(i, j) -> add(i++ to j++)
                costs[i + 1][j] + SKIP_COST -> i++
                else -> j++
            }
        }
    }

    /** 0 是每个元音都对得上，1 是没有一个对得上 */
    private fun difference(sung: String, read: String): Double {
        if (sung.isEmpty() || read.isEmpty()) return if (sung.length == read.length) 0.0 else 1.0
        for (end in 0..read.length) above[end] = end.toDouble()
        for (sound in sung) {
            row[0] = above[0] + 1
            for (end in 1..read.length) {
                row[end] = minOf(above[end] + 1, row[end - 1] + 1, heard(sound, read, end))
            }
            above = row.also { row = above }
        }
        return above[read.length] / maxOf(sung.length, read.length)
    }

    private fun heard(sound: Char, read: String, end: Int): Double {
        if (sound != UNKNOWN) return above[end - 1] + mismatch(sound, read[end - 1])
        var least = above[end - 1]
        for (taken in 2..minOf(mostSounds, end)) least = minOf(least, above[end - taken])
        return least + UNKNOWN_COST
    }

    private fun mismatch(sound: Char, heard: Char): Double = when (heard) {
        sound -> 0.0
        UNKNOWN -> UNKNOWN_COST
        else -> 1.0
    }
}
