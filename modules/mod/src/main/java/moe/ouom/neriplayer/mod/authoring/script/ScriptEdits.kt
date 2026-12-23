package moe.ouom.neriplayer.mod.authoring.script

/** 把 [from] 到 [to] 换成 [text]，然后选中 [selectionStart] 到 [selectionEnd]。位置都按改完以后算 */
class ScriptChange(val from: Int, val to: Int, val text: String, val selectionStart: Int, val selectionEnd: Int = selectionStart)

/** 写代码时的编辑动作。只算出要改什么，不碰输入框 */
object ScriptEdits {
    private const val INDENT = "  "
    private const val LINE_COMMENT = "// "
    private val pairs = mapOf('(' to ')', '[' to ']', '{' to '}', '\'' to '\'', '"' to '"', '`' to '`')
    private val wideQuotes = mapOf('”' to '“', '’' to '‘')
    private val closing = setOf(')', ']', '}')

    /**
     * 输入一个字符时顺手补上的内容，不需要改动时为空
     *
     * 选中一段再输入括号或引号是把它包起来；后面已经有同样的右括号时只移动光标。
     * 中文输入法打出来的标点换成英文的，在字符串和注释里除外
     */
    fun typed(text: CharSequence, from: Int, to: Int, char: Char): ScriptChange? {
        val narrow = WidePunctuation.narrow(char)
        return when {
            narrow == char -> typedCode(text, from, to, char)
            WidePunctuation.landsInCode(text, from, char) ->
                typedCode(text, from, to, narrow) ?: ScriptChange(from, to, narrow.toString(), from + 1)
            closesText(text, from, to, char, narrow) -> ScriptChange(from, from, "", from + 1)
            else -> null
        }
    }

    /** 开头的中文引号已经换成英文的，输入法接着给出的另一半是要结束这段文本，除非里面自己用了一对中文引号 */
    private fun closesText(text: CharSequence, from: Int, to: Int, char: Char, narrow: Char): Boolean {
        val open = wideQuotes[char] ?: return false
        if (from != to || text.getOrNull(from) != narrow) return false
        val before = lineBefore(text, from).substringAfterLast(narrow)
        return before.count { it == open } <= before.count { it == char }
    }

    private fun typedCode(text: CharSequence, from: Int, to: Int, char: Char): ScriptChange? = when {
        char == '\n' -> newLine(text, from, to)
        from == to && text.getOrNull(from) == char && closesHere(text, from, char) -> ScriptChange(from, from, "", from + 1)
        char !in pairs -> null
        from < to -> "$char${text.substring(from, to)}${pairs[char]}".let { ScriptChange(from, to, it, from + 1, to + 1) }
        opensHere(text, from, char) -> ScriptChange(from, to, "$char${pairs[char]}", from + 1)
        else -> null
    }

    /** 删掉左括号或左引号以后，紧跟着的另一半是不是也该删。[at] 是删除后光标的位置 */
    fun removesPartner(text: CharSequence, at: Int, removed: Char): Boolean {
        val partner = pairs[removed] ?: return false
        return text.getOrNull(at) == partner && !closesOnly(text, at, removed, partner)
    }

    /** 这一行右括号本来就多，说明它是给别处用的 */
    private fun closesOnly(text: CharSequence, at: Int, open: Char, close: Char): Boolean {
        if (open == close) return false
        val line = lineOf(text, at)
        return line.count { it == open } >= line.count { it == close }
    }

    private fun closesHere(text: CharSequence, at: Int, char: Char): Boolean {
        val before = lineBefore(text, at)
        if (char in closing) {
            val open = pairs.entries.first { it.value == char }.key
            val line = lineOf(text, at)
            return line.count { it == open } <= line.count { it == char }
        }
        return char in pairs && before.count { it == char } % 2 == 1
    }

