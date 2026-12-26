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

/** 韩文按中声的顺序；大写表示罗马字里用两个字母写的元音，eo 是 O，eu 是 U，ae 和 oe 是 E，ui 是 I */
private const val HANGUL_VOWELS = "aEaEOeOeoaEEouoeiuUIi"
private const val HANGUL_VOWEL_COUNT = 21
private const val HANGUL_FINAL_COUNT = 28

/** 每组第一个是基本字母，后面是带长音或声调符号的写法 */
private val LatinVowels = listOf("aāáǎàâäă", "eēéěèêëĕ", "iīíǐìîïĭ", "oōóǒòôöŏ", "uūúǔùûüŭǖǘǚǜ")

/** 罗马音里一个字母写两个音，比如 mō 就是 もう */
private const val LONG_VOWELS = "āīūēōâîûêô"
private const val CYRILLIC_VOWELS = "аеёиоуыэюяіїє"

/** 有音，但光看字不知道元音是什么 */
private const val UNKNOWN = '*'

/** 这个字没有元音，它两边的元音不会合成一个音 */
private const val SILENT = '-'

/** 占位符说明有一行没有音译，但没说是哪一行，配哪一行都行 */
private const val ANY_LINE = "/"

/** 两行每个对得上的元音都加分，所以念什么写得越清楚的行越容易配上，汉字歌名抢不走正文的音译 */
private const val SAME_SOUND = 10
private const val OTHER_SOUND = -10

/** 韩语里 eo、eu 这些元音各人写法不同，写成 u 或 o 少扣一点 */
private const val LOOSE_SOUND = -3

/** 多一个音或少一个音 */
private const val EXTRA_SOUND = -10

/** 有一行不配；两行的得分比都不配还低时，宁可都不配 */
private const val SKIPPED_LINE = -10

/** 一行有音一行没有，不能配 */
private const val SILENT_LINE = -1_000_000
private const val OUT_OF_REACH = Int.MIN_VALUE / 2

/** 除了行数本来就差的那几行，两边最多再错开这么多行；整首都比太慢 */
private const val MAX_DRIFT = 10
private const val MAX_COMPARED_LINES = 1_000_000L
private const val MAX_COMPARED_SOUNDS = 20_000_000L

/** [unknown] 是不知道念什么的字占一个音、两个音……时各加多少分，[sounds] 是哪些元音字母连着算一个音 */
private enum class Reading(sounds: String, vararg val unknown: Int) {
    /** 一个汉字多半读两个音，单独成词时也常读三个 */
    JAPANESE("[aeiou*]", -3, 1, -1),

    /** aeu 多半是 a 和 eu 两个音，比如 마음 写成 maeum */
    KOREAN("ae(?!u)|eo|eu|oe|ui|[aeiouEOUI*]", 1),
    CHINESE("iao|uai|ai|ei|ao|ou|ia|ie|io|iu|ua|uo|ui|ue|[aeiou*]", 1);

    val sounds = Regex(sounds)
}

/**
 * 给每行音译找到原文里的那一行，返回原文的下标 to 音译的下标
 *
 * 音译常常少抄一句、多一行和声，原文常常多一行歌名，所以按元音找出对应的行；
 * shi 和 si、wo 和 o 这些写法不同的罗马音，元音是一样的。中文和俄文看不出元音，只比有几个音。
 * 两边都有没配上的行时，在已经配好的行之间按顺序配，配好的不动
 */
