package moe.ouom.neriplayer.lyrics.align

import java.text.Normalizer

/** 对齐模型认识的语言；决定汉字按哪种语言读，编号与原生层一致 */
enum class LyricAlignLanguage(val nativeId: Int) {
    MANDARIN(0),
    ENGLISH(1),
    JAPANESE(2),
    CANTONESE(3)
}

internal enum class CharacterKind {
    HAN,
    KANA,

    /** 拉丁字母、数字和撇号，连在一起是一个词 */
    WORD,

    /** 其他文字，模型读不出来 */
    OTHER_LETTER,

    /** 左括号和左引号，跟着后面的字走 */
    OPENING,

    /** 空格、标点和符号，跟着前面的字走 */
    TRAILING
}

private const val SMALL_KANA = "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵー"
private const val HAN_MARKS = "々〆"
private const val APOSTROPHES = "'’"
private const val FULLWIDTH_FIRST = '！'
private const val FULLWIDTH_LAST = '～'
private const val FULLWIDTH_SHIFT = '！' - '!'

internal fun characterKind(character: Char): CharacterKind = when {
    isHan(character) -> CharacterKind.HAN
    isKana(character) -> CharacterKind.KANA
    isWordCharacter(character) -> CharacterKind.WORD
    character.isLetter() -> CharacterKind.OTHER_LETTER
    isOpening(character) -> CharacterKind.OPENING
    else -> CharacterKind.TRAILING
}

private fun isHan(character: Char): Boolean = character in '㐀'..'鿿' || character in HAN_MARKS

private fun isKana(character: Char): Boolean =
    character in 'ぁ'..'ゖ' || character in 'ァ'..'ヺ' || character == 'ー'

private fun isWordCharacter(character: Char): Boolean =
    character in APOSTROPHES || character.isDigit() || isLatinLetter(character)

private fun isLatinLetter(character: Char): Boolean =
    character.isLetter() && Character.UnicodeScript.of(character.code) == Character.UnicodeScript.LATIN

private fun isOpening(character: Char): Boolean = when (Character.getType(character).toByte()) {
    Character.START_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION -> true
    else -> false
}

/** 小写假名、促音和长音符号没有自己的音，跟前一个假名一起唱 */
internal fun isDependentKana(character: Char): Boolean = character in SMALL_KANA

private const val VOICING_MARKS = "\u3099\u309A"

/**
 * 查读音用的写法，长度与原文一致，字的位置不变
 *
 * 全角字母换成半角，é 之类换成不带符号的字母，读音表里只有基本字母。
 * 假名和浊点分开写的合成一个，浊点留在原处，查读音时会跳过
 */
internal fun pronounceableText(text: String): String = buildString(text.length) {
    text.forEachIndexed { index, character ->
        val mark = text.getOrNull(index + 1)?.takeIf { it in VOICING_MARKS }
        append(if (mark == null) plainCharacter(character) else voiced(character, mark))
    }
}

private fun voiced(character: Char, mark: Char): Char =
    Normalizer.normalize("$character$mark", Normalizer.Form.NFC).singleOrNull() ?: character

private fun plainCharacter(character: Char): Char = when {
    character.isWhitespace() -> ' '
    character in FULLWIDTH_FIRST..FULLWIDTH_LAST -> character - FULLWIDTH_SHIFT
    character.code > ASCII_LIMIT && isLatinLetter(character) ->
        Normalizer.normalize(character.toString(), Normalizer.Form.NFD).first()
    else -> character
}

private const val ASCII_LIMIT = 0x7F