    private fun opensHere(text: CharSequence, at: Int, char: Char): Boolean {
        val next = text.getOrNull(at)
        if (next != null && !next.isWhitespace() && next !in closing && next !in ",;:") return false
        if (pairs[char] != char) return true
        val before = lineBefore(text, at)
        if (before.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }) return false
        val previous = before.lastOrNull()
        return (previous == null || !(previous.isLetterOrDigit() || previous == char || previous == '\\')) && before.count { it == char } % 2 == 0
    }

    private fun newLine(text: CharSequence, from: Int, to: Int): ScriptChange {
        val before = lineBefore(text, from)
        val indent = before.takeWhile { it == ' ' || it == '\t' }
        val trimmed = before.trim()
        val inBlockComment = (trimmed.startsWith("/*") || trimmed.startsWith("*")) && "*/" !in lineOf(text, from)
        if (inBlockComment) return inserted(from, to, "\n" + indent + if (trimmed.startsWith("/*")) " * " else "* ")
        val open = trimmed.lastOrNull()
        if (open !in OPENING) return inserted(from, to, "\n$indent")
        val inner = "\n$indent$INDENT"
        return if (text.getOrNull(to) != pairs[open]) inserted(from, to, inner)
        else ScriptChange(from, to, "$inner\n$indent", from + inner.length)
    }

    private fun inserted(from: Int, to: Int, text: String) = ScriptChange(from, to, text, from + text.length)

    fun toggleComment(text: CharSequence, start: Int, end: Int): ScriptChange {
        val lines = Lines(text, start, end)
        val written = lines.content.filter(String::isNotBlank)
        val commented = written.isNotEmpty() && written.all { it.trimStart().startsWith("//") }
        val column = written.minOfOrNull { line -> line.indexOfFirst { !it.isWhitespace() } } ?: 0
        return lines.replace { line ->
            when {
                commented -> line.replaceFirst(COMMENT_MARK, "$1")
                line.isBlank() && written.isNotEmpty() -> line
                else -> line.take(column) + LINE_COMMENT + line.drop(column)
            }
        }
    }

    fun indent(text: CharSequence, start: Int, end: Int): ScriptChange = Lines(text, start, end).replace { if (it.isBlank()) it else INDENT + it }

    fun outdent(text: CharSequence, start: Int, end: Int): ScriptChange = Lines(text, start, end).replace { line ->
        if (line.startsWith('\t')) line.drop(1) else line.drop(line.take(INDENT.length).takeWhile { it == ' ' }.length)
    }

    /** 按 Tab：选中了多行就整体缩进，否则在光标处补到下一格 */
    fun tab(text: CharSequence, start: Int, end: Int): ScriptChange =
        if (text.subSequence(start, end).contains('\n')) indent(text, start, end)
        else inserted(start, end, " ".repeat(INDENT.length - lineBefore(text, start).length % INDENT.length))

    fun duplicate(text: CharSequence, start: Int, end: Int): ScriptChange {
        val lines = Lines(text, start, end)
        val copy = "\n" + text.substring(lines.from, lines.to)
        return ScriptChange(lines.to, lines.to, copy, start + copy.length, end + copy.length)
    }

    fun deleteLines(text: CharSequence, start: Int, end: Int): ScriptChange {
        val lines = Lines(text, start, end)
        return when {
            lines.to < text.length -> ScriptChange(lines.from, lines.to + 1, "", lines.from)
            lines.from > 0 -> ScriptChange(lines.from - 1, lines.to, "", lines.from - 1)
            else -> ScriptChange(0, lines.to, "", 0)
        }
    }

    /** 和上一行或下一行交换，已经在最前或最后时为空 */
    fun move(text: CharSequence, start: Int, end: Int, up: Boolean): ScriptChange? {
        val lines = Lines(text, start, end)
        val moved = text.substring(lines.from, lines.to)
        if (up) {
            if (lines.from == 0) return null
            val above = Lines(text, lines.from - 1, lines.from - 1)
            val other = text.substring(above.from, above.to)
            val shift = other.length + 1
            return ScriptChange(above.from, lines.to, "$moved\n$other", start - shift, end - shift)
        }
        if (lines.to == text.length) return null
        val below = Lines(text, lines.to + 1, lines.to + 1)
        val other = text.substring(below.from, below.to)
        val shift = other.length + 1
        // 换到最后一行以后没有换行符了，原来选中的那个换行也就选不到了
        return ScriptChange(lines.from, below.to, "$other\n$moved", start + shift, minOf(end + shift, lines.from + shift + moved.length + if (below.to < text.length) 1 else 0))
    }

    /** 光标旁边的括号和与它成对的那一个。[tokens] 里字符串和注释不是括号，不会配错 */
    fun matchingBrackets(text: CharSequence, tokens: ScriptTokens, caret: Int): IntArray? {
        for (at in intArrayOf(caret - 1, caret)) {
            val char = text.getOrNull(at) ?: continue
            val forward = char in OPENING
            if (!forward && char !in closing) continue
            val index = tokens.firstAfter(at)
            if (index >= tokens.size || tokens.start(index) != at || tokens.style(index) != ScriptStyle.Symbol) continue
            val partner = partnerOf(text, tokens, index, if (forward) 1 else -1) ?: continue
            return intArrayOf(minOf(at, partner), maxOf(at, partner))
        }
        return null
    }

    /**
     * 把选区扩大一圈，返回新的起点和终点：先是一个词，再是引号里、括号里、连同括号，然后是整行和全部
     *
     * 手机上拖着选择点很难对准，按几下就能选好
     */
    fun widen(text: CharSequence, tokens: ScriptTokens, start: Int, end: Int): IntArray {
        val lines = Lines(text, start, end)
        val rings = listOf(wordAround(text, start, end), lines.from to lines.to) + quotesAround(tokens, start, end) + bracketsAround(text, tokens, start, end)
        val (from, to) = rings.filter { (from, to) -> from <= start && to >= end && to - from > end - start }.minByOrNull { it.second - it.first }
            ?: (0 to text.length)
        return intArrayOf(from, to)
    }

    private fun wordAround(text: CharSequence, start: Int, end: Int): Pair<Int, Int> {
        var from = start
        var to = end
        while (from > 0 && text[from - 1].isJavaIdentifierPart()) from--
        while (to < text.length && text[to].isJavaIdentifierPart()) to++
        return from to to
    }

    private fun quotesAround(tokens: ScriptTokens, start: Int, end: Int): List<Pair<Int, Int>> {
        val index = tokens.firstAfter(start)
        if (index >= tokens.size || tokens.style(index) != ScriptStyle.Text || tokens.start(index) > start || tokens.end(index) < end) return emptyList()
        return listOf(tokens.start(index) + 1 to tokens.end(index) - 1, tokens.start(index) to tokens.end(index))
    }

    private fun bracketsAround(text: CharSequence, tokens: ScriptTokens, start: Int, end: Int): List<Pair<Int, Int>> {
        var index = tokens.firstAfter(start - 1).coerceAtMost(tokens.size - 1)
        var closed = 0
        repeat(MAX_BRACKET_TOKENS) {
            if (index < 0) return emptyList()
            val at = tokens.start(index)
            if (at < start && tokens.style(index) == ScriptStyle.Symbol) when (text[at]) {
                in closing -> closed++
                in OPENING -> if (closed > 0) closed-- else {
                    val partner = partnerOf(text, tokens, index, 1) ?: return emptyList()
                    val inside = text.substring(at + 1, partner)
                    val first = at + 1 + inside.length - inside.trimStart().length
                    return listOf(first to first + inside.trim().length, at to partner + 1)
                }
            }
            index--
        }
        return emptyList()
    }

    private fun partnerOf(text: CharSequence, tokens: ScriptTokens, from: Int, step: Int): Int? {
        val own = text[tokens.start(from)]
        val other = if (step > 0) pairs.getValue(own) else pairs.entries.first { it.value == own }.key
        var depth = 0
        var index = from
        // 光标每动一下都会找一次，太远的就不找了
        repeat(MAX_BRACKET_TOKENS) {
            if (index !in 0 until tokens.size) return null
            if (tokens.style(index) == ScriptStyle.Symbol) when (text.getOrNull(tokens.start(index))) {
                own -> depth++
                other -> if (--depth == 0) return tokens.start(index)
            }
            index += step
        }
        return null
    }

    /** 选区碰到的所有整行 */
    private class Lines(private val text: CharSequence, private val start: Int, private val end: Int) {
        val from = text.lastIndexOf('\n', start - 1) + 1

        /** 选到下一行开头时不算选中了那一行 */
        private val last = if (end > start && text[end - 1] == '\n') end - 1 else end
        val to = text.indexOf('\n', last).let { if (it < 0) text.length else it }
        val content: List<String> = text.substring(from, to).split('\n')

        fun replace(change: (String) -> String): ScriptChange {
            val changed = content.map(change)
            val result = changed.joinToString("\n")
            if (content.size == 1 || start == end) {
                val shift = changed.first().length - content.first().length
                val caret = (start + shift).coerceIn(from, from + result.length)
                return ScriptChange(from, to, result, caret, (end + shift).coerceIn(caret, from + result.length))
            }
            return ScriptChange(from, to, result, from, from + result.length)
        }
    }

    private fun lineOf(text: CharSequence, at: Int): String {
        val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        return text.substring(text.lastIndexOf('\n', at - 1) + 1, end)
    }

    private fun lineBefore(text: CharSequence, at: Int): String = text.substring(text.lastIndexOf('\n', at - 1) + 1, at)

    private const val MAX_BRACKET_TOKENS = 20_000
    private val OPENING = setOf('{', '(', '[')
    private val COMMENT_MARK = Regex("""^(\s*)// ?""")
}

