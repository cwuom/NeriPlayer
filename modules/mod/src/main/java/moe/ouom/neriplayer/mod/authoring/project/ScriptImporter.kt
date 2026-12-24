package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.authoring.script.headerEnd
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 替用户引用整个文件 */
object ScriptImports {
    private const val MAX_NAMES = 6

    /** 在 [path] 里引用 [file]，写在别的 import 后面。[target] 是那个文件的内容。已经引用过时为空 */
    fun add(text: String, path: String, file: String, target: String): ScriptEdit? {
        val importer = ScriptImporter(text, ScriptScanner(text).scan(), path)
        if (importer.knows(file)) return null
        val exports = if (PackPaths.isScript(file)) ScriptLinks.of(target, ScriptScanner(target).scan()).exports else setOf(ScriptLinks.DEFAULT)
        val names = exports - ScriptLinks.DEFAULT
        return importer.include(
            when {
                names.isNotEmpty() -> names.take(MAX_NAMES).joinToString(", ", "{ ", " } from ")
                ScriptLinks.DEFAULT in exports -> "${nameFor(file)} from "
                else -> ""
            }, file
        )
    }

    /** `data/play-list.json` 在代码里叫 `playList` */
    private fun nameFor(file: String): String {
        val words = file.substringAfterLast('/').substringBeforeLast('.').split(Regex("[^A-Za-z0-9]+")).filter(String::isNotEmpty)
        val name = words.withIndex().joinToString("") { (index, word) -> word.replaceFirstChar { if (index == 0) it.lowercaseChar() else it.uppercaseChar() } }
        return if (name.firstOrNull()?.isLetter() == true) name else "file$name"
    }
}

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
    fun add(name: String, file: String): ScriptEdit = extend(name, file) ?: include("{ $name } from ", file)

    /** 不管拿的是什么，已经有一句引用它了 */
    fun knows(file: String): Boolean = links.imports.any { startOf(it) != null && PackPaths.resolve(path, it.path) == file }

    /** [what] 是 `import` 和路径之间的部分 */
    fun include(what: String, file: String): ScriptEdit {
        val written = PackPaths.relative(path, file)
        val around = PackPaths.quoteFor(written, quote)
        return insert("import $what$around$written$around")
    }

    private fun extend(name: String, file: String): ScriptEdit? {
        val end = links.imports.filter { PackPaths.resolve(path, it.path) == file }.firstNotNullOfOrNull(::endOfNames) ?: return null
        val written = when (text[end - 1]) {
            '{' -> " $name "
            ',' -> " $name"
            else -> ", $name"
        }
        return ScriptEdit(end, end, written, path)
    }

    /** 花括号里最后一个名字后面。这一句没有花括号时为空 */
    private fun endOfNames(link: ScriptImport): Int? {
        val start = startOf(link) ?: return null
        val close = text.lastIndexOf('}', link.offset)
        return if (close > start) text.substring(start, close).trimEnd().length + start else null
    }

    /** 这一句从哪里开始。只认写在行首的 `import`，代码中间的 `import()` 和 `export … from` 都不是 */
    private fun startOf(link: ScriptImport): Int? {
        val start = text.lastIndexOf("\nimport", link.offset - 1) + 1
        return if (STATEMENT.matches(text.substring(start, link.offset))) start else null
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
        val STATEMENT = Regex("""import(?![\w$])[^;()=]*['"]""")
    }
}
