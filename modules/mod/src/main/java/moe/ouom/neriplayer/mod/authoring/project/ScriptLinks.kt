package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptMention
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens

/**
 * 从别的文件引用。[path] 是引号里写的，[offset] 是它开始的位置，[names] 是要的名字，默认导出叫 `default`。
 * [bindings] 是在这个文件里叫什么，到那边叫什么；`* as a` 要的是全部，记成 `*`
 */
class ScriptImport internal constructor(
    val path: String, val offset: Int, val names: List<ScriptMention>, val bindings: Map<String, String> = emptyMap()
)

/**
 * 一个文件从别处拿什么、给别人什么。[exports] 在转手导出另一个文件的全部内容时不完整，这时 [passesOn] 是那些文件。
 * [brought] 是 [exports] 里从别的文件转手来的
 */
class ScriptLinks internal constructor(
    val imports: List<ScriptImport>, val exports: Set<String>, val passesOn: Set<String>, val brought: Set<String> = emptySet()
) {
    companion object {
        const val DEFAULT = "default"
        const val ALL = "*"

        internal fun of(text: String, tokens: ScriptTokens): ScriptLinks = LinkReader(text, tokens).read()
    }
}

/** 只认 import 和 export 两种语句，其余的一概跳过 */
private class LinkReader(private val text: String, tokens: ScriptTokens) {
    private class Token(val style: ScriptStyle, val start: Int, val text: String)

    private val tokens = (0 until tokens.size).filter { tokens.style(it) != ScriptStyle.Comment && tokens.style(it) != ScriptStyle.Tag }
        .map { Token(tokens.style(it), tokens.start(it), text.substring(tokens.start(it), tokens.end(it))) }
    private var at = 0
    private val imports = ArrayList<ScriptImport>()
    private val exports = LinkedHashSet<String>()
    private val passesOn = LinkedHashSet<String>()
    private val brought = LinkedHashSet<String>()

    /** 正在读的这一句 import 在本文件里起的名字 */
    private var bindings = HashMap<String, String>()

    fun read(): ScriptLinks {
        while (at < tokens.size) {
            val token = tokens[at++]
            if (token.style != ScriptStyle.Keyword) continue
            when (token.text) {
                "import" -> import()
                "export" -> export()
            }
        }
        return ScriptLinks(imports, exports, passesOn, brought)
    }

    private fun peek(ahead: Int = 0): String? = tokens.getOrNull(at + ahead)?.text

    private fun import() = when (peek()) {
        "." -> Unit
        "(" -> {
            at++
            source(emptyList())
        }
        else -> {
            bindings = HashMap()
            source(clause(), bindings)
        }
    }

    /** 引号里的路径。写到一半还没有路径时什么都不记 */
    private fun source(names: List<ScriptMention>, bindings: Map<String, String> = emptyMap()): String? {
        val token = tokens.getOrNull(at)?.takeIf(::isPath) ?: return null
        at++
        val path = token.text.substring(1).removeSuffix(token.text.take(1))
        imports += ScriptImport(path, token.start + 1, names, bindings)
        return path
    }

    private fun isPath(token: Token): Boolean = token.style == ScriptStyle.Text && token.text.length > 1 && token.text[0] != '`'

    /** `import` 和路径之间的部分：`a`、`* as a`、`{ a, b as c }`，以及它们的组合 */
    private fun clause(): List<ScriptMention> {
        val names = ArrayList<ScriptMention>()
        while (at < tokens.size) {
            val token = tokens[at]
            when {
                token.style == ScriptStyle.Text -> return names
                token.text == "{" -> list().forEach { (mention, local) ->
                    names += mention
                    bindings[local] = mention.name
                }
                token.text == "*" -> {
                    at += 2
                    bindings[peek().orEmpty()] = ScriptLinks.ALL
                }
                token.text == "from" || token.text == "," -> Unit
                token.style == ScriptStyle.Name -> {
                    names += ScriptMention(ScriptLinks.DEFAULT, token.start)
                    bindings[token.text] = ScriptLinks.DEFAULT
                }
                else -> return names
            }
            at++
        }
        return names
    }

    /** 花括号里的每一项：在那边叫什么，到这边叫什么。读完停在右括号上 */
    private fun list(): List<Pair<ScriptMention, String>> {
        val items = ArrayList<Pair<ScriptMention, String>>()
        at++
        while (at < tokens.size && peek() != "}") {
            val token = tokens[at]
            if (token.style != ScriptStyle.Name && token.style != ScriptStyle.Keyword) {
                at++
                continue
            }
            // 拆对象时写成 `a: b`
            val renamed = tokens.getOrNull(at + 1)?.text in setOf("as", ":")
            items += ScriptMention(token.text, token.start) to if (renamed) tokens.getOrNull(at + 2)?.text.orEmpty() else token.text
            at += if (renamed) 3 else 1
        }
        return items
    }

