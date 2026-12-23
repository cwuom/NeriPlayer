package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths

/**
 * AI 的回答里写着路径的文件，一个都没有时为空
 *
 * 约好的写法是开头的反引号后面跟语言和路径，例如 `js lib/api.js`，见 `CodeBlocks`。常有不照着写的，
 * 所以上一行单独写着路径的也认。同一个文件写了两次时用后面那次，没写完的代码块不要
 */
fun extractFiles(answer: String): Map<String, String> {
    val blocks = AnswerReader(answer).read()
    if (blocks.all { it.path == null }) return emptyMap()
    return buildMap {
        for (block in blocks) {
            // 别的都写了路径，带着清单的那一段就是入口
            val path = block.path ?: PackPaths.ENTRY.takeIf { block.text.trimStart().startsWith("/*") && "@neri" in block.text } ?: continue
            put(path, block.text.trimEnd() + "\n")
        }
    }
}

private class AnswerBlock(val path: String?, val text: String)

private class AnswerReader(answer: String) {
    private val lines = answer.lines()
    private var at = 0

    fun read(): List<AnswerBlock> {
        val blocks = ArrayList<AnswerBlock>()
        var heading = ""
        while (at < lines.size) {
            val line = lines[at++]
            val opening = OPENING.matchEntire(line)
            if (opening == null) {
                if (line.isNotBlank()) heading = line
                continue
            }
            val (indent, marks, info) = opening.destructured
            val text = body(marks.length, indent) ?: break
            blocks += AnswerBlock(inInfo(info) ?: inHeading(heading), text)
            heading = ""
        }
        return blocks
    }

    /** 读到同样多或者更多的反引号为止。里面更短的是内容自己的 */
    private fun body(marks: Int, indent: String): String? {
        val from = at
        while (at < lines.size) {
            val line = lines[at++].trim()
            if (line.length >= marks && line.all { it == '`' }) return lines.subList(from, at - 1).joinToString("\n") { it.removePrefix(indent) }
        }
        return null
    }

    private fun inInfo(info: String): String? {
        val words = info.split(' ', '\t', '=', ':', '"', '\'').filter(String::isNotEmpty)
        // 只写了语言名的那种，例如 `json`，没有点，不会当成路径
        return words.firstNotNullOfOrNull(::path)
    }

    /** `### lib/api.js`、`**lib/api.js**：`、`1. lib/api.js` */
    private fun inHeading(line: String): String? = path(line.trim().replace(NUMBER, "").trim(*DECORATION))

    private fun path(word: String): String? = PackPaths.clean(word).takeIf { path ->
        PackPaths.extension(path) in PackPaths.KNOWN && !ModCode.isBinary(path) && PackPaths.problemOf(path) == null && path.none(Char::isWhitespace)
    }

    private companion object {
        val OPENING = Regex("""([ \t]*)(`{3,})[ \t]*([^`]*)""")
        val NUMBER = Regex("""^\d+[.)、]\s*""")
        val DECORATION = charArrayOf('#', '*', '`', '_', ':', '：', '-', ' ', '\t', '(', ')', '（', '）')
    }
}
