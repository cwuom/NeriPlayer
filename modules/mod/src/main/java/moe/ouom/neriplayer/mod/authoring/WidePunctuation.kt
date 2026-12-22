package moe.ouom.neriplayer.mod.authoring

/**
 * 中文输入法打出来的标点，写在代码里就是语法错误
 *
 * 只换代码部分，字符串和注释里的中文标点是内容，保持原样
 */
object WidePunctuation {
    private const val FULL_WIDTH_OFFSET = 0xFEE0
    private val fullWidth = '！'..'～'
    private val quotes = mapOf('“' to '”', '‘' to '’')
    private val others = mapOf(
        '。' to '.', '“' to '"', '”' to '"', '‘' to '\'', '’' to '\'', '【' to '[', '】' to ']',
        '「' to '{', '」' to '}', '《' to '<', '》' to '>', '￥' to '$', '·' to '`', '\u3000' to ' '
    )

    /** 对应的英文标点。不是中文标点，或者是全角的字母和数字时，返回原来的字符 */
    fun narrow(char: Char): Char {
        if (char !in fullWidth) return others[char] ?: char
        return (char.code - FULL_WIDTH_OFFSET).toChar().takeUnless(Char::isLetterOrDigit) ?: char
    }

    fun isWide(char: Char): Boolean = narrow(char) != char

    /** 在 [at] 输入 [char] 以后，它是代码的一部分，还是字符串或注释里的文字 */
    internal fun landsInCode(text: CharSequence, at: Int, char: Char): Boolean {
        // 只看到这里为止，后面还没写完的内容不影响判断
        val tokens = ScriptScanner(text.substring(0, at) + char).scan()
        val last = tokens.size - 1
        return last < 0 || tokens.end(last) <= at || !tokens.style(last).colored
    }

    /** 把代码里的中文标点全部换掉，没有时为空 */
    internal fun fix(text: String, tokens: ScriptTokens): ScriptEdit? {
        val found = find(text, tokens)
        if (found.isEmpty()) return null
        val result = StringBuilder(text.substring(found.first(), found.last() + 1))
        for (at in found) result[at - found.first()] = narrow(text[at])
        return ScriptEdit(found.first(), found.last() + 1, result.toString())
    }

    private fun find(text: String, tokens: ScriptTokens): List<Int> {
        val found = ArrayList<Int>()
        var quotedUntil = -1
        for (index in 0 until tokens.size) {
            val at = tokens.start(index)
            // 一对中文引号里面是文本，只换两头
            if (at < quotedUntil || tokens.style(index) != ScriptStyle.Symbol || !isWide(text[at])) continue
            found += at
            val close = quotes[text[at]] ?: continue
            quotedUntil = text.indexOf(close, at).takeIf { it >= 0 && '\n' !in text.subSequence(at, it) } ?: continue
        }
        return found
    }
}
