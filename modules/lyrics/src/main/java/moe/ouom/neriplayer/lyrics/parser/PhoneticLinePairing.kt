package moe.ouom.neriplayer.lyrics.parser

/** 从 ぁ 到 ゖ 每个假名的元音；っ 和 ん 没有 */
private const val KANA_VOWELS =
    "aaiiuueeooaaiiuueeooaaiiuueeooaaii-uueeooaiueoaaaiiiuuueeeoooaiueoaauuooaiueoaaieo-uae"
private const val KATAKANA_SHIFT = 'ァ' - 'ぁ'

/** 和前一个假名合成一个音，元音听后面这个 */
private const val SMALL_KANA = "ぁぃぅぇぉゃゅょゎ"

/** 每组第一个是基本字母，后面是带长音或声调符号的写法 */
private val LatinVowels = listOf("aāáǎàâäă", "eēéěèêëĕ", "iīíǐìîïĭ", "oōóǒòôöŏ", "uūúǔùûüŭǖǘǚǜ")
private const val CYRILLIC_VOWELS = "аеёиоуыэюяіїє"

/** 有音，但光看字不知道元音是什么 */
private const val UNKNOWN = '*'

/** 日语里一个汉字常读一到三个音；中文和韩文一个字就是一个音 */
private const val MOST_SOUNDS_PER_KANJI = 3

/** 不配一行的代价；有一半元音对不上的两行，宁可都不配 */
private const val SKIP_COST = 0.25

/** 没有元音的行也要占一格，所以行数和元音数各限各的 */
private const val MAX_COMPARED_LINES = 1_000_000L
private const val MAX_COMPARED_SOUNDS = 10_000_000L

/**
 * 给每行音译找到原文里的那一行，返回原文的下标 to 音译的下标
 *
 * 行数相同就按顺序配。原文多了歌名、音译少抄了一句时行数对不上，按元音找出对应的行，后面才不会整体错位；
 * shi 和 si、wo 和 o 这些写法不同的罗马音，元音是一样的。
 * 两边都有没配上的行时，在已经配好的行之间按顺序配，配好的不动
 */
internal fun pairPhoneticLines(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    val matched = if (original.size == phonetic.size) emptyList() else pairByVowels(original, phonetic)
    var nextOriginal = 0
    var nextPhonetic = 0
    return (matched + (original.size to phonetic.size)).flatMap { (at, line) ->
        val between = (nextOriginal until at).zip(nextPhonetic until line)
        nextOriginal = at + 1
        nextPhonetic = line + 1
        between + (at to line)
    }.dropLast(1)
}

/** 歌词长得离谱时不比，返回空列表 */
private fun pairByVowels(original: List<String>, phonetic: List<String>): List<Pair<Int, Int>> {
    if (original.size.toLong() * phonetic.size > MAX_COMPARED_LINES) return emptyList()
    val japanese = original.any { line -> line.any { plainKana(it) != null } }
    val sung = original.map { soundsOf(it, japanese) }
    val read = phonetic.map { soundsOf(it, japanese) }
    if (countSounds(sung) * countSounds(read) > MAX_COMPARED_SOUNDS) return emptyList()
    return LinePairing(sung, read, if (japanese) MOST_SOUNDS_PER_KANJI else 1).pairs()
}

private fun countSounds(lines: List<String>): Long = lines.sumOf { it.length.toLong() }

/** 一行里依次唱到的元音 */
private fun soundsOf(line: String, japanese: Boolean): String = buildString {
    line.forEachIndexed { index, character ->
        val sound = soundOf(character) ?: return@forEachIndexed
        if (isNotEmpty() && joinsPrevious(line, index, japanese)) set(lastIndex, sound) else append(sound)
    }
}

/** 日语以外连着的元音字母是一个音，比如 xiao */
private fun joinsPrevious(line: String, index: Int, japanese: Boolean): Boolean {
    if (japanese) return plainKana(line[index])?.let { it in SMALL_KANA } == true
    return index > 0 && latinVowel(line[index]) != null && latinVowel(line[index - 1]) != null
}

private fun soundOf(character: Char): Char? {
    val kana = plainKana(character)
    if (kana != null) return KANA_VOWELS[kana - 'ぁ'].takeIf(Char::isLetter)
    return latinVowel(character) ?: UNKNOWN.takeIf { isUnknownSound(character) }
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
    isHan(character) || character in '가'..'힣' || character.lowercaseChar() in CYRILLIC_VOWELS

private fun isHan(character: Char): Boolean = character in '㐀'..'鿿' || character == '々'

/** 总代价最小的配法 */
private class LinePairing(
    private val sung: List<String>,
    private val read: List<String>,
    private val mostSounds: Int
) {
    /** costs[i][j]：原文从 i 起、音译从 j 起，配完剩下的行最少要多少代价 */
    private val costs = Array(sung.size + 1) { i ->
        DoubleArray(read.size + 1) { j -> (sung.size - i + read.size - j) * SKIP_COST }
    }

    init {
        for (i in sung.indices.reversed()) {
            for (j in read.indices.reversed()) {
                costs[i][j] = minOf(paired(i, j), costs[i + 1][j] + SKIP_COST, costs[i][j + 1] + SKIP_COST)
            }
        }
    }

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
        var above = IntArray(read.length + 1) { it }
        for (sound in sung) {
            val row = IntArray(read.length + 1) { above[it] + 1 }
            for (end in 1..read.length) {
                row[end] = minOf(row[end], row[end - 1] + 1, matched(above, sound, read, end))
            }
            above = row
        }
        return above[read.length].toDouble() / maxOf(sung.length, read.length, 1)
    }

    private fun matched(above: IntArray, sound: Char, read: String, end: Int): Int {
        var least = above[end - 1]
        if (sound == UNKNOWN) {
            for (taken in 2..minOf(mostSounds, end)) least = minOf(least, above[end - taken])
            return least
        }
        val same = read[end - 1] == sound || read[end - 1] == UNKNOWN
        return if (same) least else least + 1
    }
}
