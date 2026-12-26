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
fun lyricSearchKey(text: String): String = buildString(text.length) {
    foldLyric(text) { character, _ -> append(character) }
}

/** 太短的词几乎每首歌都有。汉字、假名、谚文一个算两个字母，返回值不够长时不值得搜 */
fun lyricSearchWeight(key: String): Int = key.count { it != ' ' } + key.count { it.isWide() }

/** 在 [lines] 里找 [key] 对应的原句；跨行时把这几行连起来 */
fun findLyricExcerpt(lines: List<String>, key: String): LyricExcerpt? {
    if (key.isBlank()) return null
    val text = lines.joinToString("\n")
    val folded = StringBuilder(text.length)
    val origins = IntArray(text.length + 1)
    foldLyric(text) { character, origin ->
        origins[folded.length] = origin
        folded.append(character)
    }
    val found = folded.indexOf(key)
    if (found < 0) return null
    val first = origins[found]
    val last = origins[found + key.length - 1]
    val from = text.lastIndexOf('\n', first) + 1
    val to = text.indexOf('\n', last).takeIf { it >= 0 } ?: text.length
    return LyricExcerpt(text.substring(from, to).replace('\n', ' '), first - from, last - from + 1)
}

/** 每个留下来的字给一次 [emit]，第二个参数是它在原文里的位置。留下的字不会比原文多 */
private inline fun foldLyric(text: String, emit: (Char, Int) -> Unit) {
    var previousIsWord = false
    var separated = false
    for (index in text.indices) {
        val character = foldCharacter(text[index])
        if (character == DROPPED) continue
        if (character == SEPARATOR) {
            separated = true
            continue
        }
        val word = !character.isWide()
        if (separated && previousIsWord && word) emit(' ', index - 1)
        emit(character, index)
        previousIsWord = word
        separated = false
    }
}

private fun foldCharacter(character: Char): Char {
    val narrow = character.narrowed()
    return when {
        narrow.isPartOfWord() -> DROPPED
        !narrow.isSearchable() -> SEPARATOR
        narrow.isAccentedLatin() -> narrow.withoutAccent()
        else -> ChineseScript.SIMPLIFIED.converter.convert(narrow.lowercaseChar())
    }
}

/** 全角的字母、数字和标点换成半角 */
private fun Char.narrowed(): Char = if (this in '！'..'～') this - FULL_WIDTH_OFFSET else this

/** 撇号和单独的重音符号不把单词断开，don't 和 dont 一样 */
private fun Char.isPartOfWord(): Boolean = this in "'’‘`" || this in COMBINING_ACCENTS

private fun Char.isAccentedLatin(): Boolean = this in ACCENTED_LATIN || this in MORE_ACCENTED_LATIN

/** 泰文、印地文的元音符号不算字母，但去掉就成了另一个词 */
private fun Char.isSearchable(): Boolean = isLetterOrDigit() || category.code == "Mn" || category.code == "Mc"

private fun Char.withoutAccent(): Char = when (this) {
    'Đ', 'đ' -> 'd'
    'Ø', 'ø' -> 'o'
    'ı' -> 'i'
    else -> Normalizer.normalize(toString(), Normalizer.Form.NFD).first().lowercaseChar()
}

private fun Char.isWide(): Boolean = this in '가'..'힣' ||
    characterKind(this).let { it == CharacterKind.HAN || it == CharacterKind.KANA }

private const val FULL_WIDTH_OFFSET = 0xFEE0
private const val DROPPED = '\u0000'
private const val SEPARATOR = '\n'
private val COMBINING_ACCENTS = '\u0300'..'\u036F'
private val ACCENTED_LATIN = '\u00C0'..'\u024F'
private val MORE_ACCENTED_LATIN = '\u1E00'..'\u1EFF'