internal fun pairPhoneticLines(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    if (original.isEmpty()) return emptyList()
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

/** 歌词长得离谱时不比，返回空列表 */
private fun pairByVowels(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    if (original.size.toLong() * phonetic.size > MAX_COMPARED_LINES) return emptyList()
    val reading = readingOf(original)
    val sung = original.map { soundsOf(it, reading) }
    val read = phonetic.map { if (isUntranslatedPlaceholderText(it)) ANY_LINE else soundsOf(it, reading) }
    if (mostCompared(sung, read) > MAX_COMPARED_SOUNDS) return emptyList()
    return LinePairing(sung, read, reading.unknown).pairs()
}

private fun mostCompared(sung: List<String>, read: List<String>): Long {
    val width = minOf(read.size, abs(sung.size - read.size) + 2 * MAX_DRIFT + 1)
    val longest = read.fold(0) { most, line -> maxOf(most, line.length) }
    return sung.sumOf { it.length + 1L } * (longest + 1L) * width
}

/** 歌里夹着几句别的语言时，按写得多的那种算 */
private fun readingOf(lines: List<String>): Reading {
    val kana = lines.sumOf { line -> line.count { plainKana(it) != null } }
    val hangul = lines.sumOf { it.count(::isHangul) }
    return when {
        hangul > kana -> Reading.KOREAN
        kana > 0 -> Reading.JAPANESE
        else -> Reading.CHINESE
    }
}

/** 一行里依次唱到的元音 */
private fun soundsOf(line: String, reading: Reading): String {
    val letters = buildString {
        line.forEachIndexed { index, character ->
            // 拼音每个音节只标一个声调，所以 bǐàn 是两个音
            if (hasTone(character) && index > 0 && hasTone(line[index - 1])) append(SILENT)
            appendSound(character, reading)
        }
    }
    return buildString {
        for (sound in reading.sounds.findAll(letters)) {
            append(if (sound.value.length == 1) sound.value.first() else sound.value.last().uppercaseChar())
        }
    }
}

private fun StringBuilder.appendSound(character: Char, reading: Reading) {
    val kana = plainKana(character)
    val vowel = latinVowel(character)
    when {
        kana != null -> appendKana(kana)
        vowel != null -> appendLatin(vowel, isLong = reading == Reading.JAPANESE && character.lowercaseChar() in LONG_VOWELS)
        character == KANA_LONG_MARK -> append(lastOrNull() ?: SILENT)
        // 汉字和韩文一个字是一个音节，不和前面的元音连成一个音
        else -> append(SILENT).append(syllable(character, reading))
    }
}

private fun StringBuilder.appendKana(kana: Char) {
    val vowel = KANA_VOWELS[kana - 'ぁ']
    if (kana in SMALL_KANA && endsWithVowel()) set(lastIndex, vowel) else append(vowel)
}

private fun StringBuilder.endsWithVowel(): Boolean = lastOrNull()?.isLetter() == true

private fun StringBuilder.appendLatin(vowel: Char, isLong: Boolean) {
    append(vowel)
    if (isLong) append(UNKNOWN)
}

private fun syllable(character: Char, reading: Reading): Char = when {
    // 别的语言里偶尔夹一句韩文时，罗马字不按韩语读，只当成有一个音
    isHangul(character) && reading == Reading.KOREAN -> HANGUL_VOWELS[(character - '가') / HANGUL_FINAL_COUNT % HANGUL_VOWEL_COUNT]
    isUnknownSound(character) -> UNKNOWN
    else -> SILENT
}

/** 片假名换成平假名 */
internal fun plainKana(character: Char): Char? = when (character) {
    in 'ぁ'..'ゖ' -> character
    in 'ァ'..'ヶ' -> character - KATAKANA_SHIFT
    else -> null
}

private fun latinVowel(character: Char): Char? =
    LatinVowels.firstOrNull { character.lowercaseChar() in it }?.first()

private fun hasTone(character: Char): Boolean = character > 'z' && character != 'ü' && latinVowel(character) != null

private fun isUnknownSound(character: Char): Boolean =
    isHan(character) || isHangul(character) || character.lowercaseChar() in CYRILLIC_VOWELS

internal fun isHan(character: Char): Boolean = character in '㐀'..'鿿' || character == '々'

internal fun isHangul(character: Char): Boolean = character in '가'..'힣'

/** 总分最高的配法 */
private class LinePairing(
    private val sung: List<String>,
    private val read: List<String>,
    private val unknown: IntArray
) {
    private val extraSung = maxOf(0, sung.size - read.size) + MAX_DRIFT
    private val extraRead = maxOf(0, read.size - sung.size) + MAX_DRIFT

    /** 比两行时轮流用的两行表格 */
    private var above = IntArray(read.fold(0) { most, line -> maxOf(most, line.length) } + 1)
    private var row = IntArray(above.size)

    /** best[i][j]：原文从 i 起、音译从 j 起，剩下的行最多能得多少分；错开太多的不算 */
    private val best = Array(sung.size + 1) { i ->
        IntArray(read.size + 1) { j -> if (i == sung.size || j == read.size) leftOver(i, j) else OUT_OF_REACH }
    }

    init {
        for (i in sung.indices.reversed()) fillBest(i)
    }

    private fun fillBest(i: Int) {
        for (j in minOf(read.size - 1, i + extraRead) downTo maxOf(0, i - extraSung)) {
            best[i][j] = maxOf(paired(i, j), best[i + 1][j] + SKIPPED_LINE, best[i][j + 1] + SKIPPED_LINE)
        }
    }

    private fun leftOver(i: Int, j: Int): Int = (sung.size - i + read.size - j) * SKIPPED_LINE

    private fun paired(i: Int, j: Int): Int = best[i + 1][j + 1] + likeness(sung[i], read[j])

    fun pairs(): List<Pair<Int, Int>> = buildList {
        var i = 0
        var j = 0
        while (i < sung.size && j < read.size) {
            when (best[i][j]) {
                paired(i, j) -> add(i++ to j++)
                best[i + 1][j] + SKIPPED_LINE -> i++
                else -> j++
            }
        }
    }

    private fun likeness(sung: String, read: String): Int = when {
        read == ANY_LINE -> 0
        sung.isNotEmpty() && read.isNotEmpty() -> comparedSounds(sung, read)
        sung.length == read.length -> 0
        else -> SILENT_LINE
    }

    private fun comparedSounds(sung: String, read: String): Int {
        for (end in 0..read.length) above[end] = end * EXTRA_SOUND
        for (sound in sung) hear(sound, read)
        return above[read.length]
    }

    /** 原文多唱一个音，表格往下填一行 */
    private fun hear(sound: Char, read: String) {
        row[0] = above[0] + EXTRA_SOUND
        for (end in 1..read.length) {
            row[end] = maxOf(above[end] + EXTRA_SOUND, row[end - 1] + EXTRA_SOUND, heard(sound, read, end))
        }
        above = row.also { row = above }
    }

    private fun heard(sound: Char, read: String, end: Int): Int {
        if (sound != UNKNOWN) return above[end - 1] + compared(sound, read[end - 1])
        var most = above[end - 1] + unknown[0]
        for (taken in 2..minOf(unknown.size, end)) most = maxOf(most, above[end - taken] + unknown[taken - 1])
        return most
    }

    private fun compared(sound: Char, heard: Char): Int = when (heard) {
        sound -> SAME_SOUND
        UNKNOWN -> 0
        else -> if (sound.isUpperCase() || heard.isUpperCase()) LOOSE_SOUND else OTHER_SOUND
    }
}
