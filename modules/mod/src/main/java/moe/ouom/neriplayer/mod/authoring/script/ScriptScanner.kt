package moe.ouom.neriplayer.mod.authoring.script

/** 前五种需要着色，后两种只供分析代码使用 */
enum class ScriptStyle {
    Comment, Tag, Text, Number, Keyword, Name, Symbol;

    val colored: Boolean get() = this < Name
}

/** 按出现顺序排列、互不重叠的片段。每三个数是一段：起点、终点、样式序号 */
class ScriptTokens internal constructor(private val data: IntArray) {
    val size: Int get() = data.size / FIELDS

    fun start(index: Int): Int = data[index * FIELDS]
    fun end(index: Int): Int = data[index * FIELDS + 1]
    fun style(index: Int): ScriptStyle = ScriptStyle.entries[data[index * FIELDS + 2]]

    /** 结尾在 [offset] 之后的第一段，用来直接跳到屏幕上看得见的地方 */
    fun firstAfter(offset: Int): Int {
        var low = 0
        var high = size
        while (low < high) {
            val middle = (low + high) / 2
            if (end(middle) <= offset) low = middle + 1 else high = middle
        }
        return low
    }

    companion object {
        const val FIELDS = 3
        val None = ScriptTokens(IntArray(0))
    }
}

/**
 * 给 JavaScript 分词。着色、补全和检查都用这一份结果，一次输入只扫一遍
 *
 * 不求完整的语法分析，只要注释、字符串、模板和正则的边界判断正确，后面的代码就不会整片错色
 */
class ScriptScanner(private val text: String) {
    private var data = IntArray(256)
    private var used = 0
    private var position = 0

    /** 每进入一层 `${}` 压入一个，里面记着这一层还有几个没闭合的花括号 */
    private val templates = ArrayDeque<Int>()

    /** 上一个有意义的字符，用来区分除号和正则 */
    private var previous = '\n'
    private var afterKeyword = false

    fun scan(): ScriptTokens {
        while (position < text.length) step(text[position])
        return ScriptTokens(data.copyOf(used))
    }

    private fun step(char: Char) {
        val start = position
        when {
            char.isWhitespace() -> position++
            char == '/' -> slash(start)
            char == '"' || char == '\'' -> literal(start, quoted(start + 1, char))
            char == '`' -> template(start)
            char.isDigit() -> literal(start, wordEnd(start), ScriptStyle.Number)
            char.isJavaIdentifierStart() -> word(start)
            else -> symbol(char)
        }
    }

    private fun slash(start: Int) = when (text.getOrNull(start + 1)) {
        '/' -> skipTo(start, text.indexOf('\n', start).orEnd(), ScriptStyle.Comment)
        '*' -> blockComment(start)
        else -> if (startsRegex()) literal(start, regexEnd(start + 1)) else symbol('/')
    }

    private fun startsRegex(): Boolean = afterKeyword || !(previous.isJavaIdentifierPart() || previous in ")]}\"'`")

    /** 块注释里的 `@name` 这类标签单独着色，写清单时更容易看出拼写错误 */
    private fun blockComment(start: Int) {
        val end = text.indexOf("*/", start + 2).let { if (it < 0) text.length else it + 2 }
        var from = start
        for (match in HEADER_TAG.findAll(text.substring(start, end))) {
            val tag = checkNotNull(match.groups[1]).range
            add(from, start + tag.first, ScriptStyle.Comment)
            add(start + tag.first, start + tag.last + 1, ScriptStyle.Tag)
            from = start + tag.last + 1
        }
        skipTo(from, end, ScriptStyle.Comment)
    }

    private fun quoted(from: Int, quote: Char): Int {
        var index = from
        while (index < text.length && text[index] != '\n') {
            when (text[index]) {
                quote -> return index + 1
                '\\' -> index++
            }
            index++
        }
        return index.coerceAtMost(text.length)
    }

    private fun regexEnd(from: Int): Int {
        var index = from
        var inClass = false
        while (index < text.length && text[index] != '\n') {
            when (text[index]) {
                '\\' -> index++
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) return wordEnd(index + 1)
            }
            index++
        }
        return index.coerceAtMost(text.length)
    }

    /** 从反引号或 `}` 开始，读到模板结束或者下一个 `${` */
    private fun template(start: Int) {
        var index = start + 1
        while (index < text.length) {
            when (text[index]) {
                '`' -> return literal(start, index + 1)
                '\\' -> index++
                '$' -> if (text.getOrNull(index + 1) == '{') {
                    templates.addLast(0)
                    skipTo(start, index + 2, ScriptStyle.Text)
                    previous = '{'
                    return
                }
            }
            index++
        }
        literal(start, text.length)
    }

    private fun symbol(char: Char) {
        if (char == '}' && templates.lastOrNull() == 0) {
            templates.removeLast()
            return template(position)
        }
        if (templates.isNotEmpty()) when (char) {
            '{' -> templates[templates.lastIndex]++
            '}' -> templates[templates.lastIndex]--
        }
        previous = char
        afterKeyword = false
        skipTo(position, position + 1, ScriptStyle.Symbol)
    }

    private fun word(start: Int) {
        val end = wordEnd(start)
        val isKeyword = previous != '.' && text.substring(start, end) in KEYWORDS
        skipTo(start, end, if (isKeyword) ScriptStyle.Keyword else ScriptStyle.Name)
        previous = text[end - 1]
        afterKeyword = isKeyword
    }

    private fun literal(start: Int, end: Int, style: ScriptStyle = ScriptStyle.Text) {
        skipTo(start, end, style)
        previous = '"'
        afterKeyword = false
    }

    private fun skipTo(start: Int, end: Int, style: ScriptStyle) {
        add(start, end, style)
        position = end
    }

    private fun add(start: Int, end: Int, style: ScriptStyle) {
        if (end <= start) return
        if (used + ScriptTokens.FIELDS > data.size) data = data.copyOf(data.size * 2)
        data[used++] = start
        data[used++] = end
        data[used++] = style.ordinal
    }

    private fun wordEnd(from: Int): Int {
        var index = from
        while (index < text.length && text[index].isJavaIdentifierPart()) index++
        return index
    }

    private fun Int.orEnd(): Int = if (this < 0) text.length else this

    internal companion object {
        private val HEADER_TAG = Regex("""^[ \t]*\*?[ \t]*(@[\w.:-]+)""", RegexOption.MULTILINE)
        val KEYWORDS = setOf(
            "async", "await", "break", "case", "catch", "class", "const", "continue", "default", "delete", "do", "else", "export",
            "extends", "false", "finally", "for", "function", "if", "import", "in", "instanceof", "let", "new", "null", "of", "return",
            "static", "super", "switch", "this", "throw", "true", "try", "typeof", "undefined", "var", "void", "while", "yield"
        )
    }
}
