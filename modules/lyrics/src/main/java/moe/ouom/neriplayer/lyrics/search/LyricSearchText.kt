package moe.ouom.neriplayer.lyrics.search

import java.text.Normalizer
import moe.ouom.neriplayer.lyrics.align.CharacterKind
import moe.ouom.neriplayer.lyrics.align.characterKind
import moe.ouom.neriplayer.lyrics.script.ChineseScript

/** 搜到的那句歌词，[start] 到 [end] 是和搜索词对上的部分 */
data class LyricExcerpt(val text: String, val start: Int, val end: Int)

/**
 * 把歌词变成可以直接比较的样子：简繁、大小写、全半角、重音符号都当成一样，标点和换行不影响结果
 *
 * 中日韩文字之间不留空格，一句话跨了两行也搜得到；英文单词之间留一个，
 * 否则搜 heart 会搜出 the artist
 */
fun lyricSearchKey(text: String): String = FoldedLyric(text).key.toString()

/** 太短的词几乎每首歌都有。汉字、假名、谚文一个算两个字母，返回值不够长时不值得搜 */
fun lyricSearchWeight(key: String): Int = key.count { it != ' ' } + key.count { it.isWide() }

/** 在 [lines] 里找 [key] 对应的原句；跨行时把这几行连起来 */
fun findLyricExcerpt(lines: List<String>, key: String): LyricExcerpt? {
    if (key.isBlank()) return null
    val text = lines.joinToString("\n")
    val folded = FoldedLyric(text)
    val found = folded.key.indexOf(key)
    if (found < 0) return null
    val first = folded.origins[found]
    val last = folded.origins[found + key.length - 1]
    val from = text.lastIndexOf('\n', first) + 1
    val to = text.indexOf('\n', last).takeIf { it >= 0 } ?: text.length
    return LyricExcerpt(text.substring(from, to).replace('\n', ' '), first - from, endOfCharacter(text, last) - from)
}

/** 单独写在后面的重音和浊音符号跟着前面的字一起标出来 */
private fun endOfCharacter(text: String, index: Int): Int {
    var end = index + 1
    while (end < text.length && text[end].isAttachedMark()) end++
    return end
}

/** 归一后的 [key]，以及里面每个字在原文里的位置 [origins]。留下的字不会比原文多 */
private class FoldedLyric(text: String) {
    val key = StringBuilder(text.length)
    val origins = IntArray(text.length)
    private var separated = false

    init {
        for (index in text.indices) add(foldCharacter(text, index), index)
    }

    private fun add(character: Char, index: Int) {
        if (character == DROPPED) return
        if (character == SEPARATOR) {
            separated = true
            return
        }
        if (separated && startsNextWord(character)) put(' ', index - 1)
        put(character, index)
        separated = false
    }

    private fun startsNextWord(character: Char): Boolean = !character.isWide() && key.isNotEmpty() && !key.last().isWide()

    private fun put(character: Char, index: Int) {
        origins[key.length] = index
        key.append(character)
    }
}

private fun foldCharacter(text: String, index: Int): Char {
    val character = kanaAt(text, index).narrowed()
    return when {
        character.isPartOfWord() -> DROPPED
        !character.isSearchable() -> SEPARATOR
        character.isAccentedLatin() -> character.withoutAccent()
        else -> ChineseScript.SIMPLIFIED.converter.convert(character.lowercaseChar())
    }
}

/** 半角片假名换成全角。浊音符号单独占一个字的，和前面的假名并成一个，ｶﾞ 和 ガ 一样 */
private fun kanaAt(text: String, index: Int): Char {
    val voiced = index + 1 < text.length && text[index + 1].isVoicingMark()
    if (!voiced && text[index] !in HALF_WIDTH_KANA) return text[index]
    val written = text.substring(index, if (voiced) index + 2 else index + 1)
    return Normalizer.normalize(written, Normalizer.Form.NFKC).first()
}

private fun Char.isVoicingMark(): Boolean = this in VOICING_MARKS || this in HALF_WIDTH_VOICING_MARKS

/** 全角的字母、数字和标点换成半角 */
private fun Char.narrowed(): Char = if (this in '！'..'～') this - FULL_WIDTH_OFFSET else this

/** 撇号和单独的重音、浊音符号不把单词断开，don't 和 dont 一样 */
private fun Char.isPartOfWord(): Boolean = this in "'’‘`" || isAttachedMark()

private fun Char.isAttachedMark(): Boolean = this in COMBINING_ACCENTS || isVoicingMark()

private fun Char.isAccentedLatin(): Boolean = this in ACCENTED_LATIN || this in MORE_ACCENTED_LATIN

/** 泰文、印地文的元音符号不算字母，但去掉就成了另一个词 */
private fun Char.isSearchable(): Boolean = isLetterOrDigit() || category.code == "Mn" || category.code == "Mc"

private fun Char.withoutAccent(): Char = when (this) {
    'Đ', 'đ' -> 'd'
    'Ø', 'ø' -> 'o'
    'ı' -> 'i'
    else -> Normalizer.normalize(toString(), Normalizer.Form.NFD).first().lowercaseChar()
}

private fun Char.isWide(): Boolean = isHangul() || this in HALF_WIDTH_KANA || isHanOrKana()

private fun Char.isHangul(): Boolean = this in '가'..'힣'

private fun Char.isHanOrKana(): Boolean =
    characterKind(this).let { it == CharacterKind.HAN || it == CharacterKind.KANA }

private const val FULL_WIDTH_OFFSET = 0xFEE0
private const val DROPPED = '\u0000'
private const val SEPARATOR = '\n'
private val HALF_WIDTH_KANA = '\uFF65'..'\uFF9D'
private val HALF_WIDTH_VOICING_MARKS = '\uFF9E'..'\uFF9F'
private val VOICING_MARKS = '\u3099'..'\u309A'
private val COMBINING_ACCENTS = '\u0300'..'\u036F'
private val ACCENTED_LATIN = '\u00C0'..'\u024F'
private val MORE_ACCENTED_LATIN = '\u1E00'..'\u1EFF'
