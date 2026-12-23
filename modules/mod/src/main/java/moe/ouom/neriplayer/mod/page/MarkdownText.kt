package moe.ouom.neriplayer.mod.page

import moe.ouom.neriplayer.mod.manifest.ModPageTarget

/**
 * 读一小部分 Markdown：标题、列表、引用、代码、粗体、斜体、删除线和链接
 *
 * 没有闭合的记号当作普通文字，不会丢内容。图片和 HTML 不认，写了什么就显示什么
 */
internal object MarkdownText {
    private const val MAX_PARAGRAPHS = 400
    private const val MAX_NESTED = 6
    private const val FENCE = "```"
    private const val PAGE_LINK = "page:"
    private val heading = Regex("(#{1,4}) +(.+?)#*")
    private val item = Regex("( *)([-*+]|\\d{1,4}[.)]) +(.+)")
    private val quote = Regex("> ?(.*)")
    private val marks = listOf("**" to { it: PageSpan -> it.copy(bold = true) }, "__" to { it: PageSpan -> it.copy(bold = true) },
        "~~" to { it: PageSpan -> it.copy(strike = true) }, "*" to { it: PageSpan -> it.copy(italic = true) }, "_" to { it: PageSpan -> it.copy(italic = true) })
    private const val ESCAPED = "\\`*_~[]()#>-+."

    fun parse(text: String): List<PageParagraph> {
        val made = ArrayList<PageParagraph>()
        val body = ArrayList<String>()
        fun endBody() {
            if (body.isNotEmpty()) made += PageParagraph(spans(body.joinToString("\n")))
            body.clear()
        }
        val lines = text.lines().iterator()
        while (lines.hasNext() && made.size < MAX_PARAGRAPHS) {
            val line = lines.next()
            val block = if (line.trimStart().startsWith(FENCE)) code(lines) else blockOf(line)
            if (block == null && line.isNotBlank()) body += line.trim() else endBody()
            if (block != null) made += block
        }
        endBody()
        return made
    }

    private fun code(lines: Iterator<String>): PageParagraph {
        val inside = ArrayList<String>()
        while (lines.hasNext()) lines.next().let { if (it.trim() == FENCE) return codeOf(inside) else inside += it }
        return codeOf(inside)
    }

    private fun codeOf(lines: List<String>) = PageParagraph(listOf(PageSpan(lines.joinToString("\n"), code = true)), ParagraphKind.Code)

    private fun blockOf(line: String): PageParagraph? {
        heading.matchEntire(line.trim())?.let { return PageParagraph(spans(it.groupValues[2].trim()), ParagraphKind.Heading, it.groupValues[1].length) }
        item.matchEntire(line)?.let { found ->
            val (indent, marker, rest) = found.destructured
            return PageParagraph(spans(rest), ParagraphKind.Item, (indent.length / 2).coerceAtMost(3), if (marker[0].isDigit()) marker else "•")
        }
        return quote.matchEntire(line.trim())?.let { PageParagraph(spans(it.groupValues[1]), ParagraphKind.Quote) }
    }

    fun spans(text: String): List<PageSpan> = ArrayList<PageSpan>().also { read(text, 0, { span -> span }, it) }

    /** 从左到右找第一个成对的记号，里面的再读一遍。[style] 是外面已经套上的样子 */
    private fun read(text: String, depth: Int, style: (PageSpan) -> PageSpan, into: MutableList<PageSpan>) {
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) into += style(PageSpan(plain.toString()))
            plain.clear()
        }
        var at = 0
        while (at < text.length) {
            if (text[at] == '\\' && at + 1 < text.length && text[at + 1] in ESCAPED) {
                plain.append(text[at + 1])
                at += 2
                continue
            }
            val found = if (depth > MAX_NESTED) null else markAt(text, at)
            if (found == null) {
                plain.append(text[at++])
                continue
            }
            flush()
            val outer = { span: PageSpan -> style(found.style(span)) }
            if (found.literal) into += outer(PageSpan(found.inside)) else read(found.inside, depth + 1, outer, into)
            at = found.end
        }
        flush()
    }

    /** [end] 是整个记号后面的位置，[literal] 的里面不再找别的记号 */
    private class Mark(val inside: String, val end: Int, val literal: Boolean = false, val style: (PageSpan) -> PageSpan)

    private fun markAt(text: String, at: Int): Mark? = when (text[at]) {
        '`' -> closed(text, at, "`")?.let { Mark(it, at + it.length + 2, literal = true) { span -> span.copy(code = true) } }
        '[' -> linkAt(text, at)
        '*', '_', '~' -> marks.firstNotNullOfOrNull { (mark, style) ->
            if (text.startsWith(mark, at)) closed(text, at, mark)?.takeIf { opens(text, at, mark, it) }?.let { Mark(it, at + it.length + mark.length * 2, style = style) } else null
        }
        else -> null
    }

    private fun closed(text: String, at: Int, mark: String): String? {
        val from = at + mark.length
        val end = if (mark == "`") text.indexOf(mark, from) else endOf(text, from, mark)
        return if (end <= from) null else text.substring(from, end)
    }

    /** 连着写的几个记号从最外面开始用：`**粗 *斜***` 里最后两个是粗体的，单个的也不会去碰中间成对的 */
    private fun endOf(text: String, from: Int, mark: String): Int {
        var at = from
        while (true) {
            at = text.indexOf(mark, at)
            if (at < 0) return -1
            var after = at
            while (after < text.length && text[after] == mark[0]) after++
            if (at > from && (mark.length == 2 || after - at != 2)) return after - mark.length
            at = after
        }
    }

    /** `a * b * c` 和 `snake_case_name` 里的不算记号 */
    private fun opens(text: String, at: Int, mark: String, inside: String): Boolean {
        if (inside.first().isWhitespace() || inside.last().isWhitespace()) return false
        if (mark[0] != '_') return true
        val after = text.getOrNull(at + inside.length + mark.length * 2)
        return text.getOrNull(at - 1)?.isLetterOrDigit() != true && after?.isLetterOrDigit() != true
    }

    private fun linkAt(text: String, at: Int): Mark? {
        val middle = text.indexOf("](", at)
        val end = if (middle < 0) -1 else text.indexOf(')', middle)
        if (end < 0 || middle == at + 1) return null
        val target = text.substring(middle + 2, end).trim()
        val style = linkTo(target) ?: return null
        return Mark(text.substring(at + 1, middle), end + 1, style = style)
    }

    /** 网页只认 http 和 https，`page:编号` 打开这个模组自己的页面 */
    private fun linkTo(target: String): ((PageSpan) -> PageSpan)? = when {
        target.startsWith(PAGE_LINK) -> ModPageAction(open = ModPageTarget(target.removePrefix(PAGE_LINK))).let { action -> { it.copy(action = action) } }
        BlockFields.isWebAddress(target) -> { it -> it.copy(url = target) }
        else -> null
    }
}
