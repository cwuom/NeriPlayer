package moe.ouom.neriplayer.core.update

import moe.ouom.neriplayer.core.update.release.GitHubAppUpdateSource
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListBlock
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

internal enum class AppUpdateNoteStyle { Bold, Italic, Strikethrough, Code, Link }

/** [url] 只在 [AppUpdateNoteStyle.Link] 上有值，且只会是 http(s) 地址 */
internal data class AppUpdateNoteSpan(
    val start: Int,
    val end: Int,
    val style: AppUpdateNoteStyle,
    val url: String? = null
)

internal data class AppUpdateNoteText(val text: String, val spans: List<AppUpdateNoteSpan> = emptyList())

internal sealed interface AppUpdateNoteBlock {
    data class Heading(val level: Int, val content: AppUpdateNoteText) : AppUpdateNoteBlock
    data class Paragraph(val content: AppUpdateNoteText) : AppUpdateNoteBlock

    /** [start] 为 null 是无序列表；每个条目自身也是一组块，可以继续嵌套列表 */
    data class ListBlock(val start: Int?, val items: List<List<AppUpdateNoteBlock>>) : AppUpdateNoteBlock
    data class Quote(val blocks: List<AppUpdateNoteBlock>) : AppUpdateNoteBlock
    data class CodeBlock(val code: String) : AppUpdateNoteBlock
    data object Rule : AppUpdateNoteBlock
}

internal fun List<AppUpdateNoteBlock>.withoutLinks(): List<AppUpdateNoteBlock> = map { block ->
    when (block) {
        is AppUpdateNoteBlock.Heading -> block.copy(content = block.content.withoutLinks())
        is AppUpdateNoteBlock.Paragraph -> block.copy(content = block.content.withoutLinks())
        is AppUpdateNoteBlock.ListBlock -> block.copy(items = block.items.map { it.withoutLinks() })
        is AppUpdateNoteBlock.Quote -> block.copy(blocks = block.blocks.withoutLinks())
        is AppUpdateNoteBlock.CodeBlock, AppUpdateNoteBlock.Rule -> block
    }
}

private fun AppUpdateNoteText.withoutLinks() = copy(spans = spans.filter { it.style != AppUpdateNoteStyle.Link })

/**
 * Converts release notes Markdown into blocks the update UI renders as GitHub shows them,
 * including GitHub's automatic links for bare URLs, `#123`, `owner/repo#123` and `@user`.
 * The commit list and build metadata appended by the release workflow are dropped.
 */
internal object AppUpdateNotesMarkdown {
    // 只认双波浪线删除线：中文常用单个 ~ 表示范围，如“3~5 秒”
    private val parser: Parser = Parser.builder()
        .extensions(listOf(StrikethroughExtension.builder().requireTwoTildes(true).build()))
        .build()
    private val appendixHeadings = listOf("commits", "build metadata")
    private val htmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val htmlTag = Regex("<[^>]+>")
    private val whitespace = Regex("\\s+")

    fun parse(
        body: String,
        repository: String = GitHubAppUpdateSource.DEFAULT_REPOSITORY
    ): List<AppUpdateNoteBlock> {
        val blocks = mutableListOf<AppUpdateNoteBlock>()
        for (node in parser.parse(body).children()) {
            if (node is Heading && isAppendix(node, repository)) break
            convert(node, repository)?.let(blocks::add)
        }
        return blocks
    }

    private fun convert(node: Node, repository: String): AppUpdateNoteBlock? = when (node) {
        is Heading -> AppUpdateNoteBlock.Heading(node.level, inlineText(node, repository))
        is Paragraph -> inlineText(node, repository)
            .takeIf { it.text.isNotBlank() }
            ?.let(AppUpdateNoteBlock::Paragraph)
        is ListBlock -> AppUpdateNoteBlock.ListBlock(
            start = (node as? OrderedList)?.let { it.markerStartNumber ?: 1 },
            items = node.children().map { convertAll(it, repository) }.toList()
        )
        is BlockQuote -> AppUpdateNoteBlock.Quote(convertAll(node, repository))
        is FencedCodeBlock -> AppUpdateNoteBlock.CodeBlock(node.literal.trimEnd('\n'))
        is IndentedCodeBlock -> AppUpdateNoteBlock.CodeBlock(node.literal.trimEnd('\n'))
        is ThematicBreak -> AppUpdateNoteBlock.Rule
        is HtmlBlock -> htmlText(node.literal)?.let { AppUpdateNoteBlock.Paragraph(AppUpdateNoteText(it)) }
        else -> null
    }

    private fun convertAll(parent: Node, repository: String): List<AppUpdateNoteBlock> =
        parent.children().mapNotNull { convert(it, repository) }.toList()

    private fun inlineText(node: Node, repository: String): AppUpdateNoteText =
        AppUpdateNoteTextBuilder(repository).apply { appendChildren(node) }.build()

    private fun isAppendix(heading: Heading, repository: String): Boolean {
        val title = inlineText(heading, repository).text.trim().lowercase()
        return appendixHeadings.any(title::startsWith)
    }