/** 在代码里查找。结果是每一处的起点 */
class ScriptSearch(val query: String, val ignoreCase: Boolean = true) {
    /** 输入 `:120` 表示跳到第 120 行 */
    val line: Int? = if (query.startsWith(':')) query.drop(1).toIntOrNull()?.takeIf { it > 0 } else null

    /** 要在界面上标出来的，最多一万处 */
    fun find(text: String): IntArray = all(text).take(MAX_MATCHES).toList().toIntArray()

    private fun all(text: String): Sequence<Int> =
        if (query.isEmpty() || line != null) emptySequence()
        else generateSequence(text.indexOf(query, 0, ignoreCase)) { text.indexOf(query, it + query.length, ignoreCase) }.takeWhile { it >= 0 }

    /** 换掉 [from] 处或它后面的第一处，再后面没有时从头找。找出来以后代码可能又改过，所以按现在的 [text] 重新找 */
    fun replaceOne(text: String, from: Int, replacement: String): ScriptChange? {
        val at = all(text).firstOrNull { it >= from } ?: all(text).firstOrNull() ?: return null
        return ScriptChange(at, at + query.length, replacement, at + replacement.length)
    }

    /** 一次换掉全部，只重写第一处到最后一处之间的内容，撤销一次就能全部还原 */
    fun replaceAll(text: String, replacement: String): ScriptChange? {
        val found = all(text).toList()
        if (found.isEmpty()) return null
        val from = found.first()
        val to = found.last() + query.length
        val result = StringBuilder(to - from)
        var copied = from
        for (at in found) {
            result.append(text, copied, at).append(replacement)
            copied = at + query.length
        }
        return ScriptChange(from, to, result.toString(), from + result.length)
    }

    private companion object {
        const val MAX_MATCHES = 10_000
    }
}
