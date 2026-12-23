package moe.ouom.neriplayer.mod.authoring.script

/** 光标正写在 [entry] 的括号里，写到第 [argument] 个参数，从 0 开始 */
class ScriptHint internal constructor(val entry: ApiEntry, val argument: Int) {
    val signature: String = entry.name + entry.call.orEmpty()

    /** 这个参数在 [signature] 里的位置，写多了时为空 */
    val current: IntRange? = run {
        var from = entry.name.length + 1
        val names = signature.drop(from).removeSuffix(")").split(", ")
        names.take(argument).forEach { from += it.length + 2 }
        names.getOrNull(argument)?.takeIf(String::isNotEmpty)?.let { from until from + it.length }
    }
}

/** 从光标往回看，找出外面是哪个接口的调用。每动一下光标都会用到，所以只看附近的内容 */
object ScriptHints {
    private const val MAX_TOKENS = 600

    fun at(text: CharSequence, tokens: ScriptTokens, caret: Int, api: ScriptApi): ScriptHint? {
        var index = tokens.firstAfter(caret - 1)
        if (index >= tokens.size || tokens.start(index) >= caret) index--
        else if (tokens.style(index) == ScriptStyle.Comment || tokens.style(index) == ScriptStyle.Tag) return null
        var closed = 0
        var commas = 0
        for (at in index downTo maxOf(0, index - MAX_TOKENS)) {
            if (tokens.style(at) != ScriptStyle.Symbol) continue
            val offset = tokens.start(at)
            when (text[offset]) {
                ')', ']', '}' -> closed++
                ',' -> if (closed == 0) commas++
                '(', '[', '{' -> if (closed > 0) closed-- else {
                    val entry = if (text[offset] == '(') api.find(pathBefore(text, offset)) else null
                    if (entry?.call != null) return ScriptHint(entry, commas)
                    if (opensBody(text, offset)) return null
                    commas = 0
                }
            }
        }
        return null
    }

    private fun pathBefore(text: CharSequence, offset: Int): String {
        var from = offset
        while (from > 0 && (text[from - 1] == '.' || text[from - 1].isJavaIdentifierPart())) from--
        return text.substring(from, offset).removePrefix("globalThis.")
    }

    /** 回调函数的花括号里面写的已经是另一段代码，不再是参数 */
    private fun opensBody(text: CharSequence, offset: Int): Boolean {
        if (text[offset] != '{') return false
        var before = offset - 1
        while (before >= 0 && text[before].isWhitespace()) before--
        return before >= 0 && (text[before] == '>' || text[before] == ')')
    }
}