    // GitHub 生成的说明开头常带 <!-- --> 注释，网页上看不到；其他 HTML 像浏览器一样合并空白，只有 <br> 换行
    private fun htmlText(html: String): String? = html
        .replace(htmlComment, "")
        .replace(whitespace, " ")
        .replace(AppUpdateNoteLinks.lineBreakTag, "\n")
        .replace(htmlTag, "")
        .lines()
        .joinToString("\n", transform = String::trim)
        .trim()
        .takeIf(String::isNotEmpty)
}

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

private class AppUpdateNoteTextBuilder(private val repository: String) {
    private val text = StringBuilder()
    private val spans = mutableListOf<AppUpdateNoteSpan>()
    private var linkDepth = 0

    fun build() = AppUpdateNoteText(text.toString(), spans.toList())

    fun appendChildren(parent: Node) {
        parent.children().forEach(::append)
    }

    private fun append(node: Node) {
        when (node) {
            is Text -> appendText(node.literal)
            is Code -> styled(AppUpdateNoteStyle.Code) { text.append(node.literal) }
            is Emphasis -> styled(AppUpdateNoteStyle.Italic) { appendChildren(node) }
            is StrongEmphasis -> styled(AppUpdateNoteStyle.Bold) { appendChildren(node) }
            is Strikethrough -> styled(AppUpdateNoteStyle.Strikethrough) { appendChildren(node) }
            is Link -> link(node.destination) { appendChildren(node) }
            is Image -> link(node.destination) {
                if (node.firstChild == null) text.append(node.destination) else appendChildren(node)
            }
            // GitHub 的 Release 说明把单个换行也显示成换行
            is SoftLineBreak, is HardLineBreak -> text.append('\n')
            is HtmlInline -> if (AppUpdateNoteLinks.isLineBreakTag(node.literal)) text.append('\n')
            else -> appendChildren(node)
        }
    }

    private fun appendText(literal: String) {
        if (linkDepth > 0) {
            text.append(literal)
            return
        }
        var cursor = 0
        for (match in AppUpdateNoteLinks.pattern.findAll(literal)) {
            text.append(literal, cursor, match.range.first)
            val (label, url) = AppUpdateNoteLinks.resolve(match, repository)
            styled(AppUpdateNoteStyle.Link, url) { text.append(label) }
            cursor = match.range.first + label.length
        }
        text.append(literal, cursor, literal.length)
    }

    private inline fun link(destination: String, content: () -> Unit) {
        val url = AppUpdateNoteLinks.safeUrl(destination)
        linkDepth++
        if (url == null) content() else styled(AppUpdateNoteStyle.Link, url, content)
        linkDepth--
    }

    private inline fun styled(style: AppUpdateNoteStyle, url: String? = null, content: () -> Unit) {
        val start = text.length
        content()
        if (text.length > start) spans += AppUpdateNoteSpan(start, text.length, style, url)
    }
}

private object AppUpdateNoteLinks {
    // 与 GitHub 一致：前面紧跟字母或数字时不算引用和提及，如 abc#1、邮箱地址
    val pattern = Regex(
        "(?i:https?)://[^\\s<>（）【】「」，。、；：！？]+" +
            "|(?<![\\w/#])(?:([A-Za-z0-9][\\w.-]*/[\\w.-]+))?#(\\d+)\\b" +
            "|(?<![\\w@/])@([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)\\b"
    )
    private const val TRAILING_PUNCTUATION = ".,:;!?'\"*_~"
    val lineBreakTag = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

    /** 返回显示文字和链接；裸链接末尾的标点不算进链接 */
    fun resolve(match: MatchResult, repository: String): Pair<String, String> {
        val (owner, number, user) = match.destructured
        return when {
            number.isNotEmpty() -> match.value to "https://github.com/${owner.ifEmpty { repository }}/issues/$number"
            user.isNotEmpty() -> match.value to "https://github.com/$user"
            else -> trimUrl(match.value).let { it to normalizeScheme(it) }
        }
    }

    /** 只放行 http(s)，说明里的其他协议和相对路径按普通文字显示 */
    fun safeUrl(destination: String): String? = destination.trim().takeIf {
        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
    }?.let(::normalizeScheme)

    // Intent 按协议匹配浏览器时区分大小写，HTTPS:// 会找不到可打开的应用
    private fun normalizeScheme(url: String): String {
        val end = url.indexOf("://")
        return url.substring(0, end).lowercase() + url.substring(end)
    }

    fun isLineBreakTag(html: String): Boolean = lineBreakTag.matches(html.trim())

    private fun trimUrl(url: String): String {
        var end = url.length
        while (end > 0 && (url[end - 1] in TRAILING_PUNCTUATION || hasUnbalancedClose(url, end))) end--
        return url.substring(0, end)
    }

    private fun hasUnbalancedClose(url: String, end: Int): Boolean {
        if (url[end - 1] != ')') return false
        val head = url.subSequence(0, end)
        return head.count { it == ')' } > head.count { it == '(' }
    }
}
