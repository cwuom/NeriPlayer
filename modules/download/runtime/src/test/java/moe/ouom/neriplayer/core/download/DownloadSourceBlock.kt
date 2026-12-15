package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.bodyEnd

private val sourceBlockTokens = Regex(
    """//[^\r\n]*|/\*[\s\S]*?\*/|"{3}[\s\S]*?"{3}|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\{"""
)

internal fun String.requireDirectSourceBlock(header: Regex): String {
    val match = Regex("""(?m)^[ \t]*(?:${header.pattern})\s*\{""").find(directSourceCode())
        ?: throw AssertionError("missing direct block: ${header.pattern}")
    val start = match.range.last
    return substring(start, bodyEnd(this, start, header.pattern))
}

internal fun String.directSourceCode(): String {
    require(first() == '{' && last() == '}')
    val code = toCharArray()
    var position = 1
    // 保留块边界和换行，让断言能定位同一层的语句，并忽略字符串中的括号
    while (true) {
        val token = sourceBlockTokens.find(this, position) ?: break
        val start = token.range.first
        val nestedBlock = token.value == "{"
        val end = if (nestedBlock) bodyEnd(this, start, "nested source block") else token.range.last + 1
        val contentStart = if (nestedBlock) start + 1 else start
        val contentEnd = if (nestedBlock) end - 1 else end
        for (index in contentStart until contentEnd) {
            if (code[index] != '\n' && code[index] != '\r') code[index] = ' '
        }
        position = end
    }
    return code.concatToString()
}
