package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.authoring.script.headerEnd
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 文件换了名字或位置以后，写着它的地方跟着改 */
object ScriptMoves {
    private val iconLine = Regex("""@icon(?::\S+)?[ \t]+(\S.*?)(?=[ \t]*(?:\*/|$))""", RegexOption.MULTILINE)

    /** 每个文件里要改的地方，从前往后排，不用改的文件不在里面。路径和位置都按改名以前的算 */
    fun edits(project: ScriptProject, from: String, to: String): Map<String, List<ScriptEdit>> = project.texts
        .filterKeys(PackPaths::isScript)
        .mapValues { (path, text) -> Move(from, to, path, text).edits() }
        .filterValues(List<ScriptEdit>::isNotEmpty)

    /** 连文件一起搬。[from] 要在包里，[to] 要还没有人用。新路径写得不对时抛出 `ManifestException` */
    fun apply(code: ModPackage, from: String, to: String): ModPackage {
        val moved = code.without(from).with(to, checkNotNull(code.read(from)))
        return edits(ScriptProject.of(code), from, to).entries.fold(moved) { result, (path, edits) ->
            val text = edits.foldRight(code.text(path).orEmpty()) { edit, text -> text.replaceRange(edit.from, edit.to, edit.text) }
            result.with(if (path == from) to else path, text)
        }
    }

    private class Move(private val from: String, private val to: String, private val path: String, private val text: String) {
        private val here = if (path == from) to else path

        fun edits(): List<ScriptEdit> {
            // 绝大多数文件里根本没有提到它
            if (path != from && from.substringAfterLast('/') !in text) return emptyList()
            val tokens = ScriptScanner(text).scan()
            val imports = ScriptLinks.of(text, tokens).imports
            val found = imports.mapNotNull(::import) + texts(tokens, imports.mapTo(HashSet()) { it.offset }) + icon()
            return found.sortedBy(ScriptEdit::from)
        }

        /** 自己搬走时，引用别人的写法也要变，那个文件还没有写也一样 */
        private fun import(link: ScriptImport): ScriptEdit? {
            val target = PackPaths.resolve(path, link.path) ?: return null
            val moved = if (target == from) to else target
            if (moved == target && here == path) return null
            return quoted(link.offset, link.path, if (link.path.startsWith("/")) "/$moved" else PackPaths.relative(here, moved))
        }

        /** 一整段文本正好是它的路径，就是在说它，例如 `neri.assets.text('assets/help.txt')` */
        private fun texts(tokens: ScriptTokens, imports: Set<Int>): List<ScriptEdit> = (0 until tokens.size).mapNotNull { index ->
            val start = tokens.start(index) + 1
            val end = tokens.end(index) - 1
            if (tokens.style(index) != ScriptStyle.Text || start in imports || end - start < from.length) return@mapNotNull null
            // 正则不算。两头不一样的是模板里的一段，前后还拼着别的
            if (text[start - 1] !in "'\"`" || text[start - 1] != text[end]) return@mapNotNull null
            val written = text.substring(start, end)
            if (PackPaths.clean(written) == from) quoted(start, written, written.removeSuffix(from) + to) else null
        }

        /** 清单里的图标也可以是包里的图片 */
        private fun icon(): List<ScriptEdit> {
            if (path != PackPaths.ENTRY) return emptyList()
            return iconLine.findAll(text.substring(0, headerEnd(text))).mapNotNull { it.groups[1] }
                .filter { PackPaths.clean(it.value) == from }.map { ScriptEdit(it.range.first, it.range.last + 1, to, path) }.toList()
        }

        private fun quoted(at: Int, written: String, next: String): ScriptEdit? = if (written == next) null else ScriptEdit.ofPath(text, at, written, next, path)
    }
}