    private fun export() {
        when (peek()) {
            "default" -> exports += ScriptLinks.DEFAULT
            "{" -> reexport()
            "*" -> all()
            "const", "let", "var" -> variables()
            // `function`、`async function`、`class`，生成器还多一个星号
            else -> tokens.asSequence().drop(at).take(MAX_BEFORE_NAME).firstOrNull { it.style == ScriptStyle.Name }?.let { exports += it.text }
        }
    }

    private fun reexport() {
        val items = list()
        items.mapTo(exports) { it.second }
        at++
        if (peek() != "from") return
        at++
        items.mapTo(brought) { it.second }
        source(items.map { it.first })
    }

    private fun all() {
        val name = if (peek(1) == "as") peek(2) else null
        at += if (name == null) 2 else 4
        val path = source(emptyList())
        if (name != null) {
            exports += name
            brought += name
        } else if (path != null) passesOn += path
    }

    /** `const a = 1, b = 2`，也认 `const { a, b } = c` 和 `const [a, b] = c`。读到这一句结束为止 */
    private fun variables() {
        at++
        var depth = 0
        var expecting = true
        while (at < tokens.size) {
            val token = tokens[at]
            if (depth == 0 && (token.text == ";" || startsStatement(token))) return
            if (expecting && (token.text == "{" || token.text == "[")) {
                pattern()
                expecting = false
                continue
            }
            if (expecting && token.isWord) exports += token.text
            // 模板字符串被 `${}` 切成几段，段头段尾的花括号不算
            if (token.style == ScriptStyle.Symbol) when (token.text[0]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
            }
            expecting = depth == 0 && token.text == ","
            at++
        }
    }

    /**
     * `{ a, b: c, d = 1 }` 和 `[a, , ...b]`，可以一层套一层。冒号前面的是那边的名字，等号后面的是默认值，都不算。
     * 读完停在最外面的右括号后面
     */
    private fun pattern() {
        var depth = 0
        // 默认值从第几层开始，0 表示不在默认值里
        var defaultAt = 0
        do {
            val token = tokens[at++]
            when (token.text) {
                "{", "[", "(" -> depth++
                "}", "]", ")" -> if (--depth < defaultAt) defaultAt = 0
                "," -> if (depth == defaultAt) defaultAt = 0
                "=" -> if (defaultAt == 0) defaultAt = depth
                else -> if (defaultAt == 0 && token.isWord && peek() != ":") exports += token.text
            }
        } while (depth > 0 && at < tokens.size)
    }

    private val Token.isWord: Boolean get() = style == ScriptStyle.Name || style == ScriptStyle.Keyword

    /** 没有写分号时，从这个词起是不是下一句。`function`、`class` 这些也能写在值里，要看前面的值写完没有 */
    private fun startsStatement(token: Token): Boolean {
        if (token.style != ScriptStyle.Keyword || token.text in OPERATORS) return false
        if (token.text in STATEMENTS) return true
        val before = tokens[at - 1]
        return (endsValue(before) || endsStep(before)) && '\n' in text.substring(before.start + before.text.length, token.start)
    }

    private fun endsValue(token: Token): Boolean = when (token.style) {
        ScriptStyle.Symbol -> token.text in ")]}"
        ScriptStyle.Keyword -> token.text in VALUES
        ScriptStyle.Text -> !token.text.endsWith("\${")
        else -> true
    }

    /** `count++` 也是写完了的值。连着三个的话，最后一个是加号，后面还有 */
    private fun endsStep(last: Token): Boolean {
        if (last.style != ScriptStyle.Symbol || last.text !in STEPS) return false
        val signs = generateSequence(at - 1) { it - 1 }.takeWhile { it >= 0 && tokens[it].text == last.text && tokens[it].start == last.start - (at - 1 - it) }
        return signs.count() % 2 == 0
    }

    private companion object {
        const val MAX_BEFORE_NAME = 4
        val STEPS = setOf("+", "-")
        val OPERATORS = setOf("in", "instanceof")
        val VALUES = setOf("this", "super", "null", "undefined", "true", "false")

        /** 只能写在一句的开头 */
        val STATEMENTS = setOf("export", "const", "let", "var", "if", "for", "while", "do", "switch", "try", "throw", "return", "break", "continue")
    }
}
