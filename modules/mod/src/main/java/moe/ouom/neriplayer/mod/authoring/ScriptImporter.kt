package moe.ouom.neriplayer.mod.authoring

import moe.ouom.neriplayer.mod.pack.PackPaths

/** 用到别的文件里的名字时，替用户把 `import` 写好 */
internal class ScriptImporter(private val text: String, tokens: ScriptTokens, private val path: String) {
    private val links by lazy { ScriptLinks.of(text, tokens) }

    /** 这个文件里已经有的名字：引用来的，和自己声明的 */
    private val bound: Set<String> by lazy {
        val names = links.imports.flatMapTo(HashSet()) { it.bindings.keys }
        for (index in 1 until tokens.size) {
            val before = index - 1
            if (tokens.style(index) != ScriptStyle.Name || tokens.style(before) != ScriptStyle.Keyword) continue
            if (text.substring(tokens.start(before), tokens.end(before)) in DECLARING) names += text.substring(tokens.start(index), tokens.end(index))
        }
        names
    }

    fun has(name: String): Boolean = name in bound

    /** 让 [name] 从 [file] 过来。已经从那里拿过别的，就接在后面；没有就在最后一句 import 下面加一行 */
    fun add(name: String, file: String): ScriptEdit = extend(name, file) ?: insert("import { $name } from $quote${PackPaths.relative(path, file)}$quote")

    private fun extend(name: String, file: String): ScriptEdit? = links.imports.filter { PackPaths.resolve(path, it.path) == file }.firstNotNullOfOrNull { link ->
        val start = startOf(link) ?: return@firstNotNullOfOrNull null
        val close = text.lastIndexOf('}', link.offset).takeIf { it > start } ?: return@firstNotNullOfOrNull null
        val end = text.substring(start, close).trimEnd().length + start
        val written = when (text[end - 1]) {
            '{' -> " $name "
            ',' -> " $name"
            else -> ", $name"
        }
        ScriptEdit(end, end, written, path)
    }

    /** 这一句从哪里开始。只认写在行首的 `import`，代码中间的 `import()` 和 `export … from` 都不是 */
    private fun startOf(link: ScriptImport): Int? {
        val start = text.lastIndexOf("\nimport", link.offset).let { if (it < 0 && text.startsWith("import")) 0 else it + 1 }
        if (!text.startsWith("import", start) || text.getOrNull(start + "import".length).let { it == null || it.isJavaIdentifierPart() }) return null
        return start.takeIf { STATEMENT.matches(text.substring(start, link.offset)) }
    }

    private fun insert(line: String): ScriptEdit {
        val last = links.imports.filter { startOf(it) != null }.maxByOrNull(ScriptImport::offset)
        if (last != null) {
            val end = text.indexOf('\n', last.offset).let { if (it < 0) text.length else it }
            return ScriptEdit(end, end, "\n$line" + if (text[end - 1] == ';') ";" else "", path)
        }
        val header = headerEnd(text)
        return if (header > 0) ScriptEdit(header, header, "\n\n$line", path) else ScriptEdit(0, 0, if (text.startsWith("\n")) line else "$line\n\n", path)
    }

    private val quote: Char get() = links.imports.firstOrNull()?.let { text[it.offset - 1] } ?: '\''

    private companion object {
        val DECLARING = setOf("const", "let", "var", "function", "class")

        /** 从 `import` 到路径前面的引号。中间出现括号或者分号，说明隔着别的代码 */
        val STATEMENT = Regex("""import\s*[^;()=]*?['"]""")
    }
}
